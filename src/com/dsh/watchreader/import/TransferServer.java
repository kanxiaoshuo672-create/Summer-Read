package com.dsh.watchreader.imports;

import com.dsh.watchreader.data.Limits;
import java.io.File;
import java.util.Enumeration;
import java.util.Collections;
import java.net.NetworkInterface;
import java.net.InetAddress;
import java.net.Inet4Address;
import javax.net.ssl.SSLContext;

import com.dsh.watchreader.backup.ReadingRestoreResult;
import com.dsh.watchreader.diagnostics.AppLog;

/**
 * 局域网无线传书服务（移植自 WatchReader 的 WifiTransferServer / TransferEndpoint）。
 *
 * 局域网流量使用本设备生成的自签 TLS 证书；浏览器首次需要手动确认证书。
 * 路由与二维码页面均带本次传书会话的访问令牌：
 *   GET  /                       传书网页（需 token）
 *   GET  /api/books              手表书架 JSON
 *   GET  /api/download?name=     导出书籍
 *   POST /api/books/delete?name= 删除书籍
 *   GET  /api/stats/export       导出阅读时长（format=json|csv）
 *   POST /api/stats/import       恢复阅读时长 JSON
 *   POST /upload?filename=       原始字节上传（X-Filename 也可）
 *   GET  /status                 服务状态
 *
 * 只接受本地阅读器能打开的 .txt / .epub；TXT 上限 32MiB、EPUB 上限 50MiB。上传先写隐藏临时文件，
 * 完成后再替换目标文件，失败不会破坏同名旧书。
 *
 * 本类只保留生命周期、公共 API 和模块装配；连接、路由、文件、上传、统计分别由
 * TransferConnectionHandler / TransferRouter / TransferFileHandler /
 * TransferUploadHandler / TransferStatsHandler 承担。Session 资源与停止回收由
 * TransferSessionManager 统一持有。
 */
public class TransferServer {

    private static final String TAG = "Transfer";

    /** 可注入的并发/超时参数，测试可以缩小上限与时限。 */
    public static final class Config {
        public final int maxClients;
        public final int workerThreads;
        public final int queueCapacity;
        public final int socketTimeoutMs;
        public final int headerTimeoutMs;
        public final int requestTimeoutMs;
        public final int uploadLockTimeoutMs;

        public Config(int maxClients, int workerThreads, int queueCapacity, int socketTimeoutMs,
                      int headerTimeoutMs, int requestTimeoutMs, int uploadLockTimeoutMs) {
            if (maxClients < 1 || workerThreads < 1 || queueCapacity < 1) {
                throw new IllegalArgumentException("client/worker/queue limits must be positive");
            }
            if (socketTimeoutMs < 1 || headerTimeoutMs < 1 || requestTimeoutMs < 1 || uploadLockTimeoutMs < 0) {
                throw new IllegalArgumentException("timeouts must be positive");
            }
            this.maxClients = maxClients;
            this.workerThreads = workerThreads;
            this.queueCapacity = queueCapacity;
            this.socketTimeoutMs = socketTimeoutMs;
            this.headerTimeoutMs = headerTimeoutMs;
            this.requestTimeoutMs = requestTimeoutMs;
            this.uploadLockTimeoutMs = uploadLockTimeoutMs;
        }

        public static final Config DEFAULT = new Config(
                Limits.TRANSFER_MAX_CLIENTS,
                Limits.TRANSFER_WORKERS,
                Limits.TRANSFER_QUEUE,
                Limits.TRANSFER_SOCKET_TIMEOUT_MS,
                Limits.TRANSFER_HEADER_TIMEOUT_MS,
                Limits.TRANSFER_REQUEST_TIMEOUT_MS,
                Limits.TRANSFER_UPLOAD_LOCK_MS);
    }

    /** 阅读数据备份由 MainActivity 注入，测试服务器可不设置。 */
    public interface StatsProvider {
        String exportJson() throws Exception;
        String exportCsv() throws Exception;
        ReadingRestoreResult importJson(String json) throws Exception;
    }

    /**
     * 局域网删除的统一业务入口。由宿主注入书架删除服务；未设置时保留旧的
     * “先删文件、再回调 Listener”兼容路径，方便独立测试服务器。
     */
    public interface BookDeletionHandler {
        boolean deleteBook(String name);
    }

    public interface Listener {
        void onUploadStarted(String name, long totalBytes);
        void onUploadProgress(String name, float progress, long bytesRead, long totalBytes);
        void onUploadSaved(String name);
        void onUploadAborted();
        void onBookDeleted(String name);
    }

    private static final String FALLBACK_PAGE = "<!doctype html><html lang=zh-CN><head><meta charset=utf-8>"
            + "<meta name=viewport content='width=device-width,initial-scale=1'><title>Summer Read 传书</title></head>"
            + "<body style='background:#0f1117;color:#e1e4ea;font:16px sans-serif;padding:32px'>"
            + "<h2>传书页面资源缺失</h2><p>请重新安装完整 APK。</p></body></html>";

    private final File dir;
    private final Config config;
    private final TransferAccessToken token;
    private final TransferSessionManager sessions = new TransferSessionManager();
    private final TransferEvents events;
    private final TransferFileHandler files;
    private final TransferConnectionHandler connectionHandler;

    private volatile StatsProvider statsProvider;

    public TransferServer(File booksDir, String pageHtml, Listener listener) {
        this(booksDir, pageHtml, listener, Config.DEFAULT);
    }

    public TransferServer(File booksDir, String pageHtml, Listener listener, Config config) {
        this.dir = booksDir;
        this.config = config == null ? Config.DEFAULT : config;
        String limits = "{txt:" + Limits.bookBytesFor("book.txt", Limits.WEB_BYTES) + ",epub:" + Limits.WEB_BYTES
                + ",backup:" + Limits.MAX_STATS_BACKUP_BYTES + "}";
        String resolvedPage = pageHtml == null || pageHtml.isEmpty() ? FALLBACK_PAGE
                : pageHtml.replace("/*TRANSFER_LIMITS*/ null", limits);
        this.token = new TransferAccessToken();
        this.events = new TransferEvents(sessions, listener);
        this.files = new TransferFileHandler(dir, sessions, events);
        TransferUploadHandler uploads = new TransferUploadHandler(dir, sessions, events);
        TransferStatsHandler stats = new TransferStatsHandler(sessions, () -> this.statsProvider);
        TransferRouter router = new TransferRouter(resolvedPage, files, uploads, stats, events);
        this.connectionHandler = new TransferConnectionHandler(token, router);
        if (!dir.exists()) dir.mkdirs();
    }

    public synchronized boolean start() {
        return startWith(Limits.TRANSFER_PORTS);
    }

    /** 包内可见：测试用固定/临时端口启动，避免和其他进程的 8888 冲突。 */
    synchronized boolean startWith(int[] candidates) {
        if (sessions.isRunning()) return true;
        // 每次启动都换一张新证书；证书里的 SAN 使用当前 Wi-Fi 地址。
        final AddressProvider provider = addressProvider;
        final String address = provider == null ? null : provider.address();
        final SSLContext context;
        try {
            context = TransferTls.newContext(address);
        } catch (Exception error) {
            AppLog.w(TAG, "tls context unavailable " + AppLog.errorClass(error));
            return false;
        }
        // 先完成旧 Session 回收，再清理上次崩溃遗留的临时上传，避免与旧 worker 竞争。
        sessions.stop();
        files.cleanTempFiles();
        return sessions.start(config, candidates, connectionHandler::acceptLoop, context);
    }

    /** 停止服务；可重复调用。旧 Session 会在返回前尽可能完成线程回收。 */
    public synchronized void stop() {
        sessions.stop();
    }

    public boolean isRunning() {
        return sessions.isRunning();
    }

    public int port() {
        return sessions.port();
    }

    public void setStatsProvider(StatsProvider provider) {
        this.statsProvider = provider;
    }

    /** 注入统一删除入口；删除流程与书架共用文件、缓存和元数据的顺序。 */
    public void setBookDeletionHandler(BookDeletionHandler handler) {
        events.setBookDeletionHandler(handler);
    }

    public String token() {
        return token.value();
    }

    public int uploadedCount() {
        return events.uploadedCount();
    }

    /** 不带令牌的地址，用于手表上手动抄写；每次都重新取 IP，Wi-Fi 换地址后刷新可见。 */
    public interface AddressProvider { String address(); }
    private volatile AddressProvider addressProvider;

    public void setAddressProvider(AddressProvider provider) { addressProvider = provider; }

    public String host() {
        AddressProvider provider = addressProvider;
        String address = provider == null ? localIp() : provider.address();
        if (address == null) return null;
        return "https://" + address + ":" + port();
    }

    /** 二维码载荷：完整地址 + 令牌。 */
    public String url() {
        return token.url(host());
    }

    // ---- 测试观测 -------------------------------------------------------

    int activeClientCount() {
        return sessions.activeClientCount();
    }

    int peakClientCount() {
        return sessions.peakClientCount();
    }

    int workerPoolSize() {
        return sessions.workerPoolSize();
    }

    int queuedClientCount() {
        return sessions.queuedClientCount();
    }

    static String jsonString(String s) {
        return TransferHttpCodec.jsonString(s);
    }

    static String localIp() {
        try {
            Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface ni : Collections.list(all)) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() == null ? "" : ni.getName();
                if (name.startsWith("rmnet") || name.startsWith("dummy")) continue;
                for (InetAddress address : Collections.list(ni.getInetAddresses())) {
                    if (address instanceof Inet4Address && address.isSiteLocalAddress()) {
                        return address.getHostAddress();
                    }
                }
            }
        } catch (Exception error) {
            AppLog.d(TAG, "local ip lookup failed " + AppLog.errorClass(error));
        }
        return null;
    }
}

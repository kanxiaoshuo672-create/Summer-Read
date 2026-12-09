package com.dsh.watchreader;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import com.dsh.watchreader.TransferHttpCodec.Request;
import com.dsh.watchreader.data.BookFileCoordinator;
import com.dsh.watchreader.backup.ReadingRestoreResult;
import com.dsh.watchreader.diagnostics.AppLog;

import static com.dsh.watchreader.TransferHttpCodec.readLine;
import static com.dsh.watchreader.TransferHttpCodec.readRequest;
import static com.dsh.watchreader.TransferHttpCodec.urlDecode;
import static com.dsh.watchreader.TransferHttpCodec.writeBody;
import static com.dsh.watchreader.TransferHttpCodec.writeHead;
import static com.dsh.watchreader.TransferHttpCodec.writeJson;

/**
 * 局域网无线传书服务（移植自 WatchReader 的 WifiTransferServer / TransferEndpoint）。
 *
 * 路由与二维码页面均带一次性访问令牌：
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
 * 并发模型：固定大小的有界线程池 + 有界队列 + 连接许可。每个连接还受“单次读取超时”
 * 和“整个请求总时限”双重约束；stop() 会关闭监听、关闭所有客户端 Socket、拒绝新任务，
 * 并在有限时间内等待工作线程退出。
 */
public class TransferServer {

    private static final String TAG = "Transfer";
    private static final long STOP_WAIT_MS = 2_000L;
    private static final int MAX_CHUNKS = 1_000_000;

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

    /** 一次 start() 的完整资源集合；stop 后整体丢弃，重启不会继承旧线程/旧 Socket。 */
    private static final class Session {
        final Config config;
        final ThreadPoolExecutor workers;
        final ScheduledExecutorService watchdog;
        final Semaphore permits;
        final Set<Socket> sockets = Collections.synchronizedSet(new HashSet<Socket>());
        final ReentrantLock uploadLock = new ReentrantLock();
        final AtomicInteger peakClients = new AtomicInteger();
        volatile ServerSocket server;
        volatile int port;
        volatile boolean running = true;
        Thread acceptThread;

        Session(Config config, ServerSocket server) {
            this.config = config;
            this.server = server;
            this.port = server.getLocalPort();
            this.permits = new Semaphore(config.maxClients, true);
            this.workers = new ThreadPoolExecutor(
                    Math.min(2, config.workerThreads),
                    config.workerThreads,
                    30L, TimeUnit.SECONDS,
                    new ArrayBlockingQueue<Runnable>(config.queueCapacity),
                    threadFactory("transfer-worker-"),
                    new ThreadPoolExecutor.AbortPolicy());
            this.workers.allowCoreThreadTimeOut(true);
            this.watchdog = Executors.newSingleThreadScheduledExecutor(threadFactory("transfer-watchdog-"));
        }
    }

    /** 阅读数据备份由 MainActivity 注入，测试服务器可不设置。 */
    public interface StatsProvider {
        String exportJson() throws Exception;
        String exportCsv() throws Exception;
        ReadingRestoreResult importJson(String json) throws Exception;
    }

    public interface Listener {
        void onUploadStarted(String name, long totalBytes);
        void onUploadProgress(String name, float progress, long bytesRead, long totalBytes);
        void onUploadSaved(String name);
        void onUploadAborted();
        void onBookDeleted(String name);
    }

    private static final char[] TOKEN_ALPHABET =
            "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String FALLBACK_PAGE = "<!doctype html><html lang=zh-CN><head><meta charset=utf-8>"
            + "<meta name=viewport content='width=device-width,initial-scale=1'><title>Summer Read 传书</title></head>"
            + "<body style='background:#0f1117;color:#e1e4ea;font:16px sans-serif;padding:32px'>"
            + "<h2>传书页面资源缺失</h2><p>请重新安装完整 APK。</p></body></html>";

    private final File dir;
    private final String pageHtml;
    private final Listener listener;
    private final String token;
    private final Config config;
    private volatile StatsProvider statsProvider;
    private final AtomicInteger uploaded = new AtomicInteger();

    private volatile Session session;

    public TransferServer(File booksDir, String pageHtml, Listener listener) {
        this(booksDir, pageHtml, listener, Config.DEFAULT);
    }

    public TransferServer(File booksDir, String pageHtml, Listener listener, Config config) {
        this.dir = booksDir;
        String limits = "{txt:" + Limits.bookBytesFor("book.txt", Limits.WEB_BYTES) + ",epub:" + Limits.WEB_BYTES
                + ",backup:" + Limits.MAX_STATS_BACKUP_BYTES + "}";
        this.pageHtml = pageHtml == null || pageHtml.isEmpty() ? FALLBACK_PAGE
                : pageHtml.replace("/*TRANSFER_LIMITS*/ null", limits);
        this.listener = listener;
        this.config = config == null ? Config.DEFAULT : config;
        this.token = generateToken();
        if (!dir.exists()) dir.mkdirs();
    }

    public synchronized boolean start() {
        return startWith(Limits.TRANSFER_PORTS);
    }

    /** 包内可见：测试用固定/临时端口启动，避免和其他进程的 8888 冲突。 */
    synchronized boolean startWith(int[] candidates) {
        if (isRunning()) return true;
        stopLocked();
        int[] ports = candidates == null || candidates.length == 0 ? Limits.TRANSFER_PORTS : candidates;
        for (int candidate : ports) {
            ServerSocket ss = null;
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(candidate));
                Session next = new Session(config, ss);
                session = next;
                cleanTempFiles();
                Thread accept = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        acceptLoop(next);
                    }
                }, "transfer-server");
                accept.setDaemon(true);
                next.acceptThread = accept;
                accept.start();
                return true;
            } catch (Exception error) {
                closeQuietly(ss);
                AppLog.w(TAG, "bind failed port=" + candidate + " " + AppLog.errorClass(error));
            }
        }
        return false;
    }

    /** 停止服务；可重复调用。旧 Session 会在返回前尽可能完成线程回收。 */
    public synchronized void stop() {
        stopLocked();
    }

    private void stopLocked() {
        Session current = session;
        session = null;
        if (current == null) return;
        stopSession(current);
    }

    private void stopSession(Session stopping) {
        stopping.running = false;
        ServerSocket bound = stopping.server;
        stopping.server = null;
        closeQuietly(bound);

        List<Socket> snapshot;
        synchronized (stopping.sockets) {
            snapshot = new ArrayList<Socket>(stopping.sockets);
        }
        // interrupt waiting workers, then close their sockets to unblock slow read/write.
        stopping.workers.shutdownNow();
        for (Socket socket : snapshot) closeQuietly(socket);
        stopping.watchdog.shutdownNow();

        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STOP_WAIT_MS);
        Thread accept = stopping.acceptThread;
        if (accept != null && accept != Thread.currentThread()) {
            long left = remainingMillis(deadline);
            if (left > 0) {
                try {
                    accept.join(left);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        if (!isWorkerThread()) {
            long left = remainingMillis(deadline);
            if (left > 0) {
                try {
                    stopping.workers.awaitTermination(left, TimeUnit.MILLISECONDS);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
            }
            left = remainingMillis(deadline);
            if (left > 0) {
                try {
                    stopping.watchdog.awaitTermination(left, TimeUnit.MILLISECONDS);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        synchronized (stopping.sockets) {
            for (Socket socket : stopping.sockets) closeQuietly(socket);
            stopping.sockets.clear();
        }
        if (accept != null && accept.isAlive()) {
            AppLog.w(TAG, "accept thread still alive after stop");
        }
        if (!stopping.workers.isTerminated()) {
            AppLog.w(TAG, "worker threads still alive after stop");
        }
        AppLog.d(TAG, "stopped");
    }

    public boolean isRunning() {
        Session current = session;
        return current != null && current.running && current.server != null && !current.server.isClosed();
    }

    public int port() {
        Session current = session;
        return current == null ? 0 : current.port;
    }

    public void setStatsProvider(StatsProvider provider) {
        this.statsProvider = provider;
    }

    public String token() {
        return token;
    }

    public int uploadedCount() {
        return uploaded.get();
    }

    /** 不带令牌的地址，用于手表上手动抄写；每次都重新取 IP，Wi-Fi 换地址后刷新可见。 */
    public interface AddressProvider { String address(); }
    private volatile AddressProvider addressProvider;

    public void setAddressProvider(AddressProvider provider) { addressProvider = provider; }

    public String host() {
        AddressProvider provider = addressProvider;
        String address = provider == null ? localIp() : provider.address();
        if (address == null) return null;
        return "http://" + address + ":" + port();
    }

    /** 二维码载荷：完整地址 + 令牌。 */
    public String url() {
        String base = host();
        return base == null ? null : base + "/?token=" + token;
    }

    // ---- 测试观测 -------------------------------------------------------

    int activeClientCount() {
        Session current = session;
        if (current == null) return 0;
        synchronized (current.sockets) {
            return current.sockets.size();
        }
    }

    int peakClientCount() {
        Session current = session;
        return current == null ? 0 : current.peakClients.get();
    }

    int workerPoolSize() {
        Session current = session;
        return current == null ? 0 : current.workers.getPoolSize();
    }

    int queuedClientCount() {
        Session current = session;
        return current == null ? 0 : current.workers.getQueue().size();
    }

    private void acceptLoop(Session own) {
        ServerSocket bound = own.server;
        try {
            while (own.running && own.server == bound) {
                Socket socket;
                try {
                    socket = bound.accept();
                } catch (IOException error) {
                    // stop()/close 会走到这里；不退化成空转。
                    break;
                }
                if (!own.running) {
                    closeQuietly(socket);
                    break;
                }
                if (!own.permits.tryAcquire()) {
                    reject(socket, 503, "服务器繁忙，请稍后重试");
                    continue;
                }
                own.sockets.add(socket);
                own.peakClients.accumulateAndGet(own.sockets.size(), Math::max);
                try {
                    own.workers.execute(new Runnable() {
                        @Override
                        public void run() {
                            handle(own, socket);
                        }
                    });
                } catch (RejectedExecutionException error) {
                    // 有界队列满：不创建新线程，直接关闭连接并归还许可。
                    own.sockets.remove(socket);
                    own.permits.release();
                    AppLog.w(TAG, "worker queue full; rejecting client");
                    reject(socket, 503, "服务器繁忙，请稍后重试");
                }
            }
        } catch (Throwable error) {
            AppLog.e(TAG, "accept loop failed " + AppLog.errorClass(error), error);
        } finally {
            // 只有仍是当前 Session 时才标记停止，旧线程不会误伤刚重启的新服务。
            if (own.server == bound) own.running = false;
        }
    }

    private void reject(Socket socket, int code, String message) {
        if (socket == null) return;
        try {
            socket.setSoTimeout(500);
            BufferedOutputStream out = new BufferedOutputStream(socket.getOutputStream());
            writeJson(out, code, "busy", message);
        } catch (Exception ignored) {
            // 拒绝路径尽力而为，最终一定关闭 Socket。
        } finally {
            closeQuietly(socket);
        }
    }

    private void handle(Session own, Socket socket) {
        ScheduledFuture<?> deadlineTask = null;
        try {
            if (!own.running) return;
            socket.setSoTimeout(own.config.headerTimeoutMs);
            // 单次 read 超时只能防住“完全不动”的连接；这里再加整个请求的总时限，
            // 由 watchdog 到点关闭 Socket，慢速滴字节和慢速下载也会被终止。
            try {
                deadlineTask = own.watchdog.schedule(new Runnable() {
                    @Override
                    public void run() {
                        closeQuietly(socket);
                    }
                }, own.config.requestTimeoutMs, TimeUnit.MILLISECONDS);
            } catch (RejectedExecutionException stopped) {
                // stop() 已经关掉 watchdog：安静退出，不把正常停止记成服务端错误。
                return;
            }
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(own.config.requestTimeoutMs);

            BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
            BufferedOutputStream out = new BufferedOutputStream(socket.getOutputStream());

            Request request = readRequest(in);
            if (request == null) {
                writeJson(out, 400, "error", "请求格式错误");
                return;
            }
            socket.setSoTimeout(own.config.socketTimeoutMs);
            checkDeadline(deadline);

            if (!tokenMatches(request.query.get("token"), token)) {
                writeJson(out, 401, "error", "未授权：请通过手表二维码重新进入传书页");
                return;
            }
            route(own, request, in, out, deadline);
        } catch (SocketTimeoutException error) {
            AppLog.d(TAG, "client request timed out");
        } catch (SocketException error) {
            // 客户端主动断开/服务停止属于正常路径，不产生错误级日志。
            AppLog.d(TAG, "client disconnected " + AppLog.errorClass(error));
        } catch (IOException error) {
            if (own.running) AppLog.w(TAG, "request io failed " + AppLog.errorClass(error));
            else AppLog.d(TAG, "request stopped");
        } catch (Throwable error) {
            AppLog.e(TAG, "request failed " + AppLog.errorClass(error), error);
        } finally {
            if (deadlineTask != null) deadlineTask.cancel(false);
            own.sockets.remove(socket);
            own.permits.release();
            closeQuietly(socket);
        }
    }

    private void route(Session own, Request req, InputStream in, OutputStream out, long deadline) throws IOException {
        String path = req.path;
        String method = req.method;

        if ("GET".equals(method) && ("/".equals(path) || "".equals(path))) {
            byte[] body = pageHtml.getBytes(StandardCharsets.UTF_8);
            writeHead(out, 200, "text/html; charset=utf-8", body.length);
            out.write(body);
            out.flush();
            return;
        }
        if ("GET".equals(method) && "/favicon.ico".equals(path)) {
            writeHead(out, 204, null, 0);
            out.flush();
            return;
        }
        if ("GET".equals(method) && "/status".equals(path)) {
            writeBody(out, 200, "application/json; charset=utf-8",
                    ("{\"status\":\"ok\",\"uploaded\":" + uploaded.get() + "}").getBytes(StandardCharsets.UTF_8));
            return;
        }
        if ("GET".equals(method) && "/api/books".equals(path)) {
            writeBody(out, 200, "application/json; charset=utf-8",
                    bookListJson().getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (("POST".equals(method) || "DELETE".equals(method)) && "/api/books/delete".equals(path)) {
            deleteBook(own, req, out);
            return;
        }
        if ("GET".equals(method) && ("/api/download".equals(path) || "/download".equals(path))) {
            download(own, req, out, deadline);
            return;
        }
        if ("GET".equals(method) && "/api/stats/export".equals(path)) {
            exportStats(own, req, out);
            return;
        }
        if ("POST".equals(method) && "/api/stats/import".equals(path)) {
            importStats(own, req, in, out, deadline);
            return;
        }
        if ("GET".equals(method) && "/api/upload-check".equals(path)) {
            String name = cleanName(req.query.get("filename"));
            if (name == null || !isSupported(name)) {
                writeJson(out, 400, "error", "请选择 TXT 或 EPUB 文件");
            } else if (BookFileCoordinator.exists(new File(dir, name))) {
                writeJson(out, 409, "conflict", "书架已有同名书籍：" + name);
            } else {
                writeJson(out, 200, "ok", "可以上传");
            }
            return;
        }
        if ("POST".equals(method) && "/upload".equals(path)) {
            upload(own, req, in, out, deadline);
            return;
        }
        writeJson(out, 404, "error", "Not Found");
    }

    private void deleteBook(Session own, Request req, OutputStream out) throws IOException {
        if (!isCurrent(own)) return;
        String raw = first(req.query.get("name"), req.query.get("filename"));
        if (raw == null || raw.trim().isEmpty()) {
            writeJson(out, 400, "error", "缺少书籍名称");
            return;
        }
        String name = cleanName(raw);
        File file = name == null ? null : new File(dir, name);
        if (file == null || !BookFileCoordinator.delete(file)) {
            writeJson(out, 404, "error", "书籍不存在或删除失败");
            return;
        }
        notifyBookDeleted(name);
        writeJson(out, 200, "ok", "已删除");
    }

    private void download(Session own, Request req, OutputStream out, long deadline) throws IOException {
        String raw = first(req.query.get("name"), req.query.get("filename"));
        String name = cleanName(raw);
        File file = name == null ? null : new File(dir, name);
        if (file == null || !file.isFile()) {
            writeJson(out, 404, "error", "书籍不存在");
            return;
        }
        long length = file.length();
        String type = name.toLowerCase(Locale.US).endsWith(".epub")
                ? "application/epub+zip" : "text/plain; charset=utf-8";
        String ascii = name.replaceAll("[^\\x20-\\x7E]", "_").replace("\"", "_").replace(";", "_");
        if (ascii.trim().isEmpty()) ascii = "book";
        String encoded = URLEncoder.encode(name, "UTF-8").replace("+", "%20");
        writeHead(out, 200, type, length,
                "Content-Disposition: attachment; filename=\"" + ascii + "\"; filename*=UTF-8''" + encoded);
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = fis.read(buf)) > 0) {
                checkDeadline(deadline);
                if (!own.running) return;
                out.write(buf, 0, n);
            }
            out.flush();
        }
    }

    private void exportStats(Session own, Request req, OutputStream out) throws IOException {
        StatsProvider provider = statsProvider;
        if (provider == null) {
            writeJson(out, 503, "error", "阅读数据备份暂不可用");
            return;
        }
        boolean csv = "csv".equalsIgnoreCase(req.query.get("format"));
        String body;
        try {
            body = csv ? provider.exportCsv() : provider.exportJson();
        } catch (Exception error) {
            AppLog.w(TAG, "stats export failed " + AppLog.errorClass(error));
            writeJson(out, 500, "error", "导出失败");
            return;
        }
        if (!isCurrent(own)) return;
        String type = csv ? "text/csv; charset=utf-8" : "application/json; charset=utf-8";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String ext = csv ? "csv" : "json";
        String name = "summerread-reading-data-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                .format(new java.util.Date()) + "." + ext;
        writeHead(out, 200, type, bytes.length,
                "Content-Disposition: attachment; filename=\"" + name + "\"");
        out.write(bytes);
        out.flush();
    }

    private void importStats(Session own, Request req, InputStream in, OutputStream out, long deadline) throws IOException {
        StatsProvider provider = statsProvider;
        if (provider == null) {
            writeJson(out, 503, "error", "阅读数据备份暂不可用");
            return;
        }
        long length = -1;
        String cl = req.headers.get("content-length");
        if (cl != null) {
            try { length = Long.parseLong(cl.trim()); } catch (NumberFormatException ignored) { }
        }
        if (length <= 0 || length > Limits.MAX_STATS_BACKUP_BYTES) {
            writeJson(out, 413, "error", "备份文件为空或过大");
            return;
        }
        byte[] body = new byte[(int) length];
        int off = 0;
        while (off < body.length) {
            checkDeadline(deadline);
            int n = in.read(body, off, body.length - off);
            if (n < 0) break;
            off += n;
        }
        if (off != body.length) {
            writeJson(out, 400, "error", "备份文件读取不完整");
            return;
        }
        ReadingRestoreResult result;
        try {
            result = provider.importJson(new String(body, StandardCharsets.UTF_8));
        } catch (Exception error) {
            AppLog.w(TAG, "stats import failed " + AppLog.errorClass(error));
            writeJson(out, 500, "error", "恢复失败");
            return;
        }
        if (!isCurrent(own)) return;
        if (!result.getOk()) {
            writeJson(out, 400, "error", result.getMessage());
            return;
        }
        writeJson(out, 200, "ok", result.getMessage());
    }

    private void upload(Session own, Request req, InputStream in, OutputStream out, long deadline) throws IOException {
        try {
            if (!own.uploadLock.tryLock(own.config.uploadLockTimeoutMs, TimeUnit.MILLISECONDS)) {
                writeJson(out, 503, "busy", "已有上传任务，请稍后重试");
                return;
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return;
        }
        try {
            uploadLocked(own, req, in, out, deadline);
        } finally {
            own.uploadLock.unlock();
        }
    }

    private void uploadLocked(Session own, Request req, InputStream in, OutputStream out, long deadline) throws IOException {
        if (!isCurrent(own)) return;
        String raw = first(req.query.get("filename"), req.query.get("name"));
        String header = req.headers.get("x-filename");
        if (header != null && !header.isEmpty()) {
            String decoded = urlDecode(header);
            if (decoded != null && !decoded.isEmpty()) raw = decoded;
        }
        String name = cleanName(raw);
        if (name == null) {
            writeJson(out, 400, "error", "缺少文件名");
            return;
        }
        if (!isSupported(name)) {
            writeJson(out, 400, "error", "仅支持 .txt / .epub 格式");
            return;
        }

        long declared = -1;
        String lengthHeader = req.headers.get("content-length");
        if (lengthHeader != null) {
            try {
                declared = Long.parseLong(lengthHeader.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        boolean chunked = "chunked".equalsIgnoreCase(req.headers.get("transfer-encoding"));
        if (!chunked && declared <= 0) {
            writeJson(out, 400, "error", "缺少文件长度");
            return;
        }
        long maxBytes = Limits.bookBytesFor(name, Limits.WEB_BYTES);
        if (declared > maxBytes) {
            writeJson(out, 413, "error", "文件超过 " + Limits.sizeLabel(maxBytes) + " 上传上限");
            return;
        }

        File target = new File(dir, name);
        boolean overwrite = "1".equals(req.query.get("overwrite"));
        // Report a late name conflict after the bounded request body is consumed.
        // Closing with unread bytes can hide the 409 behind a TCP reset on large uploads.
        File temp = File.createTempFile(".upload-", ".tmp", dir);
        long total = 0;
        boolean overflow = false;
        boolean aborted = false;
        notifyUploadStarted(own, name, declared);
        try {
            try (FileOutputStream fos = new FileOutputStream(temp)) {
                byte[] buf = new byte[32768];
                long lastNotify = 0;
                int lastPercent = -1;
                if (chunked) {
                    int chunks = 0;
                    while (true) {
                        checkDeadline(deadline);
                        if (!own.running) {
                            aborted = true;
                            break;
                        }
                        if (++chunks > MAX_CHUNKS) throw new IOException("too many chunks");
                        String line = readLine(in);
                        if (line == null) throw new IOException("chunk size missing");
                        int semi = line.indexOf(';');
                        String hex = (semi >= 0 ? line.substring(0, semi) : line).trim();
                        long chunkSize;
                        try {
                            chunkSize = Long.parseLong(hex, 16);
                        } catch (NumberFormatException error) {
                            throw new IOException("bad chunk size");
                        }
                        if (chunkSize == 0) {
                            while (true) {
                                checkDeadline(deadline);
                                String trailer = readLine(in);
                                if (trailer == null || trailer.isEmpty()) break;
                            }
                            break;
                        }
                        long left = chunkSize;
                        while (left > 0) {
                            checkDeadline(deadline);
                            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                            if (n < 0) throw new IOException("unexpected eof");
                            fos.write(buf, 0, n);
                            total += n;
                            left -= n;
                            if (total > maxBytes) {
                                overflow = true;
                                break;
                            }
                            lastNotify = notifyProgress(own, name, total, declared, lastNotify, lastPercent);
                            lastPercent = percentOf(total, declared);
                            if (!own.running) {
                                aborted = true;
                                break;
                            }
                        }
                        if (overflow || aborted) break;
                        readLine(in); // 分块末尾的 \r\n
                    }
                } else {
                    long left = declared;
                    while (left > 0) {
                        checkDeadline(deadline);
                        int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                        if (n < 0) break;
                        fos.write(buf, 0, n);
                        total += n;
                        left -= n;
                        if (total > maxBytes) {
                            overflow = true;
                            break;
                        }
                        lastNotify = notifyProgress(own, name, total, declared, lastNotify, lastPercent);
                        lastPercent = percentOf(total, declared);
                        if (!own.running) {
                            aborted = true;
                            break;
                        }
                    }
                }
            }
        } catch (SocketTimeoutException error) {
            temp.delete();
            notifyUploadAborted(own);
            throw error;
        } catch (Exception error) {
            temp.delete();
            notifyUploadAborted(own);
            if (own.running) AppLog.w(TAG, "upload failed " + AppLog.errorClass(error));
            else AppLog.d(TAG, "upload stopped");
            try {
                writeJson(out, 500, "error", "传输中断，已取消保存");
            } catch (IOException ignored) {
                // 客户端已断开时无法回写错误。
            }
            return;
        }

        if (overflow) {
            temp.delete();
            notifyUploadAborted(own);
            writeJson(out, 413, "error", "文件超过 " + Limits.sizeLabel(maxBytes) + " 上传上限");
            return;
        }
        if (aborted) {
            temp.delete();
            notifyUploadAborted(own);
            return;
        }
        if (!chunked && total < declared) {
            temp.delete();
            notifyUploadAborted(own);
            writeJson(out, 400, "error", "文件传输中断，已取消保存");
            return;
        }

        // Both paths share a directory. Android's rename replaces an existing file
        // in one operation; never unlink the previous book to retry a failed rename.
        BookFileCoordinator.Result result = BookFileCoordinator.publish(temp, target, overwrite);
        if (result != BookFileCoordinator.Result.Saved) {
            temp.delete();
            notifyUploadAborted(own);
            if (result == BookFileCoordinator.Result.Conflict) {
                writeJson(out, 409, "conflict", "书架已有同名书籍：" + name);
            } else {
                writeJson(out, 500, "error", "保存失败");
            }
            return;
        }
        uploaded.incrementAndGet();
        notifyUploadSaved(own, name);
        writeJson(out, 200, "ok", "已存入书架");
    }

    private long notifyProgress(Session own, String name, long total, long declared, long lastNotify, int lastPercent) {
        // Bound UI callbacks even when a fast transfer crosses many percentages.
        long now = System.nanoTime() / 1000000L;
        if (now - lastNotify >= 200) {
            float progress = declared > 0
                    ? Math.max(0.05f, Math.min(0.98f, total / (float) declared))
                    : 0.5f;
            notifyUploadProgress(own, name, progress, total, declared);
            return now;
        }
        return lastNotify;
    }

    private static int percentOf(long total, long declared) {
        if (declared <= 0) return 0;
        return (int) Math.min(98, total * 100 / declared);
    }

    private void notifyUploadStarted(Session own, String name, long total) {
        if (!isCurrent(own) || listener == null) return;
        try {
            listener.onUploadStarted(name, total);
        } catch (Throwable error) {
            AppLog.w(TAG, "upload start callback failed " + AppLog.errorClass(error));
        }
    }

    private void notifyUploadProgress(Session own, String name, float progress, long read, long total) {
        if (!isCurrent(own) || listener == null) return;
        try {
            listener.onUploadProgress(name, progress, read, total);
        } catch (Throwable error) {
            AppLog.w(TAG, "upload progress callback failed " + AppLog.errorClass(error));
        }
    }

    private void notifyUploadSaved(Session own, String name) {
        if (!isCurrent(own) || listener == null) return;
        try {
            listener.onUploadSaved(name);
        } catch (Throwable error) {
            AppLog.w(TAG, "upload saved callback failed " + AppLog.errorClass(error));
        }
    }

    private void notifyUploadAborted(Session own) {
        if (!isCurrent(own) || listener == null) return;
        try {
            listener.onUploadAborted();
        } catch (Throwable error) {
            AppLog.w(TAG, "upload aborted callback failed " + AppLog.errorClass(error));
        }
    }

    private void notifyBookDeleted(String name) {
        if (listener == null) return;
        try {
            listener.onBookDeleted(name);
        } catch (Throwable error) {
            AppLog.w(TAG, "book deleted callback failed " + AppLog.errorClass(error));
        }
    }

    private boolean isCurrent(Session own) {
        return own != null && session == own && own.running;
    }

    private static void checkDeadline(long deadline) throws SocketTimeoutException {
        if (System.nanoTime() > deadline) throw new SocketTimeoutException("request deadline exceeded");
    }

    private String bookListJson() {
        List<File> books = new ArrayList<File>();
        for (File file : BookFileCoordinator.list(dir)) {
            if (file.isFile() && isSupported(file.getName())) books.add(file);
        }
        Collections.sort(books, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                long ta = a.lastModified();
                long tb = b.lastModified();
                if (ta != tb) return ta > tb ? -1 : 1;
                return 0;
            }
        });
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < books.size(); i++) {
            File f = books.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"name\":").append(jsonString(f.getName()))
                    .append(",\"size\":").append(f.length())
                    .append(",\"modified\":").append(f.lastModified()).append('}');
        }
        return sb.append(']').toString();
    }

    private void cleanTempFiles() {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (f.isFile() && n.startsWith(".upload-") && n.endsWith(".tmp")) f.delete();
        }
    }

    private static ThreadFactory threadFactory(String prefix) {
        final AtomicInteger count = new AtomicInteger();
        return new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, prefix + count.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }
        };
    }

    private static boolean isWorkerThread() {
        return Thread.currentThread().getName().startsWith("transfer-worker-");
    }

    private static long remainingMillis(long deadline) {
        long left = deadline - System.nanoTime();
        if (left <= 0) return 0;
        return TimeUnit.NANOSECONDS.toMillis(left);
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Exception ignored) {
        }
    }

    private static String generateToken() {
        StringBuilder sb = new StringBuilder(12);
        for (int i = 0; i < 12; i++) {
            sb.append(TOKEN_ALPHABET[RANDOM.nextInt(TOKEN_ALPHABET.length)]);
        }
        return sb.toString();
    }

    private static boolean tokenMatches(String presented, String expected) {
        if (presented == null || presented.isEmpty()) return false;
        return MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isSupported(String name) {
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".txt") || lower.endsWith(".epub");
    }

    private static String cleanName(String raw) {
        if (raw == null) return null;
        String name = raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        StringBuilder clean = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\t' || ch == '\u0000') continue;
            clean.append(ch < 0x20 ? '_' : ch);
        }
        name = clean.toString().trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name) || name.startsWith(".")) return null;
        return name;
    }

    private static String first(String a, String b) {
        if (a != null && !a.isEmpty()) return a;
        return b;
    }

    static String jsonString(String s) {
        return TransferHttpCodec.jsonString(s);
    }

    static String localIp() {
        try {
            Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface ni : Collections.list(all)) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String n = ni.getName() == null ? "" : ni.getName();
                if (n.startsWith("rmnet") || n.startsWith("dummy")) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception error) {
            AppLog.d(TAG, "local ip lookup failed " + AppLog.errorClass(error));
        }
        return null;
    }
}

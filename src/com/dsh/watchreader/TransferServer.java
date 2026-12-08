package com.dsh.watchreader;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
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
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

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
 */
public class TransferServer {

    /** 阅读时长备份由 MainActivity 注入，测试服务器可不设置。 */
    public interface StatsProvider {
        String exportJson() throws Exception;
        String exportCsv() throws Exception;
        StatsBackup.Result importJson(String json) throws Exception;
    }

    public interface Listener {
        void onUploadStarted(String name, long totalBytes);
        void onUploadProgress(String name, float progress, long bytesRead, long totalBytes);
        void onUploadSaved(String name);
        void onUploadAborted();
        void onBookDeleted(String name);
    }

    private static final int MAX_HEAD_BYTES = 64 * 1024;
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
    private volatile StatsProvider statsProvider;
    private final Object uploadLock = new Object();
    private final Set<Socket> clients = Collections.synchronizedSet(new HashSet<Socket>());
    private final AtomicInteger uploaded = new AtomicInteger();

    private volatile boolean running;
    private volatile ServerSocket server;
    private volatile int port;
    private Thread acceptThread;

    public TransferServer(File booksDir, String pageHtml, Listener listener) {
        this.dir = booksDir;
        String limits = "{txt:" + Limits.bookBytesFor("book.txt", Limits.WEB_BYTES) + ",epub:" + Limits.WEB_BYTES
                + ",backup:" + Limits.MAX_STATS_BACKUP_BYTES + "}";
        this.pageHtml = pageHtml == null || pageHtml.isEmpty() ? FALLBACK_PAGE
                : pageHtml.replace("/*TRANSFER_LIMITS*/ null", limits);
        this.listener = listener;
        this.token = generateToken();
        if (!dir.exists()) dir.mkdirs();
    }

    public synchronized boolean start() {
        if (running) return true;
        int[] candidates = Limits.TRANSFER_PORTS;
        for (int candidate : candidates) {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(candidate));
                server = ss;
                port = ss.getLocalPort();
                running = true;
                cleanTempFiles();
                final ServerSocket bound = ss;
                acceptThread = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        acceptLoop(bound);
                    }
                }, "transfer-server");
                acceptThread.setDaemon(true);
                acceptThread.start();
                return true;
            } catch (Exception ignored) {
                // 端口占用 / 权限问题：换下一个候选端口
            }
        }
        return false;
    }

    public synchronized void stop() {
        running = false;
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        server = null;
        synchronized (clients) {
            for (Socket s : clients) {
                try {
                    s.close();
                } catch (IOException ignored) {
                }
            }
            clients.clear();
        }
    }

    public boolean isRunning() {
        return running && server != null;
    }

    public int port() {
        return port;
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
        return "http://" + address + ":" + port;
    }

    /** 二维码载荷：完整地址 + 令牌。 */
    public String url() {
        String base = host();
        return base == null ? null : base + "/?token=" + token;
    }

    private void acceptLoop(ServerSocket bound) {
        try {
            while (running && server == bound) {
                try {
                    final Socket socket = bound.accept();
                    clients.add(socket);
                    Thread t = new Thread(new Runnable() {
                        @Override
                        public void run() {
                            handle(socket);
                        }
                    }, "transfer-client");
                    t.setDaemon(true);
                    t.start();
                } catch (IOException e) {
                    // 关闭或绑定 socket 异常：退出本监听线程，避免 stop/start 时旧线程空转
                    return;
                }
            }
        } finally {
            // 只有仍是当前监听 socket 时才标记停止，避免旧线程误伤刚重启的新服务
            if (server == bound) running = false;
        }
    }

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(Limits.TRANSFER_SOCKET_TIMEOUT_MS);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
            BufferedOutputStream out = new BufferedOutputStream(socket.getOutputStream());

            Request request = readRequest(in);
            if (request == null) return;

            if (!tokenMatches(request.query.get("token"), token)) {
                writeJson(out, 401, "error", "未授权：请通过手表二维码重新进入传书页");
                return;
            }
            route(request, in, out);
        } catch (Exception ignored) {
        } finally {
            clients.remove(socket);
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void route(Request req, InputStream in, OutputStream out) throws IOException {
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
            deleteBook(req, out);
            return;
        }
        if ("GET".equals(method) && ("/api/download".equals(path) || "/download".equals(path))) {
            download(req, out);
            return;
        }
        if ("GET".equals(method) && "/api/stats/export".equals(path)) {
            exportStats(req, out);
            return;
        }
        if ("POST".equals(method) && "/api/stats/import".equals(path)) {
            importStats(req, in, out);
            return;
        }
        if ("GET".equals(method) && "/api/upload-check".equals(path)) {
            String name = cleanName(req.query.get("filename"));
            if (name == null || !isSupported(name)) {
                writeJson(out, 400, "error", "请选择 TXT 或 EPUB 文件");
            } else if (new File(dir, name).exists()) {
                writeJson(out, 409, "conflict", "书架已有同名书籍：" + name);
            } else {
                writeJson(out, 200, "ok", "可以上传");
            }
            return;
        }
        if ("POST".equals(method) && "/upload".equals(path)) {
            upload(req, in, out);
            return;
        }
        writeJson(out, 404, "error", "Not Found");
    }

    private void deleteBook(Request req, OutputStream out) throws IOException {
        String raw = first(req.query.get("name"), req.query.get("filename"));
        if (raw == null || raw.trim().isEmpty()) {
            writeJson(out, 400, "error", "缺少书籍名称");
            return;
        }
        String name = cleanName(raw);
        File file = name == null ? null : new File(dir, name);
        if (file == null || !file.isFile()) {
            writeJson(out, 404, "error", "书籍不存在");
            return;
        }
        if (!file.delete()) {
            writeJson(out, 500, "error", "删除失败");
            return;
        }
        listener.onBookDeleted(name);
        writeJson(out, 200, "ok", "已删除");
    }

    private void download(Request req, OutputStream out) throws IOException {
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
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(file);
            byte[] buf = new byte[32768];
            int n;
            while ((n = fis.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            if (fis != null) try { fis.close(); } catch (IOException ignored) { }
        }
    }

    private void exportStats(Request req, OutputStream out) throws IOException {
        StatsProvider provider = statsProvider;
        if (provider == null) {
            writeJson(out, 503, "error", "阅读时长备份暂不可用");
            return;
        }
        boolean csv = "csv".equalsIgnoreCase(req.query.get("format"));
        String body;
        try {
            body = csv ? provider.exportCsv() : provider.exportJson();
        } catch (Exception e) {
            writeJson(out, 500, "error", "导出失败");
            return;
        }
        String type = csv ? "text/csv; charset=utf-8" : "application/json; charset=utf-8";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String ext = csv ? "csv" : "json";
        String name = "summerread-reading-stats-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                .format(new java.util.Date()) + "." + ext;
        writeHead(out, 200, type, bytes.length,
                "Content-Disposition: attachment; filename=\"" + name + "\"");
        out.write(bytes);
        out.flush();
    }

    private void importStats(Request req, InputStream in, OutputStream out) throws IOException {
        StatsProvider provider = statsProvider;
        if (provider == null) {
            writeJson(out, 503, "error", "阅读时长备份暂不可用");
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
            int n = in.read(body, off, body.length - off);
            if (n < 0) break;
            off += n;
        }
        if (off != body.length) {
            writeJson(out, 400, "error", "备份文件读取不完整");
            return;
        }
        StatsBackup.Result r;
        try {
            r = provider.importJson(new String(body, StandardCharsets.UTF_8));
        } catch (Exception e) {
            writeJson(out, 500, "error", "恢复失败");
            return;
        }
        if (!r.ok) {
            writeJson(out, 400, "error", r.message);
            return;
        }
        writeJson(out, 200, "ok", r.message);
    }

    private void upload(Request req, InputStream in, OutputStream out) throws IOException {
        synchronized (uploadLock) {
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
            File temp = new File(dir, ".upload-" + System.nanoTime() + "-" + token.substring(0, 4) + ".tmp");
            long total = 0;
            boolean overflow = false;
            boolean aborted = false;
            listener.onUploadStarted(name, declared);
            try {
                FileOutputStream fos = new FileOutputStream(temp);
                try {
                    byte[] buf = new byte[32768];
                    long lastNotify = 0;
                    int lastPercent = -1;
                    if (chunked) {
                        while (true) {
                            String line = readLine(in);
                            if (line == null) throw new IOException("chunk size missing");
                            int semi = line.indexOf(';');
                            String hex = (semi >= 0 ? line.substring(0, semi) : line).trim();
                            long chunkSize;
                            try {
                                chunkSize = Long.parseLong(hex, 16);
                            } catch (NumberFormatException e) {
                                throw new IOException("bad chunk size");
                            }
                            if (chunkSize == 0) {
                                while (true) {
                                    String trailer = readLine(in);
                                    if (trailer == null || trailer.isEmpty()) break;
                                }
                                break;
                            }
                            long left = chunkSize;
                            while (left > 0) {
                                int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                                if (n < 0) throw new IOException("unexpected eof");
                                fos.write(buf, 0, n);
                                total += n;
                                left -= n;
                                if (total > maxBytes) {
                                    overflow = true;
                                    break;
                                }
                                lastNotify = notifyProgress(name, total, declared, lastNotify, lastPercent);
                                lastPercent = percentOf(total, declared);
                                if (!running) {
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
                            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                            if (n < 0) break;
                            fos.write(buf, 0, n);
                            total += n;
                            left -= n;
                            if (total > maxBytes) {
                                overflow = true;
                                break;
                            }
                            lastNotify = notifyProgress(name, total, declared, lastNotify, lastPercent);
                            lastPercent = percentOf(total, declared);
                            if (!running) {
                                aborted = true;
                                break;
                            }
                        }
                    }
                } finally {
                    fos.close();
                }
            } catch (Exception e) {
                temp.delete();
                listener.onUploadAborted();
                writeJson(out, 500, "error", "传输中断，已取消保存");
                return;
            }

            if (overflow) {
                temp.delete();
                listener.onUploadAborted();
                writeJson(out, 413, "error", "文件超过 " + Limits.sizeLabel(maxBytes) + " 上传上限");
                return;
            }
            if (aborted) {
                temp.delete();
                listener.onUploadAborted();
                return;
            }
            if (!chunked && total < declared) {
                temp.delete();
                listener.onUploadAborted();
                writeJson(out, 400, "error", "文件传输中断，已取消保存");
                return;
            }

            // Both paths share a directory. Android's rename replaces an existing file
            // in one operation; never unlink the previous book to retry a failed rename.
            boolean conflict;
            boolean saved;
            synchronized (TransferServer.class) {
                // A local import may have published this name while the upload was in flight.
                conflict = !overwrite && target.exists();
                saved = !conflict && temp.renameTo(target);
            }
            if (!saved) {
                temp.delete();
                listener.onUploadAborted();
                if (conflict) writeJson(out, 409, "conflict", "书架已有同名书籍：" + name);
                else writeJson(out, 500, "error", "保存失败");
                return;
            }
            uploaded.incrementAndGet();
            listener.onUploadSaved(name);
            writeJson(out, 200, "ok", "已存入书架");
        }
    }

    private long notifyProgress(String name, long total, long declared, long lastNotify, int lastPercent) {
        // Bound UI callbacks even when a fast transfer crosses many percentages.
        long now = System.nanoTime() / 1000000L;
        if (now - lastNotify >= 200) {
            float p = declared > 0
                    ? Math.max(0.05f, Math.min(0.98f, total / (float) declared))
                    : 0.5f;
            listener.onUploadProgress(name, p, total, declared);
            return now;
        }
        return lastNotify;
    }

    private static int percentOf(long total, long declared) {
        if (declared <= 0) return 0;
        return (int) Math.min(98, total * 100 / declared);
    }

    private String bookListJson() {
        List<File> books = new ArrayList<File>();
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && isSupported(f.getName())) books.add(f);
            }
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

    // ---- HTTP 读写 ----

    private static Request readRequest(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int b;
        int p3 = -1, p2 = -1, p1 = -1;
        while ((b = in.read()) != -1) {
            head.write(b);
            if (b == '\n' && p1 == '\r' && p2 == '\n' && p3 == '\r') break;
            p3 = p2;
            p2 = p1;
            p1 = b;
            if (head.size() > MAX_HEAD_BYTES) return null;
        }
        if (head.size() == 0) return null;
        String text = new String(head.toByteArray(), StandardCharsets.UTF_8);
        String[] lines = text.split("\r\n");
        if (lines.length == 0) return null;
        String[] firstLine = lines[0].split(" ");
        if (firstLine.length < 2) return null;
        Request req = new Request();
        req.method = firstLine[0].toUpperCase(Locale.US);
        String target = firstLine[1];
        int q = target.indexOf('?');
        req.path = q >= 0 ? target.substring(0, q) : target;
        req.query = parseQuery(q >= 0 ? target.substring(q + 1) : "");
        for (int i = 1; i < lines.length; i++) {
            int c = lines[i].indexOf(':');
            if (c > 0) {
                req.headers.put(lines[i].substring(0, c).trim().toLowerCase(Locale.US),
                        lines[i].substring(c + 1).trim());
            }
        }
        return req;
    }

    private static Map<String, String> parseQuery(String raw) {
        Map<String, String> query = new LinkedHashMap<String, String>();
        if (raw == null || raw.isEmpty()) return query;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            String value = eq >= 0 ? pair.substring(eq + 1) : "";
            String k = urlDecode(key);
            String v = urlDecode(value);
            query.put(k == null ? key : k, v == null ? value : v);
        }
        return query;
    }

    private static String urlDecode(String s) {
        if (s == null) return null;
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 8192) throw new IOException("line too long");
        }
        if (b == -1 && buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.US_ASCII);
    }

    private static void writeJson(OutputStream out, int code, String status, String message) throws IOException {
        String body = "{\"status\":\"" + status + "\",\"message\":" + jsonString(message) + "}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        writeBody(out, code, "application/json; charset=utf-8", bytes);
    }

    private static void writeBody(OutputStream out, int code, String type, byte[] body) throws IOException {
        writeHead(out, code, type, body.length);
        out.write(body);
        out.flush();
    }

    private static void writeHead(OutputStream out, int code, String type, long length,
                                  String... extraHeaders) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
        if (type != null && !type.isEmpty()) sb.append("Content-Type: ").append(type).append("\r\n");
        if (length >= 0) sb.append("Content-Length: ").append(length).append("\r\n");
        sb.append("Cache-Control: no-store\r\n");
        for (String h : extraHeaders) sb.append(h).append("\r\n");
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 204: return "No Content";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 404: return "Not Found";
            case 409: return "Conflict";
            case 413: return "Payload Too Large";
            case 500: return "Internal Server Error";
            default: return "OK";
        }
    }

    static String jsonString(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 2);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.append('"').toString();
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
        } catch (Exception ignored) {
        }
        return null;
    }

    private static class Request {
        String method;
        String path;
        Map<String, String> query = new HashMap<String, String>();
        Map<String, String> headers = new HashMap<String, String>();
    }
}

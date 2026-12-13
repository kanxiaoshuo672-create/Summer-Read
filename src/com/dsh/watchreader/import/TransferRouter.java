package com.dsh.watchreader.imports;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

import com.dsh.watchreader.imports.TransferHttpCodec.Request;

import static com.dsh.watchreader.imports.TransferHttpCodec.writeBody;
import static com.dsh.watchreader.imports.TransferHttpCodec.writeHead;
import static com.dsh.watchreader.imports.TransferHttpCodec.writeJson;

/**
 * HTTP 路由分发。
 *
 * [resolve] 是纯 method/path → Route 映射，可以脱离 Socket 测试；[route] 只负责
 * 把请求交给对应处理器，不包含文件操作和上传体解析。
 */
final class TransferRouter {
    enum Route {
        PAGE,
        FAVICON,
        STATUS,
        BOOKS,
        DELETE,
        DOWNLOAD,
        STATS_EXPORT,
        STATS_IMPORT,
        UPLOAD_CHECK,
        UPLOAD,
        NOT_FOUND,
    }

    private final String pageHtml;
    private final TransferFileHandler files;
    private final TransferUploadHandler uploads;
    private final TransferStatsHandler stats;
    private final TransferEvents events;

    TransferRouter(
            String pageHtml,
            TransferFileHandler files,
            TransferUploadHandler uploads,
            TransferStatsHandler stats,
            TransferEvents events) {
        this.pageHtml = pageHtml;
        this.files = files;
        this.uploads = uploads;
        this.stats = stats;
        this.events = events;
    }

    static Route resolve(String method, String path) {
        if (method == null || path == null) return Route.NOT_FOUND;
        if ("GET".equals(method) && ("/".equals(path) || "".equals(path))) return Route.PAGE;
        if ("GET".equals(method) && "/favicon.ico".equals(path)) return Route.FAVICON;
        if ("GET".equals(method) && "/status".equals(path)) return Route.STATUS;
        if ("GET".equals(method) && "/api/books".equals(path)) return Route.BOOKS;
        if (("POST".equals(method) || "DELETE".equals(method)) && "/api/books/delete".equals(path)) {
            return Route.DELETE;
        }
        if ("GET".equals(method) && ("/api/download".equals(path) || "/download".equals(path))) {
            return Route.DOWNLOAD;
        }
        if ("GET".equals(method) && "/api/stats/export".equals(path)) return Route.STATS_EXPORT;
        if ("POST".equals(method) && "/api/stats/import".equals(path)) return Route.STATS_IMPORT;
        if ("GET".equals(method) && "/api/upload-check".equals(path)) return Route.UPLOAD_CHECK;
        if ("POST".equals(method) && "/upload".equals(path)) return Route.UPLOAD;
        return Route.NOT_FOUND;
    }

    void route(TransferSession own, Request req, InputStream in, OutputStream out, long deadline) throws IOException {
        switch (resolve(req.method, req.path)) {
            case PAGE: {
                byte[] body = pageHtml.getBytes(StandardCharsets.UTF_8);
                writeHead(out, 200, "text/html; charset=utf-8", body.length);
                out.write(body);
                out.flush();
                return;
            }
            case FAVICON:
                writeHead(out, 204, null, 0);
                out.flush();
                return;
            case STATUS:
                writeBody(out, 200, "application/json; charset=utf-8",
                        ("{\"status\":\"ok\",\"uploaded\":" + events.uploadedCount() + "}")
                                .getBytes(StandardCharsets.UTF_8));
                return;
            case BOOKS:
                files.list(out);
                return;
            case DELETE:
                files.delete(own, req, out);
                return;
            case DOWNLOAD:
                files.download(own, req, out, deadline);
                return;
            case STATS_EXPORT:
                stats.export(own, req, out);
                return;
            case STATS_IMPORT:
                stats.importJson(own, req, in, out, deadline);
                return;
            case UPLOAD_CHECK:
                files.uploadCheck(req, out);
                return;
            case UPLOAD:
                uploads.upload(own, req, in, out, deadline);
                return;
            case NOT_FOUND:
            default:
                writeJson(out, 404, "error", "Not Found");
        }
    }
}

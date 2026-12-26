package com.dsh.watchreader.imports;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import com.dsh.watchreader.imports.TransferHttpCodec.Request;
import com.dsh.watchreader.files.BookFileCoordinator;

import static com.dsh.watchreader.imports.TransferHttpCodec.writeBody;
import static com.dsh.watchreader.imports.TransferHttpCodec.writeHead;
import static com.dsh.watchreader.imports.TransferHttpCodec.writeJson;

/** 书架文件操作：列表、删除、下载、上传前检查。 */
final class TransferFileHandler {
    private final File dir;
    private final TransferSessionManager sessions;
    private final TransferEvents events;

    TransferFileHandler(File dir, TransferSessionManager sessions, TransferEvents events) {
        this.dir = dir;
        this.sessions = sessions;
        this.events = events;
    }

    void list(OutputStream out) throws IOException {
        writeBody(out, 200, "application/json; charset=utf-8",
                bookListJson().getBytes(StandardCharsets.UTF_8));
    }

    void delete(TransferSession own, Request req, OutputStream out) throws IOException {
        if (!sessions.isCurrent(own)) return;
        String raw = TransferNames.first(req.query.get("name"), req.query.get("filename"));
        if (raw == null || raw.trim().isEmpty()) {
            writeJson(out, 400, "error", "缺少书籍名称");
            return;
        }
        String name = TransferNames.clean(raw);
        File file = name == null ? null : new File(dir, name);
        boolean deleted;
        if (events.hasBookDeletionHandler()) {
            // 统一删除入口仍按“文件存在”返回 404，避免把从未存在的书报成成功。
            deleted = file != null && file.isFile() && events.deleteBook(name);
        } else {
            deleted = file != null && BookFileCoordinator.delete(file);
            if (deleted) events.deleted(name);
        }
        if (!deleted) {
            writeJson(out, 404, "error", "书籍不存在或删除失败");
            return;
        }
        writeJson(out, 200, "ok", "已删除");
    }

    void download(TransferSession own, Request req, OutputStream out, long deadline) throws IOException {
        String raw = TransferNames.first(req.query.get("name"), req.query.get("filename"));
        String name = TransferNames.clean(raw);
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
            byte[] buffer = new byte[32768];
            int count;
            while ((count = fis.read(buffer)) > 0) {
                checkDeadline(deadline);
                if (!own.running) return;
                out.write(buffer, 0, count);
            }
            out.flush();
        }
    }

    void uploadCheck(Request req, OutputStream out) throws IOException {
        String name = TransferNames.clean(req.query.get("filename"));
        if (name == null || !TransferNames.isSupported(name)) {
            writeJson(out, 400, "error", "请选择 TXT 或 EPUB 文件");
        } else if (BookFileCoordinator.exists(new File(dir, name))) {
            writeJson(out, 409, "conflict", "书架已有同名书籍：" + name);
        } else {
            writeJson(out, 200, "ok", "可以上传");
        }
    }

    void cleanTempFiles() {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            String name = file.getName();
            if (file.isFile() && name.startsWith(".upload-") && name.endsWith(".tmp")) {
                file.delete();
            }
        }
    }

    private String bookListJson() {
        List<File> books = new ArrayList<File>();
        for (File file : BookFileCoordinator.list(dir)) {
            if (file.isFile() && TransferNames.isSupported(file.getName())) books.add(file);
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
        StringBuilder builder = new StringBuilder("[");
        for (int i = 0; i < books.size(); i++) {
            File file = books.get(i);
            if (i > 0) builder.append(',');
            builder.append("{\"name\":").append(TransferHttpCodec.jsonString(file.getName()))
                    .append(",\"size\":").append(file.length())
                    .append(",\"modified\":").append(file.lastModified()).append('}');
        }
        return builder.append(']').toString();
    }

    private static void checkDeadline(long deadline) throws SocketTimeoutException {
        if (System.nanoTime() > deadline) throw new SocketTimeoutException("request deadline exceeded");
    }
}

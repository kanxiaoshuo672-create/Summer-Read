package com.dsh.watchreader.imports;

import com.dsh.watchreader.data.Limits;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;

import com.dsh.watchreader.imports.TransferHttpCodec.Request;
import com.dsh.watchreader.files.BookFileCoordinator;
import com.dsh.watchreader.diagnostics.AppLog;

import static com.dsh.watchreader.imports.TransferHttpCodec.urlDecode;
import static com.dsh.watchreader.imports.TransferHttpCodec.writeJson;

/**
 * 上传请求：上传锁、临时文件、体积上限、发布与进度回调。
 *
 * “停止后发布”由 [TransferSessionManager.isCurrent] 在写盘完成后再次拦截；
 * 临时文件在所有失败路径删除。
 */
final class TransferUploadHandler {
    private static final String TAG = "Transfer";

    private final File dir;
    private final TransferSessionManager sessions;
    private final TransferEvents events;

    TransferUploadHandler(File dir, TransferSessionManager sessions, TransferEvents events) {
        this.dir = dir;
        this.sessions = sessions;
        this.events = events;
    }

    void upload(TransferSession own, Request req, InputStream in, OutputStream out, long deadline) throws IOException {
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

    private void uploadLocked(TransferSession own, Request req, InputStream in, OutputStream out, long deadline)
            throws IOException {
        if (!sessions.isCurrent(own)) return;
        String raw = TransferNames.first(req.query.get("filename"), req.query.get("name"));
        String header = req.headers.get("x-filename");
        if (header != null && !header.isEmpty()) {
            String decoded = urlDecode(header);
            if (decoded != null && !decoded.isEmpty()) raw = decoded;
        }
        String name = TransferNames.clean(raw);
        if (name == null) {
            writeJson(out, 400, "error", "缺少文件名");
            return;
        }
        if (!TransferNames.isSupported(name)) {
            writeJson(out, 400, "error", "仅支持 .txt / .epub 格式");
            return;
        }

        long declared = -1;
        String lengthHeader = req.headers.get("content-length");
        if (lengthHeader != null) {
            try {
                declared = Long.parseLong(lengthHeader.trim());
            } catch (NumberFormatException error) {
                writeJson(out, 400, "error", "文件长度无效");
                return;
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
        boolean overflow;
        long total;
        events.started(own, name, declared);
        try {
            final long[] lastNotify = new long[] {0};
            try (FileOutputStream fos = new FileOutputStream(temp)) {
                TransferUploadBody.Result result = TransferUploadBody.copy(
                        req, in, fos, maxBytes, deadline,
                        new TransferUploadBody.Sink() {
                            @Override
                            public void checkAbort() throws IOException {
                                if (!own.running) throw new TransferUploadBody.AbortedException();
                            }

                            @Override
                            public void onProgress(long bytes, long expected, boolean isChunked) {
                                lastNotify[0] = notifyProgress(own, name, bytes, expected, lastNotify[0]);
                            }
                        });
                overflow = result.overflow;
                total = result.total;
            }
        } catch (TransferUploadBody.AbortedException aborted) {
            temp.delete();
            events.aborted(own);
            return;
        } catch (TransferUploadBody.BadChunkException malformed) {
            temp.delete();
            events.aborted(own);
            writeJson(out, 400, "error", "上传格式错误");
            return;
        } catch (TransferUploadBody.IncompleteBodyException incomplete) {
            temp.delete();
            events.aborted(own);
            writeJson(out, 400, "error", "文件传输中断，已取消保存");
            return;
        } catch (SocketTimeoutException timeout) {
            temp.delete();
            events.aborted(own);
            throw timeout;
        } catch (Exception error) {
            temp.delete();
            events.aborted(own);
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
            events.aborted(own);
            writeJson(out, 413, "error", "文件超过 " + Limits.sizeLabel(maxBytes) + " 上传上限");
            return;
        }
        if (total <= 0) {
            temp.delete();
            events.aborted(own);
            writeJson(out, 400, "error", "文件为空");
            return;
        }
        // A stop() can race with the last byte. Never publish a partial upload after
        // this Session has been detached, even if the write loop just finished.
        if (!sessions.isCurrent(own)) {
            temp.delete();
            events.aborted(own);
            return;
        }

        // Both paths share a directory. Android's rename replaces an existing file
        // in one operation; never unlink the previous book to retry a failed rename.
        BookFileCoordinator.Result result = BookFileCoordinator.publish(temp, target, overwrite);
        if (result != BookFileCoordinator.Result.Saved) {
            temp.delete();
            events.aborted(own);
            if (result == BookFileCoordinator.Result.Conflict) {
                writeJson(out, 409, "conflict", "书架已有同名书籍：" + name);
            } else {
                writeJson(out, 500, "error", "保存失败");
            }
            return;
        }
        events.saved(own, name);
        writeJson(out, 200, "ok", "已存入书架");
    }

    private long notifyProgress(TransferSession own, String name, long total, long declared, long lastNotify) {
        // Bound UI callbacks even when a fast transfer crosses many percentages.
        long now = System.nanoTime() / 1000000L;
        if (now - lastNotify >= 200) {
            float progress = declared > 0
                    ? Math.max(0.05f, Math.min(0.98f, total / (float) declared))
                    : 0.5f;
            events.progress(own, name, progress, total, declared);
            return now;
        }
        return lastNotify;
    }
}

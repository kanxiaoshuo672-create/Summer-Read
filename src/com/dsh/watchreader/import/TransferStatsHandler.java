package com.dsh.watchreader.imports;

import com.dsh.watchreader.data.Limits;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.function.Supplier;

import com.dsh.watchreader.imports.TransferHttpCodec.Request;
import com.dsh.watchreader.backup.ReadingRestoreResult;
import com.dsh.watchreader.diagnostics.AppLog;

import static com.dsh.watchreader.imports.TransferHttpCodec.writeHead;
import static com.dsh.watchreader.imports.TransferHttpCodec.writeJson;

/** 阅读数据备份的 HTTP 入口；真正的备份事务仍由 ReadingBackupStore 负责。 */
final class TransferStatsHandler {
    private static final String TAG = "Transfer";

    private final TransferSessionManager sessions;
    private final Supplier<TransferServer.StatsProvider> providerSupplier;

    TransferStatsHandler(TransferSessionManager sessions, Supplier<TransferServer.StatsProvider> providerSupplier) {
        this.sessions = sessions;
        this.providerSupplier = providerSupplier;
    }

    void export(TransferSession own, Request req, OutputStream out) throws IOException {
        TransferServer.StatsProvider provider = providerSupplier.get();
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
        if (!sessions.isCurrent(own)) return;
        String type = csv ? "text/csv; charset=utf-8" : "application/json; charset=utf-8";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String ext = csv ? "csv" : "json";
        String name = "summerread-reading-data-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                .format(new Date()) + "." + ext;
        writeHead(out, 200, type, bytes.length,
                "Content-Disposition: attachment; filename=\"" + name + "\"");
        out.write(bytes);
        out.flush();
    }

    void importJson(TransferSession own, Request req, InputStream in, OutputStream out, long deadline)
            throws IOException {
        TransferServer.StatsProvider provider = providerSupplier.get();
        if (provider == null) {
            writeJson(out, 503, "error", "阅读数据备份暂不可用");
            return;
        }
        long length = -1;
        String contentLength = req.headers.get("content-length");
        if (contentLength != null) {
            try {
                length = Long.parseLong(contentLength.trim());
            } catch (NumberFormatException ignored) {
                // 长度已由 codec 验证为纯数字；这里保持旧行为，交给下面的范围检查。
            }
        }
        if (length <= 0 || length > Limits.MAX_STATS_BACKUP_BYTES) {
            writeJson(out, 413, "error", "备份文件为空或过大");
            return;
        }
        byte[] body = new byte[(int) length];
        int offset = 0;
        while (offset < body.length) {
            checkDeadline(deadline);
            int count = in.read(body, offset, body.length - offset);
            if (count < 0) break;
            offset += count;
        }
        if (offset != body.length) {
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
        if (!sessions.isCurrent(own)) return;
        if (!result.getOk()) {
            writeJson(out, 400, "error", result.getMessage());
            return;
        }
        writeJson(out, 200, "ok", result.getMessage());
    }

    private static void checkDeadline(long deadline) throws SocketTimeoutException {
        if (System.nanoTime() > deadline) throw new SocketTimeoutException("request deadline exceeded");
    }
}

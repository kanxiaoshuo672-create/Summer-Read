package com.dsh.watchreader.imports;

import java.util.concurrent.atomic.AtomicInteger;

import com.dsh.watchreader.diagnostics.AppLog;

/**
 * 传书回调的安全分发。
 *
 * 所有回调都先确认 Session 仍是当前会话；Listener 抛出的异常只记录日志，
 * 不能反过来破坏上传/删除事务。这里同时拥有“成功接收书籍数”计数器。
 */
final class TransferEvents {
    private static final String TAG = "Transfer";

    private final TransferSessionManager sessions;
    private final TransferServer.Listener listener;
    private final AtomicInteger uploaded = new AtomicInteger();
    private volatile TransferServer.BookDeletionHandler bookDeletionHandler;

    TransferEvents(TransferSessionManager sessions, TransferServer.Listener listener) {
        this.sessions = sessions;
        this.listener = listener;
    }

    void started(TransferSession own, String name, long totalBytes) {
        if (!sessions.isCurrent(own) || listener == null) return;
        try {
            listener.onUploadStarted(name, totalBytes);
        } catch (Throwable error) {
            AppLog.w(TAG, "upload start callback failed " + AppLog.errorClass(error));
        }
    }

    void progress(TransferSession own, String name, float progress, long bytesRead, long totalBytes) {
        if (!sessions.isCurrent(own) || listener == null) return;
        try {
            listener.onUploadProgress(name, progress, bytesRead, totalBytes);
        } catch (Throwable error) {
            AppLog.w(TAG, "upload progress callback failed " + AppLog.errorClass(error));
        }
    }

    /** 计数在回调之前递增，保留旧实现“已发布即计数”的语义。 */
    void saved(TransferSession own, String name) {
        uploaded.incrementAndGet();
        if (!sessions.isCurrent(own) || listener == null) return;
        try {
            listener.onUploadSaved(name);
        } catch (Throwable error) {
            AppLog.w(TAG, "upload saved callback failed " + AppLog.errorClass(error));
        }
    }

    void aborted(TransferSession own) {
        if (!sessions.isCurrent(own) || listener == null) return;
        try {
            listener.onUploadAborted();
        } catch (Throwable error) {
            AppLog.w(TAG, "upload aborted callback failed " + AppLog.errorClass(error));
        }
    }

    void setBookDeletionHandler(TransferServer.BookDeletionHandler handler) {
        this.bookDeletionHandler = handler;
    }

    boolean hasBookDeletionHandler() {
        return bookDeletionHandler != null;
    }

    /** 统一删除入口；返回 false 表示删除未被业务层确认。 */
    boolean deleteBook(String name) {
        TransferServer.BookDeletionHandler handler = bookDeletionHandler;
        return handler != null && handler.deleteBook(name);
    }

    void deleted(String name) {
        if (listener == null) return;
        try {
            listener.onBookDeleted(name);
        } catch (Throwable error) {
            AppLog.w(TAG, "book deleted callback failed " + AppLog.errorClass(error));
        }
    }

    int uploadedCount() {
        return uploaded.get();
    }
}

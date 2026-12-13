package com.dsh.watchreader.imports;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import com.dsh.watchreader.imports.TransferHttpCodec.Request;
import com.dsh.watchreader.diagnostics.AppLog;

import static com.dsh.watchreader.imports.TransferHttpCodec.readRequest;
import static com.dsh.watchreader.imports.TransferHttpCodec.writeJson;

/**
 * 连接与请求边界：accept、连接许可、请求总时限、令牌校验、Socket 清理。
 *
 * 路由/文件/上传/统计都在 [TransferRouter] 及其处理器中，本类不解释业务路径。
 */
final class TransferConnectionHandler {
    private static final String TAG = "Transfer";

    private final TransferAccessToken token;
    private final TransferRouter router;

    TransferConnectionHandler(TransferAccessToken token, TransferRouter router) {
        this.token = token;
        this.router = router;
    }

    void acceptLoop(TransferSession own) {
        ServerSocket bound = own.server;
        if (bound == null) return;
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

    private void handle(TransferSession own, Socket socket) {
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

            if (!token.matches(request.query.get("token"))) {
                writeJson(out, 401, "error", "未授权：请通过手表二维码重新进入传书页");
                return;
            }
            router.route(own, request, in, out, deadline);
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

    private static void checkDeadline(long deadline) throws SocketTimeoutException {
        if (System.nanoTime() > deadline) throw new SocketTimeoutException("request deadline exceeded");
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Exception ignored) {
            // 关闭失败时 Socket 已经不可用，请求路径继续按原异常返回。
        }
    }
}

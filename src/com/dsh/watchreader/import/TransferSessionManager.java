package com.dsh.watchreader.imports;

import com.dsh.watchreader.data.Limits;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;

import com.dsh.watchreader.diagnostics.AppLog;

/**
 * 当前传书 Session 的唯一所有者。
 *
 * 负责端口绑定、accept 线程创建、停止回收，以及“旧 Session 不得继续发布文件”
 * 这一安全门禁。HTTP 路由和文件操作不在这里。
 */
final class TransferSessionManager {
    interface AcceptLoop {
        void acceptLoop(TransferSession session);
    }

    private static final String TAG = "Transfer";
    private static final long STOP_WAIT_MS = 2_000L;

    private volatile TransferSession current;

    /** 测试用的明文监听入口；生产流量由 TransferServer 传入 TLSContext。 */
    synchronized boolean start(TransferServer.Config config, int[] candidates, AcceptLoop loop) {
        return start(config, candidates, loop, null);
    }

    synchronized boolean start(
            TransferServer.Config config,
            int[] candidates,
            AcceptLoop loop,
            SSLContext tlsContext) {
        if (isRunning()) return true;
        stopLocked();
        int[] ports = candidates == null || candidates.length == 0 ? Limits.TRANSFER_PORTS : candidates;
        for (int candidate : ports) {
            ServerSocket socket = null;
            try {
                socket = tlsContext == null
                        ? new ServerSocket()
                        : tlsContext.getServerSocketFactory().createServerSocket();
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(candidate));
                TransferSession next = new TransferSession(config, socket);
                current = next;
                Thread accept = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        loop.acceptLoop(next);
                    }
                }, "transfer-server");
                accept.setDaemon(true);
                next.acceptThread = accept;
                accept.start();
                return true;
            } catch (Exception error) {
                closeQuietly(socket);
                AppLog.w(TAG, "bind failed port=" + candidate + " " + AppLog.errorClass(error));
            }
        }
        return false;
    }

    synchronized void stop() {
        stopLocked();
    }

    boolean isRunning() {
        TransferSession session = current;
        return session != null && session.isRunning();
    }

    /** 旧 Session 在 stop 后立即失效；上传最后一段必须再次通过此检查。 */
    boolean isCurrent(TransferSession session) {
        return session != null && current == session && session.running;
    }

    int port() {
        TransferSession session = current;
        return session == null ? 0 : session.port;
    }

    int activeClientCount() {
        TransferSession session = current;
        return session == null ? 0 : session.activeClients();
    }

    int peakClientCount() {
        TransferSession session = current;
        return session == null ? 0 : session.peakClients.get();
    }

    int workerPoolSize() {
        TransferSession session = current;
        return session == null ? 0 : session.workers.getPoolSize();
    }

    int queuedClientCount() {
        TransferSession session = current;
        return session == null ? 0 : session.workers.getQueue().size();
    }

    private void stopLocked() {
        TransferSession stopping = current;
        current = null;
        if (stopping == null) return;
        stopSession(stopping);
    }

    private void stopSession(TransferSession stopping) {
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
        } catch (IOException ignored) {
            // 关闭失败时资源已经不可用；stop 后续仍会清空 Session。
        } catch (Exception ignored) {
            // 关闭路径尽力而为，不能掩盖真正的请求结果。
        }
    }
}

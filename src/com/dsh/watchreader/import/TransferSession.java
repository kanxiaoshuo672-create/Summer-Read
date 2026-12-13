package com.dsh.watchreader.imports;

import java.net.ServerSocket;
import java.net.Socket;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 一次 start() 的完整资源集合：监听 Socket、工作线程、看门狗、连接许可、上传锁。
 *
 * Session 只拥有资源，不理解 HTTP，也不负责启动/停止；[TransferSessionManager]
 * 保证旧 Session 在 stop 后不会再被当成当前会话。
 */
final class TransferSession {
    final TransferServer.Config config;
    final ThreadPoolExecutor workers;
    final ScheduledExecutorService watchdog;
    final Semaphore permits;
    final Set<Socket> sockets = Collections.synchronizedSet(new HashSet<Socket>());
    final ReentrantLock uploadLock = new ReentrantLock();
    final AtomicInteger peakClients = new AtomicInteger();
    volatile ServerSocket server;
    final int port;
    volatile boolean running = true;
    Thread acceptThread;

    TransferSession(TransferServer.Config config, ServerSocket server) {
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

    boolean isRunning() {
        return running && server != null && !server.isClosed();
    }

    int activeClients() {
        synchronized (sockets) {
            return sockets.size();
        }
    }

    static ThreadFactory threadFactory(String prefix) {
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
}

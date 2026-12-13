package com.dsh.watchreader.reading

import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import com.dsh.watchreader.Book
import com.dsh.watchreader.diagnostics.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 书籍关闭任务的调度器。
 *
 * 关闭任务必须比 ViewModel/viewModelScope 活得更久：ViewModel 清理时正在进行的
 * ZIP 读取可能还没退出锁，不能因为作用域取消就丢掉 close。默认实现是进程级、
 * 有明确所有者、可跟踪的清理作用域；测试可以注入自己的调度器。
 */
internal interface BookCloseScheduler {
    fun schedule(block: suspend () -> Unit): Job
}

internal object ProcessBookCloseScheduler : BookCloseScheduler {
    private const val TAG = "BookClose"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = ConcurrentHashMap.newKeySet<Job>()

    override fun schedule(block: suspend () -> Unit): Job {
        val job = scope.launch {
            try {
                block()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                AppLog.e(TAG, "cleanup job leaked ${AppLog.errorClass(error)}", error)
            }
        }
        active.add(job)
        job.invokeOnCompletion { active.remove(job) }
        return job
    }

    internal fun activeCount(): Int = active.size
}

/**
 * 一本书及其底层文件资源的所有权。
 *
 * 所有权约定：
 * - 创建书籍的 ReaderHostViewModel 在交给 ReadingViewModel 后不再负责关闭；
 * - ReadingViewModel 持有唯一 [BookLease]，销毁时调用 [release]；
 * - 所有 Block/EPUB/XHTML 读取都必须经过 [withBook]，与关闭共用同一把 [Mutex]；
 * - [release] 先标记已释放（新读取立即失败），再把 close 投递到进程级清理调度器，
 *   由 close 等待正在执行的读取退出锁，因此不会出现“边读边关”；
 * - [release] 幂等，重复调用返回同一个 Job，底层 close 最多执行一次。
 */
internal class BookLease(
    private val book: Book,
    private val scheduler: BookCloseScheduler = ProcessBookCloseScheduler,
    private val label: String = book.format(),
) {
    private companion object {
        const val TAG = "BookLease"
        const val MAX_CLOSE_ATTEMPTS = 2
    }

    private val lock = Mutex()
    private val released = AtomicBoolean(false)
    private val closeJob = AtomicReference<Job?>(null)
    private val closed = CompletableDeferred<Unit>()

    /** 读取期间持有书籍锁；释放开始后不会再启动新的读取。 */
    suspend fun <T> withBook(block: suspend (Book) -> T): T = lock.withLock {
        check(!released.get()) { "book lease already released" }
        block(book)
    }

    /**
     * 请求关闭。可以在主线程调用，真正的 close 在 IO 清理作用域执行。
     *
     * @return 同一个关闭 Job；重复调用不会重复关闭。
     */
    fun release(): Job {
        closeJob.get()?.let { return it }
        synchronized(this) {
            closeJob.get()?.let { return it }
            released.set(true)
            val job = try {
                scheduler.schedule {
                    closeOnce()
                }
            } catch (error: Throwable) {
                // 清理调度器本身失败时不能把书籍资源留到进程结束：退回到一个
                // 独立的守护线程完成同一套加锁关闭，并保留可等待的 Job 语义。
                AppLog.e(TAG, "cannot schedule close label=$label ${AppLog.errorClass(error)}")
                emergencyClose()
            }
            closeJob.set(job)
            return job
        }
    }

    private suspend fun closeOnce() {
        var attempt = 0
        try {
            while (true) {
                attempt++
                try {
                    // 关锁之前不取消、不超时：让已经在读的 ZIP/XHTML 操作自然退出。
                    lock.withLock { book.close() }
                    return
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    // 清理作用域是进程级的，正常不会被取消；若测试主动取消，也要完成信号。
                    AppLog.w(TAG, "close cancelled label=$label")
                    throw cancelled
                } catch (error: Throwable) {
                    AppLog.w(TAG, "close failed attempt=$attempt label=$label ${AppLog.errorClass(error)}")
                    if (attempt >= MAX_CLOSE_ATTEMPTS) return
                    // 给底层实现一次机会完成延迟释放；仍失败则记录并结束，避免无限重试。
                    yield()
                }
            }
        } finally {
            closed.complete(Unit)
        }
    }

    /**
     * 调度器不可用时的兜底：守护线程执行同一把锁保护的 close。
     * 不在调用线程（可能是主线程）阻塞等待正在进行的 ZIP 读取。
     */
    private fun emergencyClose(): Job {
        val job = Job()
        val thread = Thread({
            try {
                runBlocking { closeOnce() }
            } finally {
                job.complete()
            }
        }, "book-close-fallback")
        thread.isDaemon = true
        thread.start()
        return job
    }

    /**
     * 一次性使用：读取完成后立即请求关闭，并等待 close 真正完成。
     *
     * 搜索、字数统计、标题读取等“打开‑读完‑关闭”路径必须走这里，不能直接
     * `Book.close()`：读取与关闭共享同一把锁，close 会等读取退出，避免句柄被
     * 提前释放。取消/异常仍会先关书再向外传播。
     */
    suspend fun <T> use(block: suspend (Book) -> T): T {
        try {
            return withBook(block)
        } finally {
            // 调用方可能是被取消的阅读/搜索协程。普通 finally 里的 awaitClosed()
            // 会立刻抛 CancellationException，导致 close 还没完成就返回；这里用
            // NonCancellable 把释放和等待坚持做完，再让原始异常/取消继续传播。
            withContext(NonCancellable) {
                try {
                    release()
                    awaitClosed()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    // NonCancellable 下不应出现；若底层调度器仍取消，保留取消信号。
                    throw cancelled
                } catch (error: Throwable) {
                    // 清理异常不能覆盖 block 的原始异常，只能记录。
                    AppLog.e(TAG, "cleanup after use failed label=$label ${AppLog.errorClass(error)}", error)
                }
            }
        }
    }

    /** 测试和调试用：等待 close 真正执行完毕。 */
    suspend fun awaitClosed() {
        closed.await()
    }

    internal fun isReleased(): Boolean = released.get()
}

package com.dsh.watchreader.reading

import com.dsh.watchreader.Book
import com.dsh.watchreader.diagnostics.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
                AppLog.e(TAG, "cannot schedule close label=$label ${AppLog.errorClass(error)}")
                closed.complete(Unit)
                Job().apply { complete() }
            }
            closeJob.set(job)
            return job
        }
    }

    private suspend fun closeOnce() {
        try {
            // 关锁之前不取消、不超时：让已经在读的 ZIP/XHTML 操作自然退出。
            lock.withLock { book.close() }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // 清理作用域是进程级的，正常不会被取消；若测试主动取消，也要完成信号。
            AppLog.w(TAG, "close cancelled label=$label")
            throw cancelled
        } catch (error: Throwable) {
            AppLog.w(TAG, "close failed label=$label ${AppLog.errorClass(error)}")
        } finally {
            closed.complete(Unit)
        }
    }

    /** 测试和调试用：等待 close 真正执行完毕。 */
    suspend fun awaitClosed() {
        closed.await()
    }

    internal fun isReleased(): Boolean = released.get()
}

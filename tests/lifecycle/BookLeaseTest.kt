package com.dsh.watchreader.reading

import android.graphics.Bitmap
import com.dsh.watchreader.Block
import com.dsh.watchreader.Book
import com.dsh.watchreader.Chapter
import com.dsh.watchreader.diagnostics.AppLog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class BookLeaseTest {
    private class FakeBook(
        private val failClose: Boolean = false,
        private var transientFailures: Int = 0,
        private val chapterGate: CountDownLatch? = null,
        private val chapterRelease: CountDownLatch? = null,
    ) : Book {
        val closeCount = AtomicInteger()
        val closed = AtomicBoolean()
        override fun title() = "测试"
        override fun author() = ""
        override fun format() = "TXT"
        override fun file() = File("a.txt")
        override fun chapterCount() = 1
        override fun chapterTitle(index: Int) = "第一章"
        override fun chapter(index: Int): Chapter {
            chapterGate?.countDown()
            chapterRelease?.await(5, TimeUnit.SECONDS)
            return Chapter().apply {
                blocks.add(Block.text("夏天到了"))
                chars = 4
            }
        }
        override fun image(path: String?, targetWidth: Int): Bitmap? = null
        override fun percent(chapterIndex: Int, charOffset: Int, chapterChars: Int) = 0
        override fun charCount() = 0L
        override fun close() {
            closeCount.incrementAndGet()
            if (transientFailures > 0) {
                transientFailures--
                throw IOException("simulated transient close failure")
            }
            closed.set(true)
            if (failClose) throw IOException("simulated close failure")
        }
    }

    @Test
    fun releaseIsIdempotentAndClosesOnce() = runBlocking {
        val book = FakeBook()
        val lease = BookLease(book)

        val first = lease.release()
        val second = lease.release()
        assertSame("duplicate release must return the same cleanup job", first, second)
        withTimeout(5_000) { lease.awaitClosed() }

        assertEquals(1, book.closeCount.get())
        assertTrue(book.closed.get())
        assertTrue(lease.isReleased())
    }

    @Test
    fun closeWaitsForInFlightReadToLeaveTheLock() = runBlocking {
        val book = FakeBook()
        val lease = BookLease(book)
        val entered = CompletableDeferred<Unit>()
        val allow = CompletableDeferred<Unit>()

        val read = launch(Dispatchers.Default) {
            lease.withBook {
                entered.complete(Unit)
                allow.await()
            }
        }
        withTimeout(5_000) { entered.await() }

        lease.release()
        delay(150)
        assertFalse("close must not run while a chapter/ZIP read is active", book.closed.get())

        allow.complete(Unit)
        read.join()
        withTimeout(5_000) { lease.awaitClosed() }
        assertTrue(book.closed.get())
        assertEquals(1, book.closeCount.get())
    }

    @Test
    fun readsStartedAfterReleaseFailFast() = runBlocking {
        val book = FakeBook()
        val lease = BookLease(book)
        lease.release()
        withTimeout(5_000) { lease.awaitClosed() }

        try {
            lease.withBook { }
            fail("released lease must reject new reads")
        } catch (_: IllegalStateException) {
            // expected
        }
        assertEquals(1, book.closeCount.get())
    }

    @Test
    fun closeRetriesTransientFailureAndStillCloses() = runBlocking {
        val book = FakeBook(transientFailures = 1)
        val lease = BookLease(book)
        lease.release()
        withTimeout(5_000) { lease.awaitClosed() }

        assertEquals("close must be retried once", 2, book.closeCount.get())
        assertTrue(book.closed.get())
    }

    @Test
    fun schedulerFailureFallsBackToEmergencyClose() = runBlocking {
        val book = FakeBook()
        val scheduler = object : BookCloseScheduler {
            override fun schedule(block: suspend () -> Unit) = throw IllegalStateException("scheduler down")
        }
        val lease = BookLease(book, scheduler)
        lease.release()
        withTimeout(5_000) { lease.awaitClosed() }

        assertEquals(1, book.closeCount.get())
        assertTrue(book.closed.get())
    }

    @Test
    fun searchHoldsTheLeaseUntilAllChaptersAreRead() = runBlocking {
        val entered = CountDownLatch(1)
        val allow = CountDownLatch(1)
        val book = FakeBook(chapterGate = entered, chapterRelease = allow)
        val lease = BookLease(book)
        val search = launch(Dispatchers.Default) {
            lease.withBook { BookSearch.search(it, "夏天", null) }
        }
        assertTrue("search must enter chapter read", entered.await(5, TimeUnit.SECONDS))

        lease.release()
        delay(150)
        assertFalse("close must wait for the in-flight search", book.closed.get())

        allow.countDown()
        search.join()
        withTimeout(5_000) { lease.awaitClosed() }
        assertTrue(book.closed.get())
        assertEquals(1, book.closeCount.get())
    }

    @Test
    fun oneShotUseClosesTheBookBeforeReturning() = runBlocking {
        val book = FakeBook()
        val lease = BookLease(book)
        val count = lease.use { it.charCount() }
        assertEquals(0L, count)
        assertTrue("use must await close", book.closed.get())
        assertEquals(1, book.closeCount.get())
    }

    @Test
    fun useClosesTheBookWhenTheCallerIsCancelled() = runBlocking {
        val book = FakeBook()
        val lease = BookLease(book)
        val entered = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            lease.use {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        withTimeout(5_000) { entered.await() }

        job.cancelAndJoin()

        withTimeout(5_000) { lease.awaitClosed() }
        assertTrue("cancelled use must still close the book", book.closed.get())
        assertEquals(1, book.closeCount.get())
        assertTrue(lease.isReleased())
    }

    @Test
    fun useWaitsForDelayedCloseEvenAfterCancellation() = runBlocking {
        val book = FakeBook()
        val closeStarted = CompletableDeferred<Unit>()
        val allowClose = CompletableDeferred<Unit>()
        val schedulerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val scheduler = object : BookCloseScheduler {
            override fun schedule(block: suspend () -> Unit) = schedulerScope.launch {
                closeStarted.complete(Unit)
                allowClose.await()
                block()
            }
        }
        val lease = BookLease(book, scheduler)
        val entered = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            lease.use {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        withTimeout(5_000) { entered.await() }

        job.cancel()
        withTimeout(5_000) { closeStarted.await() }
        delay(150)
        assertFalse("cancellation must not skip the close wait", job.isCompleted)
        assertFalse(book.closed.get())

        allowClose.complete(Unit)
        withTimeout(5_000) { job.join() }
        withTimeout(5_000) { lease.awaitClosed() }
        assertTrue(book.closed.get())
        assertEquals(1, book.closeCount.get())
    }

    @Test
    fun usePreservesOriginalExceptionAndStillCloses() = runBlocking {
        val book = FakeBook()
        val lease = BookLease(book)
        val boom = IOException("block failed")

        val thrown = try {
            lease.use<Unit> { throw boom }
            null
        } catch (error: IOException) {
            error
        }

        assertSame(boom, thrown)
        withTimeout(5_000) { lease.awaitClosed() }
        assertTrue(book.closed.get())
        assertEquals(1, book.closeCount.get())
    }

    @Test
    fun concurrentReadersCannotOutliveCloseRequest() = runBlocking {
        val book = FakeBook()
        val lease = BookLease(book)
        val entered = CountDownLatch(1)
        val active = AtomicInteger()
        val reads = List(4) {
            launch(Dispatchers.Default) {
                try {
                    lease.withBook {
                        active.incrementAndGet()
                        entered.countDown()
                        delay(80)
                        active.decrementAndGet()
                    }
                } catch (_: IllegalStateException) {
                    // release() 之后才拿到锁的读取会快速失败，属于预期。
                }
            }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        lease.release()
        delay(20)
        assertFalse("close must wait for the active reader", book.closed.get())

        reads.joinAll()
        withTimeout(5_000) { lease.awaitClosed() }
        assertEquals(0, active.get())
        assertTrue(book.closed.get())
        assertEquals(1, book.closeCount.get())
    }

    @Test
    fun closeFailureIsLoggedAndStillCompletes() = runBlocking {
        val messages = mutableListOf<String>()
        AppLog.sink = { level, tag, message, _ ->
            messages.add("${level.name}:$tag:$message")
        }
        try {
            val lease = BookLease(FakeBook(failClose = true))
            lease.release()
            withTimeout(5_000) { lease.awaitClosed() }
            assertTrue(messages.any { it.contains("close failed") })
        } finally {
            AppLog.sink = null
        }
    }
}

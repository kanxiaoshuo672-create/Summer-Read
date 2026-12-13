package com.dsh.watchreader.reading

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 同 key 并发只执行一次；完成后新请求重新执行。 */
class SingleFlightTest {
    @Test
    fun overlappingRequestsForTheSameKeyRunBlockOnce() {
        val flight = SingleFlight<String, String>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val runs = AtomicInteger()
        val pool = Executors.newFixedThreadPool(6)
        val start = CountDownLatch(1)
        val done = CountDownLatch(6)
        val values = arrayOfNulls<String>(6)
        try {
            repeat(6) { index ->
                pool.execute {
                    start.await(5, TimeUnit.SECONDS)
                    values[index] = flight.run("chapter-1") {
                        runs.incrementAndGet()
                        entered.countDown()
                        release.await(5, TimeUnit.SECONDS)
                        "parsed"
                    }
                    done.countDown()
                }
            }
            start.countDown()
            assertTrue("owner must enter block", entered.await(5, TimeUnit.SECONDS))
            // 让其余线程全部进入等待，再放行 owner。
            Thread.sleep(150)
            release.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))

            assertEquals("only one parse may run", 1, runs.get())
            values.forEach { assertEquals("parsed", it) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun afterCompletionTheNextRequestRecomputes() {
        val flight = SingleFlight<Int, Any>()
        val first = Any()
        val second = Any()
        assertSame(first, flight.run(1) { first })
        assertSame(second, flight.run(1) { second })
    }

    @Test
    fun failureIsSharedAndTheKeyCanBeRetried() {
        val flight = SingleFlight<Int, String>()
        val runs = AtomicInteger()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val futures = (0 until 2).map {
                pool.submit<String> {
                    flight.run(1) {
                        runs.incrementAndGet()
                        Thread.sleep(100)
                        throw IllegalStateException("parse failed")
                    }
                }
            }
            futures.forEach {
                try {
                    it.get(5, TimeUnit.SECONDS)
                } catch (expected: java.util.concurrent.ExecutionException) {
                    assertTrue(expected.cause is IllegalStateException)
                }
            }
            assertEquals(1, runs.get())
            assertEquals("retry runs the block again", "ok", flight.run(1) { "ok" })
        } finally {
            pool.shutdownNow()
        }
    }
}

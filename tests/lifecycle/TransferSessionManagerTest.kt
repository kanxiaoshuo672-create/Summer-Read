package com.dsh.watchreader.imports

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferSessionManagerTest {
    private val config = TransferServer.Config(2, 2, 2, 2_000, 2_000, 5_000, 100)

    private fun captureLoop(seen: AtomicReference<TransferSession>, latch: CountDownLatch) =
        TransferSessionManager.AcceptLoop { session ->
            seen.set(session)
            latch.countDown()
        }

    @Test
    fun startBindsEphemeralPortAndInvalidatesOldSessionOnStop() {
        val manager = TransferSessionManager()
        val seen = AtomicReference<TransferSession>()
        val latch = CountDownLatch(1)
        try {
            assertTrue(manager.start(config, intArrayOf(0), captureLoop(seen, latch)))
            assertTrue(latch.await(3, TimeUnit.SECONDS))
            val first = checkNotNull(seen.get())
            assertTrue(manager.isRunning())
            assertTrue(manager.isCurrent(first))
            assertTrue(manager.port() > 0)
            assertEquals(0, manager.activeClientCount())

            assertTrue("start while running is a no-op", manager.start(config, intArrayOf(0), captureLoop(AtomicReference(), CountDownLatch(1))))
            assertEquals(first.port, manager.port())

            manager.stop()
            assertFalse(manager.isRunning())
            assertFalse(manager.isCurrent(first))
            assertEquals(0, manager.port())
            manager.stop()
            assertFalse(manager.isRunning())
        } finally {
            manager.stop()
        }
    }

    @Test
    fun restartCreatesANewSessionAndDoesNotReuseThePreviousGate() {
        val manager = TransferSessionManager()
        val firstSeen = AtomicReference<TransferSession>()
        val secondSeen = AtomicReference<TransferSession>()
        val firstLatch = CountDownLatch(1)
        val secondLatch = CountDownLatch(1)
        try {
            assertTrue(manager.start(config, intArrayOf(0), captureLoop(firstSeen, firstLatch)))
            assertTrue(firstLatch.await(3, TimeUnit.SECONDS))
            val first = checkNotNull(firstSeen.get())
            manager.stop()
            assertTrue(manager.start(config, intArrayOf(0), captureLoop(secondSeen, secondLatch)))
            assertTrue(secondLatch.await(3, TimeUnit.SECONDS))
            val second = checkNotNull(secondSeen.get())
            assertNotSame(first, second)
            assertTrue(manager.isCurrent(second))
            assertFalse(manager.isCurrent(first))
        } finally {
            manager.stop()
        }
    }
}

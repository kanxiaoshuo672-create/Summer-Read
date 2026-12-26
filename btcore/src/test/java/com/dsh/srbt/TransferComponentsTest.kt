package com.dsh.srbt

import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TransferTask
import com.dsh.srbt.transfer.FileTransferManager
import com.dsh.srbt.transfer.ReceiveSession
import com.dsh.srbt.transfer.SendSession
import com.dsh.srbt.transfer.TransferFilePublisher
import com.dsh.srbt.transfer.TransferSessionRegistry
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test

class TransferSessionRegistryTest {
    @Test
    fun sendAndReceiveSessionsAreIndependentAndRemovable() {
        val registry = TransferSessionRegistry()
        val send = SendSession("same", 100, 10)
        val temp = File.createTempFile("srbt-session-", ".part")
        val receive = ReceiveSession("same", temp, temp.outputStream().channel, 0, 0)
        registry.putSend(send)
        registry.putReceive(receive)
        assertTrue(registry.hasActiveSessions())
        assertEquals(send, registry.send("same"))
        assertEquals(receive, registry.receive("same"))
        registry.removeSend("same")
        assertTrue(registry.hasActiveSessions())
        assertEquals(receive, registry.receive("same"))
        registry.clearReceives()
        assertFalse(registry.hasActiveSessions())
        runCatching { receive.channel.close() }
        temp.delete()
    }
}

class TransferFilePublisherTest {
    private val dir = Files.createTempDirectory("srbt-publish").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun prepareResumesFromDurableOffsetAndTruncatesTail() {
        val temp = File(dir, "book.part").apply { writeBytes(ByteArray(40) { it.toByte() }) }
        val task = task(confirmedOffset = 30)
        val publisher = TransferFilePublisher { _, _ -> FileTransferManager.PublishResult(true) }

        val prepared = publisher.prepare(task, temp)
        try {
            assertEquals(30L, prepared.offset)
            assertEquals(30L, temp.length())
            assertTrue(prepared.channel.isOpen)
        } finally {
            prepared.channel.close()
        }
    }

    @Test
    fun verifyAndPublishOnlyAfterExactDigest() {
        val temp = File(dir, "book.part").apply { writeText("summer") }
        val sha = BtUtil.sha256(temp)
        var published = 0
        val publisher = TransferFilePublisher { _, file ->
            published++
            FileTransferManager.PublishResult(true, file.name)
        }
        assertTrue(publisher.matches(temp, sha))
        assertFalse(publisher.matches(temp, "0".repeat(64)))
        val result = publisher.publish(task(sha256 = sha), temp)
        assertTrue(result.ok)
        assertEquals(1, published)
        publisher.discard(temp)
        assertFalse(temp.exists())
    }

    private fun task(confirmedOffset: Long = 0, sha256: String = "0".repeat(64)) = TransferTask(
        id = "t",
        direction = TaskDirection.RECEIVE,
        peerId = "p",
        peerName = "peer",
        fileName = "book.txt",
        size = 100,
        sha256 = sha256,
        chunkSize = 10,
        confirmedOffset = confirmedOffset,
        localPath = File(dir, "book.part").absolutePath,
    )
}

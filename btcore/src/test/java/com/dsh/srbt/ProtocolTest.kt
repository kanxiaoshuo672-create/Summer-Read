package com.dsh.srbt

import com.dsh.srbt.link.BtProtocolException
import com.dsh.srbt.link.FrameCodec
import com.dsh.srbt.model.AckMessage
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.model.ConnectionKey
import com.dsh.srbt.model.DuplicateResolver
import com.dsh.srbt.model.MessageType
import com.dsh.srbt.model.Messages
import com.dsh.srbt.model.ResumePolicy
import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TextMessage
import com.dsh.srbt.model.TransferAcceptPolicy
import com.dsh.srbt.model.TransferTask
import com.dsh.srbt.model.VerifiedMessage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.util.UUID
import java.util.zip.CRC32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameCodecTest {
    @Test
    fun roundTripPreservesTypeAndPayload() {
        val output = ByteArrayOutputStream()
        val payload = "summer".toByteArray()
        FrameCodec.write(output, MessageType.TEXT, payload)
        val frame = FrameCodec.read(ByteArrayInputStream(output.toByteArray()))
        assertEquals(MessageType.TEXT, frame.type)
        assertEquals("summer", String(frame.payload))
    }

    @Test
    fun corruptedPayloadIsRejected() {
        val output = ByteArrayOutputStream()
        FrameCodec.write(output, MessageType.TEXT, "hello".toByteArray())
        val bytes = output.toByteArray()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x01).toByte()
        assertThrows(BtProtocolException::class.java) {
            FrameCodec.read(ByteArrayInputStream(bytes))
        }
    }

    @Test
    fun wrongVersionIsRejected() {
        val output = ByteArrayOutputStream()
        FrameCodec.write(output, MessageType.PING, ByteArray(0))
        val bytes = output.toByteArray()
        bytes[4] = 9
        assertThrows(BtProtocolException::class.java) {
            FrameCodec.read(ByteArrayInputStream(bytes))
        }
    }

    @Test
    fun oversizedDeclaredLengthIsRejectedBeforeAllocation() {
        val header = ByteArray(FrameCodec.HEADER_BYTES)
        FrameCodec.putInt(header, 0, 0x53524254)
        header[4] = BtConstants.PROTOCOL_VERSION.toByte()
        header[5] = MessageType.TEXT.toByte()
        FrameCodec.putInt(header, 8, BtConstants.MAX_FRAME_BYTES + 1)
        FrameCodec.putInt(header, 12, 0)
        assertThrows(BtProtocolException::class.java) {
            FrameCodec.read(ByteArrayInputStream(header))
        }
    }

    @Test
    fun truncatedFrameThrowsEof() {
        val output = ByteArrayOutputStream()
        FrameCodec.write(output, MessageType.TEXT, "hello".toByteArray())
        val bytes = output.toByteArray()
        assertThrows(EOFException::class.java) {
            FrameCodec.read(ByteArrayInputStream(bytes.copyOf(bytes.size - 2)))
        }
    }

    @Test
    fun chunkRoundTripUsesBinaryLayout() {
        val id = UUID.randomUUID().toString()
        val data = ByteArray(1024) { (it % 251).toByte() }
        val encoded = Messages.encodeChunk(id, 7, 7L * 1024, data)
        assertEquals(32 + data.size, encoded.size)
        val parsed = Messages.parseChunk(encoded)
        assertEquals(id, parsed.taskId)
        assertEquals(7, parsed.seq)
        assertEquals(7L * 1024, parsed.offset)
        assertTrue(data.contentEquals(parsed.data))
    }

    @Test
    fun offerRejectsOversizedFilesAndBadHashes() {
        val valid = JSONObjectUnderTest.offerJson(size = 128, sha = "a".repeat(64))
        assertEquals(128L, Messages.parseOffer(valid).size)
        val tooBig = JSONObjectUnderTest.offerJson(size = BtConstants.MAX_FILE_BYTES + 1, sha = "a".repeat(64))
        assertThrows(BtProtocolException::class.java) { Messages.parseOffer(tooBig) }
        val badHash = JSONObjectUnderTest.offerJson(size = 128, sha = "xyz")
        assertThrows(BtProtocolException::class.java) { Messages.parseOffer(badHash) }
    }

    private object JSONObjectUnderTest {
        fun offerJson(size: Long, sha: String): ByteArray = org.json.JSONObject()
            .put("taskId", UUID.randomUUID().toString())
            .put("fileName", "book.txt")
            .put("size", size)
            .put("sha256", sha)
            .put("chunkSize", BtConstants.CHUNK_SIZE)
            .put("mime", "text/plain")
            .toString().toByteArray()
    }
}

class ResumePolicyTest {
    @Test
    fun keepsOnlyTheDurablePrefix() {
        assertEquals(0L, ResumePolicy.safeOffset(0, 100, 200, 16))
        assertEquals(64L, ResumePolicy.safeOffset(64, 100, 200, 16))
        assertEquals(0L, ResumePolicy.safeOffset(100, 80, 200, 16))
        assertEquals(200L, ResumePolicy.safeOffset(200, 200, 200, 16))
        assertEquals(0L, ResumePolicy.safeOffset(64, 100, 200, 0))
    }

    @Test
    fun senderAlignmentPreservesEof() {
        assertEquals(100L, ResumePolicy.alignResumeOffset(100, 100, 16))
        assertEquals(96L, ResumePolicy.alignResumeOffset(98, 100, 16))
        assertEquals(0L, ResumePolicy.alignResumeOffset(5, 100, 16))
        assertEquals(0L, ResumePolicy.alignResumeOffset(5, 0, 16))
    }

    @Test
    fun alignsPartialChunksDown() {
        assertEquals(48L, ResumePolicy.safeOffset(50, 100, 200, 16))
        // A partial last chunk is a valid resume point when it reaches EOF.
        assertEquals(200L, ResumePolicy.safeOffset(200, 200, 200, 16))
    }

    @Test
    fun fingerprintMismatchIsDetected() {
        assertTrue(ResumePolicy.sameFingerprint("aa", 10, "AA", 10))
        assertFalse(ResumePolicy.sameFingerprint("aa", 10, "bb", 10))
        assertFalse(ResumePolicy.sameFingerprint("aa", 10, "aa", 11))
    }
}

class DuplicateResolverTest {
    @Test
    fun bothSidesPickTheSameSocketWhenBothDial() {
        val local = "11111111-1111-1111-1111-111111111111"
        val remote = "22222222-2222-2222-2222-222222222222"
        // Socket A dialled by local, socket B dialled by remote.
        val localView = listOf(ConnectionKey(local, remote), ConnectionKey(remote, local))
        val remoteView = listOf(ConnectionKey(local, remote), ConnectionKey(remote, local))
        assertEquals(0, DuplicateResolver.choose(localView))
        assertEquals(0, DuplicateResolver.choose(remoteView))
        assertEquals(localView[0], remoteView[0])
    }

    @Test
    fun singleAndEmptyLists() {
        assertEquals(-1, DuplicateResolver.choose(emptyList()))
        assertEquals(0, DuplicateResolver.choose(listOf(ConnectionKey("a", "b"))))
    }
}

class MessageRoundTripTest {
    @Test
    fun verifiedOmitsNullFieldsAndParsesThemAsNull() {
        val id = UUID.randomUUID().toString()
        val encoded = Messages.encodeVerified(VerifiedMessage(id, true, null, null, null))
        val parsed = Messages.parseVerified(encoded)
        assertTrue(parsed.ok)
        assertEquals(null, parsed.savedName)
        assertEquals(null, parsed.sha256)
        assertEquals(null, parsed.reason)
        assertEquals(id, parsed.taskId)
    }

    @Test
    fun ackRoundTrip() {
        val id = UUID.randomUUID().toString()
        val ack = AckMessage(id, 3, 49152, 8)
        val parsed = Messages.parseAck(Messages.encodeAck(ack))
        assertEquals(ack, parsed)
    }

    @Test
    fun textRejectsOversizedPayload() {
        val huge = "x".repeat(BtConstants.MAX_TEXT_BYTES + 1)
        assertThrows(BtProtocolException::class.java) {
            Messages.parseText(Messages.encodeText(TextMessage(UUID.randomUUID().toString(), huge, 0)))
        }
    }
}

class TransferAcceptPolicyTest {
    @Test
    fun untrustedPeersNeverAutoAcceptEvenForResume() {
        assertFalse(TransferAcceptPolicy.canAutoAccept(false, true, true))
        assertFalse(TransferAcceptPolicy.canAutoAccept(false, true, false))
        assertTrue(TransferAcceptPolicy.canAutoAccept(true, false, true))
        assertTrue(TransferAcceptPolicy.canAutoAccept(true, true, false))
        assertFalse(TransferAcceptPolicy.canAutoAccept(true, false, false))
    }

    @Test
    fun manualAcceptRequiresTheOriginalPeerAndWaitingState() {
        val waiting = TransferTask(
            id = "task",
            direction = TaskDirection.RECEIVE,
            peerId = "device-a",
            peerName = "A",
            fileName = "book.txt",
            size = 100,
            sha256 = "a".repeat(64),
        ).copy(state = TaskState.WAITING_ACCEPT)

        assertTrue(TransferAcceptPolicy.canAccept(waiting, "device-a"))
        assertFalse(TransferAcceptPolicy.canAccept(waiting, "device-b"))
        assertFalse(TransferAcceptPolicy.canAccept(waiting, null))
        assertFalse(TransferAcceptPolicy.canAccept(waiting.copy(state = TaskState.INTERRUPTED), "device-a"))
        assertFalse(
            TransferAcceptPolicy.canAccept(
                waiting.copy(direction = TaskDirection.SEND),
                "device-a",
            ),
        )
    }
}

class FileNamePolicyTest {
    @Test
    fun stripsDirectoriesAndKeepsSupportedExtensions() {
        assertEquals("book.txt", BtUtil.sanitizeFileName("../../book.txt"))
        assertEquals("book.epub", BtUtil.sanitizeFileName("C:\\novels\\book.epub"))
        assertEquals("a_b.txt", BtUtil.sanitizeFileName("a:b.txt"))
        assertEquals(null, BtUtil.sanitizeFileName("book.pdf"))
        assertEquals(null, BtUtil.sanitizeFileName(".."))
        assertEquals("caf\u00e9.txt", BtUtil.sanitizeFileName("cafe\u0301.txt"))
    }

    @Test
    fun truncatesLongNamesButPreservesExtension() {
        val name = "很".repeat(400) + ".epub"
        val safe = BtUtil.sanitizeFileName(name)!!
        assertTrue(safe.length <= 160)
        assertTrue(safe.endsWith(".epub"))
    }

    @Test
    fun progressIsClamped() {
        val task = TransferTask(
            id = "id",
            direction = TaskDirection.RECEIVE,
            peerId = "peer",
            peerName = "phone",
            fileName = "book.txt",
            size = 100,
            sha256 = "a".repeat(64),
            confirmedOffset = 250,
        )
        assertEquals(1f, task.progress)
    }
}

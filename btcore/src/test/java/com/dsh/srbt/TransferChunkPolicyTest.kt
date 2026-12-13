package com.dsh.srbt

import com.dsh.srbt.transfer.TransferChunkPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

/** 分块边界与窗口在途数，都是纯逻辑。 */
class TransferChunkPolicyTest {
    private fun decide(
        seq: Int = 0,
        offset: Long = 0,
        dataSize: Int = 1024,
        taskSize: Long = 4096,
        chunkSize: Int = 1024,
        expectedSeq: Int = 0,
        sessionOffset: Long = 0,
    ) = TransferChunkPolicy.decide(seq, offset, dataSize, taskSize, chunkSize, expectedSeq, sessionOffset)

    @Test
    fun contiguousChunkIsApplied() {
        assertEquals(TransferChunkPolicy.Decision.APPLY, decide())
        assertEquals(TransferChunkPolicy.Decision.APPLY, decide(seq = 2, offset = 2048, expectedSeq = 2, sessionOffset = 2048))
    }

    @Test
    fun duplicateAndGapOnlyAck() {
        assertEquals(TransferChunkPolicy.Decision.ACK_ONLY, decide(seq = 0, offset = 0, expectedSeq = 1, sessionOffset = 1024))
        assertEquals(TransferChunkPolicy.Decision.ACK_ONLY, decide(seq = 2, offset = 2048, expectedSeq = 1, sessionOffset = 1024))
        assertEquals(TransferChunkPolicy.Decision.ACK_ONLY, decide(seq = 1, offset = 0, expectedSeq = 1, sessionOffset = 1024))
    }

    @Test
    fun oversizedOrOutOfRangeChunkIsRejected() {
        assertEquals(TransferChunkPolicy.Decision.REJECT, decide(dataSize = 1025))
        assertEquals(TransferChunkPolicy.Decision.REJECT, decide(offset = 4000, dataSize = 200))
        assertEquals(TransferChunkPolicy.Decision.REJECT, decide(offset = 5000, dataSize = 0))
    }

    @Test
    fun windowCountsInFlightChunksRoundingUp() {
        assertEquals(0, TransferChunkPolicy.chunksInFlight(nextOffset = 0, ackedOffset = 0, chunkSize = 1024))
        assertEquals(0, TransferChunkPolicy.chunksInFlight(nextOffset = 100, ackedOffset = 1024, chunkSize = 1024))
        assertEquals(1, TransferChunkPolicy.chunksInFlight(nextOffset = 100, ackedOffset = 0, chunkSize = 1024))
        assertEquals(1, TransferChunkPolicy.chunksInFlight(nextOffset = 1024, ackedOffset = 0, chunkSize = 1024))
        assertEquals(2, TransferChunkPolicy.chunksInFlight(nextOffset = 1025, ackedOffset = 0, chunkSize = 1024))
        assertEquals(0, TransferChunkPolicy.chunksInFlight(nextOffset = 1024, ackedOffset = 0, chunkSize = 0))
    }
}

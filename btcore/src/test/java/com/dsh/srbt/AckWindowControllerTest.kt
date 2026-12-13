package com.dsh.srbt

import com.dsh.srbt.model.AckMessage
import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.transfer.AckWindowController
import com.dsh.srbt.transfer.SendSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AckWindowControllerTest {
    private val controller = AckWindowController()

    @Test
    fun ackOnlyMovesForwardAndClampsToFileSize() {
        val session = SendSession("t", size = 100, chunkSize = 10)
        assertEquals(30L, controller.applyAck(session, AckMessage("t", 1, 30, 4)))
        assertEquals(30L, session.ackedOffset)
        assertEquals(4, session.window)

        // Duplicate or older ACK never regresses the confirmed offset.
        assertNull(controller.applyAck(session, AckMessage("t", 1, 10, 2)))
        assertEquals(30L, session.ackedOffset)

        // ACK beyond EOF is clamped.
        assertEquals(100L, controller.applyAck(session, AckMessage("t", 2, 500, 4)))
        assertEquals(100L, session.ackedOffset)
    }

    @Test
    fun windowControlsChunksInFlightAndResendRange() {
        val session = SendSession("t", size = 100, chunkSize = 10)
        session.ackedOffset = 20
        session.nextOffset = 60
        session.window = 4
        // 4 chunks already in flight.
        assertFalse(controller.canSend(session))
        session.ackedOffset = 30
        assertTrue(controller.canSend(session))
        assertEquals(30L until 60L, controller.resendRange(session))

        session.nextOffset = 30
        assertNull(controller.resendRange(session))
    }

    @Test
    fun zeroWindowIsTreatedAsOneAndTimeoutUsesConfiguredDeadline() {
        val session = SendSession("t", size = 50, chunkSize = 10)
        session.window = 0
        assertTrue(controller.canSend(session))
        session.lastAckAt = System.currentTimeMillis() - BtConstants.ACK_TIMEOUT_MS - 1
        assertTrue(controller.timedOut(session))
        controller.markAckDeadline(session)
        assertFalse(controller.timedOut(session))
    }
}

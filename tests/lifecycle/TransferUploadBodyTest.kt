package com.dsh.watchreader.imports

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferUploadBodyTest {
    private val noAbort = object : TransferUploadBody.Sink {
        override fun checkAbort() = Unit
        override fun onProgress(total: Long, declared: Long, chunked: Boolean) = Unit
    }

    private fun request(headers: Map<String, String>): TransferHttpCodec.Request =
        TransferHttpCodec.Request("POST", "/upload", emptyMap(), headers)

    private fun copy(
        headers: Map<String, String>,
        body: ByteArray,
        max: Long = 1024,
        sink: TransferUploadBody.Sink = noAbort,
    ): TransferUploadBody.Result {
        val output = ByteArrayOutputStream()
        val result = TransferUploadBody.copy(
            request(headers), ByteArrayInputStream(body), output, max,
            System.nanoTime() + 5_000_000_000L, sink,
        )
        assertEquals("written bytes must match result", result.total, output.size().toLong())
        return result
    }

    @Test
    fun copiesExactFixedLengthBody() {
        val result = copy(mapOf("content-length" to "5"), "hello".toByteArray())
        assertEquals(5, result.total)
        assertFalse(result.overflow)
        assertFalse(result.chunked)
    }

    @Test
    fun rejectsIncompleteFixedBody() {
        try {
            copy(mapOf("content-length" to "10"), "short".toByteArray())
            throw AssertionError("expected IncompleteBodyException")
        } catch (_: TransferUploadBody.IncompleteBodyException) {
            // expected
        }
    }

    @Test
    fun chunkedBodyOverLimitReturnsOverflowWithoutWritingPastLimit() {
        val body = "8\r\n12345678\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII)
        val result = copy(mapOf("transfer-encoding" to "chunked"), body, max = 4)
        assertTrue(result.overflow)
        assertTrue(result.total <= 4)
    }

    @Test
    fun abortStopsBeforePublishingAnyFurtherBytes() {
        val sink = object : TransferUploadBody.Sink {
            override fun checkAbort() = throw TransferUploadBody.AbortedException()
            override fun onProgress(total: Long, declared: Long, chunked: Boolean) = Unit
        }
        try {
            copy(mapOf("content-length" to "5"), "hello".toByteArray(), sink = sink)
            throw AssertionError("expected AbortedException")
        } catch (_: TransferUploadBody.AbortedException) {
            // expected
        }
    }

    @Test
    fun malformedChunkSizeIsReportedAsBadChunk() {
        val body = "-1\r\nabc\r\n0\r\n\r\n".toByteArray(Charsets.US_ASCII)
        try {
            copy(mapOf("transfer-encoding" to "chunked"), body)
            throw AssertionError("expected BadChunkException")
        } catch (_: TransferUploadBody.BadChunkException) {
            // expected
        }
    }

    @Test
    fun sinkIoFailurePropagatesInsteadOfLookingLikeSuccess() {
        val sink = object : TransferUploadBody.Sink {
            override fun checkAbort() = Unit
            override fun onProgress(total: Long, declared: Long, chunked: Boolean) {
                throw IOException("ui failed")
            }
        }
        try {
            copy(mapOf("content-length" to "5"), "hello".toByteArray(), sink = sink)
            throw AssertionError("expected IOException")
        } catch (error: IOException) {
            assertEquals("ui failed", error.message)
        }
    }
}

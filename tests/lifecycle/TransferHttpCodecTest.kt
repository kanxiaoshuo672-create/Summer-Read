package com.dsh.watchreader.imports

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferHttpCodecTest {
    private fun request(raw: String) =
        TransferHttpCodec.readRequest(ByteArrayInputStream(raw.toByteArray(Charsets.US_ASCII)))

    @Test
    fun parsesOriginFormRequestAndDecodedQuery() {
        val parsed = request(
            "GET /api/books?a=one+two&b=%E5%A4%8F HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\nX-Filename: a.txt\r\n\r\n",
        )
        requireNotNull(parsed)
        assertEquals("GET", parsed.method)
        assertEquals("/api/books", parsed.path)
        assertEquals("one two", parsed.query["a"])
        assertEquals("夏", parsed.query["b"])
        assertEquals("a.txt", parsed.headers["x-filename"])
    }

    @Test
    fun rejectsMalformedRequestLineAndAbsoluteTarget() {
        assertNull(request("BOGUS\r\n\r\n"))
        assertNull(request("GET / HTTP/9.9\r\n\r\n"))
        assertNull(request("GET http://example/a HTTP/1.1\r\n\r\n"))
        assertNull(request("GET /a b HTTP/1.1\r\n\r\n"))
    }

    @Test
    fun rejectsAmbiguousBodyFraming() {
        assertNull(
            request(
                "POST /upload HTTP/1.1\r\nContent-Length: 5\r\nTransfer-Encoding: chunked\r\n\r\n",
            ),
        )
        assertNull(
            request(
                "POST /upload HTTP/1.1\r\nContent-Length: 5\r\nContent-Length: 5\r\n\r\n",
            ),
        )
        assertNull(
            request(
                "POST /upload HTTP/1.1\r\nTransfer-Encoding: gzip, chunked\r\n\r\n",
            ),
        )
        assertNull(request("POST /upload HTTP/1.1\r\nContent-Length: -1\r\n\r\n"))
        assertNull(request("POST /upload HTTP/1.1\r\nContent-Length: +1\r\n\r\n"))
    }

    @Test
    fun rejectsBrokenHeadersAndOversizedHead() {
        assertNull(request("GET / HTTP/1.1\r\nNoColon\r\n\r\n"))
        assertNull(request("GET / HTTP/1.1\r\nBad Header: x\r\n\r\n"))
        assertNull(request("GET / HTTP/1.1\r\n X-Folded: x\r\n\r\n"))
        val huge = buildString {
            append("GET / HTTP/1.1\r\n")
            while (length < 65 * 1024) append("X-Fill: ").append("a".repeat(512)).append("\r\n")
            append("\r\n")
        }
        assertNull(request(huge))
    }

    @Test
    fun rejectsTooManyQueryPairs() {
        val query = (0..300).joinToString("&") { "k$it=$it" }
        assertNull(request("GET /?$query HTTP/1.1\r\n\r\n"))
    }

    @Test
    fun readLineEnforcesBoundAndStripsCrLf() {
        val input = ByteArrayInputStream("abc\r\ndef".toByteArray(Charsets.US_ASCII))
        assertEquals("abc", TransferHttpCodec.readLine(input))
        assertEquals("def", TransferHttpCodec.readLine(input))
        assertNull(TransferHttpCodec.readLine(input))

        val oversized = ByteArrayInputStream(ByteArray(9_000) { 'a'.code.toByte() })
        try {
            TransferHttpCodec.readLine(oversized)
            throw AssertionError("expected IOException")
        } catch (_: java.io.IOException) {
            // expected
        }
    }

    @Test
    fun jsonStringEscapesControlsAndQuotes() {
        assertEquals("\"a\\\"b\\\\c\\n\\u0001\"", TransferHttpCodec.jsonString("a\"b\\c\n\u0001"))
        assertTrue(TransferHttpCodec.jsonString(null) == "null")
    }
}

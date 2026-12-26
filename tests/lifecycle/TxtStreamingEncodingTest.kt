package com.dsh.watchreader

import com.dsh.watchreader.reading.txt.StreamingTxtBook
import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Encoding boundaries used by the streaming TXT cache. */
class TxtStreamingEncodingTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun decodesUtf8Gb18030Utf16AndAscii() {
        assertBook("UTF-8", "第一章\n正文 UTF-8\n".toByteArray(Charsets.UTF_8), "正文 UTF-8")
        assertBook(
            "GB18030",
            "第一章\n正文 GB18030\n".toByteArray(Charset.forName("GB18030")),
            "正文 GB18030",
        )
        val utf16 = "第一章\n正文 UTF-16\n"
        assertBook(
            "UTF-16LE",
            byteArrayOf(0xff.toByte(), 0xfe.toByte()) + utf16.toByteArray(Charsets.UTF_16LE),
            "正文 UTF-16",
        )
        assertBook("UTF-8", "Chapter 1\nbody\n".toByteArray(Charsets.US_ASCII), "body")
    }

    @Test fun damagedUtf8BytesDegradeButKeepReadableText() {
        val file = files.newFile("damaged-utf8.txt")
        val bytes = "第一章\n正文仍然可读\n".toByteArray(Charsets.UTF_8) + byteArrayOf(0xff.toByte())
        file.writeBytes(bytes)
        StreamingTxtBook(file).use { book ->
            assertEquals("UTF-8", book.charsetName())
            assertTrue(book.chapter(0).blocks.any { it.text?.toString() == "正文仍然可读" })
        }
    }

    @Test fun incompleteUtf16TailDoesNotPreventOpening() {
        val file = files.newFile("incomplete-utf16.txt")
        val bytes = byteArrayOf(0xff.toByte(), 0xfe.toByte()) +
            "第一章\n正文完整\n".toByteArray(Charsets.UTF_16LE) +
            byteArrayOf(0x41)
        file.writeBytes(bytes)
        StreamingTxtBook(file).use { book ->
            assertEquals("UTF-16LE", book.charsetName())
            val text = book.chapter(0).blocks.joinToString("") { it.text?.toString().orEmpty() }
            assertTrue(text.contains("正文完整"))
        }
    }

    private fun assertBook(charset: String, bytes: ByteArray, body: String) {
        val file = files.newFile("encoding-${charset.lowercase()}-${bytes.size}.txt")
        file.writeBytes(bytes)
        StreamingTxtBook(file).use { book ->
            assertEquals(charset, book.charsetName())
            assertEquals(body, book.chapter(0).blocks.last().text)
        }
    }
}

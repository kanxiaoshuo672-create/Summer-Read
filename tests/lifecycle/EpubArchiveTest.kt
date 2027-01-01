package com.dsh.watchreader.epub

import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubArchiveTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun bufferedReadRejectsOversizedEntryButStreamingStillWorks() {
        val file = files.newFile("large.epub")
        val small = "small metadata".toByteArray()
        val large = ByteArray((8 * 1024 * 1024) + 1)
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("small.txt"))
            zip.write(small)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("large.css"))
            zip.write(large)
            zip.closeEntry()
        }
        val archive = EpubArchive(file)
        try {
            assertEquals("small metadata", String(archive.read("small.txt")!!, Charsets.UTF_8))
            val error = assertThrows(IOException::class.java) { archive.read("large.css") }
            assertTrue(error.message!!.contains("过大"))
            archive.openStream("large.css")!!.use { input ->
                assertEquals(large.size.toLong(), input.readBytes().size.toLong())
            }
        } finally {
            archive.close()
        }
    }


    @Test
    fun lyingDeclaredSizeIsStoppedByActualByteLimit() {
        val file = files.newFile("lying.epub")
        val payload = ByteArray(256 * 1024) { index -> (index % 251).toByte() }
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("lying.css"))
            zip.write(payload)
            zip.closeEntry()
        }
        // Keep the real DEFLATE stream but rewrite the declared uncompressed size
        // in both headers, simulating a hostile/malformed EPUB.
        patchEntrySizes(file, "lying.css", uncompressed = 16L)

        val archive = EpubArchive(file)
        try {
            assertEquals(16L, archive.size("lying.css"))
            val error = assertThrows(IOException::class.java) { archive.read("lying.css", 4 * 1024L) }
            assertTrue(error.message!!.contains("过大"))
            val streamError = assertThrows(IOException::class.java) {
                archive.openStream("lying.css", 4 * 1024L)!!.use { input ->
                    val buffer = ByteArray(1024)
                    while (input.read(buffer) >= 0) {
                        // consume until the hard limit trips
                    }
                }
            }
            assertTrue(streamError.message!!.contains("过大"))
            archive.openStream("lying.css")!!.use { input ->
                assertEquals(payload.size, input.readBytes().size)
            }
        } finally {
            archive.close()
        }
    }

    @Test
    fun corruptedEntryCrcIsRejectedAfterBoundedRead() {
        val file = files.newFile("crc.epub")
        val payload = "crc payload".repeat(16).toByteArray()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("crc.css"))
            zip.write(payload)
            zip.closeEntry()
        }
        patchEntryCrc(file, "crc.css", 0x1234abcd)

        val archive = EpubArchive(file)
        try {
            assertThrows(IOException::class.java) { archive.read("crc.css") }
        } finally {
            archive.close()
        }
    }

    private fun patchEntrySizes(file: File, name: String, uncompressed: Long) {
        patchEntry(file, name) { local, central, _ ->
            writeInt(file, local + 22, uncompressed)
            writeInt(file, central + 24, uncompressed)
        }
    }

    private fun patchEntryCrc(file: File, name: String, crc: Int) {
        patchEntry(file, name) { local, central, _ ->
            writeInt(file, local + 14, crc.toLong())
            writeInt(file, central + 16, crc.toLong())
        }
    }

    private fun patchEntry(file: File, name: String, edit: (Int, Int, Int) -> Unit) {
        val bytes = file.readBytes()
        var offset = 0
        while (offset + 46 <= bytes.size) {
            val signature = readInt(bytes, offset)
            if (signature != 0x02014b50L) {
                offset++
                continue
            }
            val nameLength = readShort(bytes, offset + 28)
            val extraLength = readShort(bytes, offset + 30)
            val commentLength = readShort(bytes, offset + 32)
            if (offset + 46 + nameLength > bytes.size) break
            val entryName = String(bytes, offset + 46, nameLength, Charsets.UTF_8)
            if (entryName == name) {
                val local = readInt(bytes, offset + 42).toInt()
                edit(local, offset, nameLength)
                return
            }
            offset += 46 + nameLength + extraLength + commentLength
        }
        throw AssertionError("ZIP entry not found: $name")
    }

    private fun readShort(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)

    private fun readInt(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xff) or
            ((bytes[offset + 1].toLong() and 0xff) shl 8) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or
            ((bytes[offset + 3].toLong() and 0xff) shl 24)

    private fun writeInt(file: File, offset: Int, value: Long) {
        RandomAccessFile(file, "rw").use { output ->
            output.seek(offset.toLong())
            output.write(value.toInt() and 0xff)
            output.write((value.toInt() ushr 8) and 0xff)
            output.write((value.toInt() ushr 16) and 0xff)
            output.write((value.toInt() ushr 24) and 0xff)
        }
    }

    @Test
    fun closeIsIdempotentAndEntryReadsFailAfterClose() {
        val file = files.newFile("empty.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("a.txt"))
            zip.write("a".toByteArray())
            zip.closeEntry()
        }
        val archive = EpubArchive(file)
        archive.close()
        archive.close()
        assertThrows(IllegalStateException::class.java) { archive.read("a.txt") }
    }
}

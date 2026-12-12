package com.dsh.watchreader.epub

import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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

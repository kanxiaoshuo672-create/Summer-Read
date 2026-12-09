package com.dsh.watchreader.backup

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookFingerprintTest {
    @get:Rule
    val files = TemporaryFolder()

    @Test
    fun sameContentProducesTheSameStableFingerprint() {
        val first = files.newFile("a.txt").apply { writeText("hello") }
        val second = files.newFile("b.txt").apply { writeText("hello") }
        val one = BookFingerprint.of(first)
        val two = BookFingerprint.of(second)
        assertNotNull(one)
        assertEquals(64, one!!.length)
        assertEquals(one, two)
    }

    @Test
    fun changedContentOrMissingFileChangesTheResult() {
        val first = files.newFile("a.txt").apply { writeText("hello") }
        val second = files.newFile("b.txt").apply { writeText("world") }
        assertNotEquals(BookFingerprint.of(first), BookFingerprint.of(second))
        assertNull(BookFingerprint.of(File(files.root, "missing.txt")))
    }

    @Test
    fun tailSampleCatchesChangesBeyondTheHeadWindow() {
        val first = files.newFile("a.bin").apply {
            writeBytes(ByteArray(BookFingerprint.SAMPLE_BYTES + 1024))
        }
        val second = files.newFile("b.bin").apply {
            writeBytes(ByteArray(BookFingerprint.SAMPLE_BYTES + 1024).also {
                it[it.lastIndex] = 1
            })
        }
        assertNotEquals(BookFingerprint.of(first), BookFingerprint.of(second))
    }

    @Test
    fun emptyFileStillHasAStableFingerprint() {
        val empty = files.newFile("empty.txt")
        val value = BookFingerprint.of(empty)
        assertNotNull(value)
        assertEquals(value, BookFingerprint.of(empty))
    }
}

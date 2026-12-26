package com.dsh.watchreader.epub

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EpubFontFormatTest {
    @Test
    fun acceptsSfntFamiliesAndRejectsUnsupportedContainers() {
        val ttf = ByteArray(16).also { it[0] = 0x00; it[1] = 0x01 }
        assertArrayEquals(ttf, EpubFontFormat.normalize(ttf))
        val otf = ByteArray(16).also { "OTTO".toByteArray().copyInto(it) }
        assertArrayEquals(otf, EpubFontFormat.normalize(otf))
        val woff2 = ByteArray(16).also { "wOF2".toByteArray().copyInto(it) }
        assertNull(EpubFontFormat.normalize(woff2))
        assertNull(EpubFontFormat.normalize(ByteArray(8)))
    }

    @Test
    fun reconstructsAOneTableWoffAsSfnt() {
        val head = ByteArray(54)
        ByteBuffer.wrap(head).order(ByteOrder.BIG_ENDIAN).putInt(0, 0x00010000)
        val woff = ByteArray(118)
        val buffer = ByteBuffer.wrap(woff).order(ByteOrder.BIG_ENDIAN)
        buffer.put(0, 'w'.code.toByte())
        buffer.put(1, 'O'.code.toByte())
        buffer.put(2, 'F'.code.toByte())
        buffer.put(3, 'F'.code.toByte())
        buffer.putInt(4, 0x00010000)
        buffer.putInt(8, woff.size)
        buffer.putShort(12, 1)
        buffer.putInt(16, 84)
        buffer.putInt(44, 0x68656164)
        buffer.putInt(48, 64)
        buffer.putInt(52, 54)
        buffer.putInt(56, 54)
        head.copyInto(woff, 64)
        val sfnt = EpubFontFormat.normalize(woff)
        assertNotNull(sfnt)
        assertEquals(84, sfnt!!.size)
        val out = ByteBuffer.wrap(sfnt).order(ByteOrder.BIG_ENDIAN)
        assertEquals(0x00010000, out.getInt(0))
        assertEquals(1, out.getShort(4).toInt())
        assertEquals(0x68656164, out.getInt(12))
        assertEquals(28, out.getInt(20))
        assertEquals(54, out.getInt(24))
    }
}

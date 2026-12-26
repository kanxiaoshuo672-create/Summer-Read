package com.dsh.srbt

import com.dsh.srbt.model.BtUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferFilePolicyTest {
    @Test
    fun backupArchiveNamesAreAllowedOnlyForTheBackupPolicy() {
        val name = "SummerRead-FullBackup-20261215-221000.zip"
        assertTrue(BtUtil.isBackupArchive(name))
        assertTrue(BtUtil.supportedTransfer(name))
        assertFalse(BtUtil.supportedBook(name))
        assertEquals(name, BtUtil.sanitizeTransferFileName(name))
        assertNull(BtUtil.sanitizeFileName(name))
    }

    @Test
    fun ordinaryZipAndShortPrefixAreRejected() {
        assertFalse(BtUtil.isBackupArchive("book.zip"))
        assertFalse(BtUtil.isBackupArchive("SummerRead-.zip"))
        assertFalse(BtUtil.isBackupArchive("SummerRead-FullBackup.zip.part"))
        assertNull(BtUtil.sanitizeTransferFileName("book.zip"))
    }

    @Test
    fun pathSeparatorsAreStillStrippedFromBackupNames() {
        assertEquals(
            "SummerRead-FullBackup-20261215-221000.zip",
            BtUtil.sanitizeTransferFileName("../SummerRead-FullBackup-20261215-221000.zip"),
        )
    }

    @Test
    fun bookRulesAndNameNormalisationRemainUnchanged() {
        assertEquals("小说 01.epub", BtUtil.sanitizeFileName("小说 01.epub"))
        assertTrue(BtUtil.supportedBook("A.TXT"))
        assertNull(BtUtil.sanitizeFileName("../book.exe"))
    }

    @Test
    fun stripsDirectoriesAndKeepsSupportedExtensions() {
        assertEquals("book.txt", BtUtil.sanitizeFileName("../../book.txt"))
        assertEquals("book.epub", BtUtil.sanitizeFileName("C:\\novels\\book.epub"))
        assertEquals("a_b.txt", BtUtil.sanitizeFileName("a:b.txt"))
        assertNull(BtUtil.sanitizeFileName("book.pdf"))
        assertNull(BtUtil.sanitizeFileName(".."))
        assertEquals("caf\u00e9.txt", BtUtil.sanitizeFileName("cafe\u0301.txt"))
    }

    @Test
    fun truncatesLongNamesButPreservesExtension() {
        val name = "很".repeat(400) + ".epub"
        val safe = BtUtil.sanitizeFileName(name)!!
        assertTrue(safe.length <= 160)
        assertTrue(safe.endsWith(".epub"))
    }
}

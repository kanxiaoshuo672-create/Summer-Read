package com.dsh.watchreader.backup

import org.junit.Assert.assertThrows
import org.junit.Test

class BackupJsonSafetyTest {
    @Test
    fun parseObjectRejectsDeepNestingBeforeRecursiveParser() {
        val text = "{\"a\":".repeat(80) + "0" + "}".repeat(80)
        assertThrows(BackupFormatException::class.java) {
            BackupJson.parseObject(text)
        }
    }
}

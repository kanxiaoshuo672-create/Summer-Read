package com.dsh.watchreader.epub

import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 同一 XHTML 的多个 <style> 共用单章 4096 条规则预算。 */
class EpubCssBudgetTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun multipleStyleBlocksShareTheChapterBudget() {
        val archiveFile = files.newFile("archive.epub")
        ZipOutputStream(archiveFile.outputStream()).use { zip -> }
        val rules = mutableListOf<CssRule>()
        val css = buildString {
            repeat(4096) { append("x").append(it).append(" { text-indent: 1em }") }
        }
        val xhtml = "<html><head><style>$css</style>" +
            "<style>p { text-decoration: underline }</style></head></html>"
        val archive = EpubArchive(archiveFile)
        try {
            EpubContentParser(archive) {}.collectCss(
                ByteArrayInputStream(xhtml.toByteArray()),
                "",
                rules,
            )
        } finally {
            archive.close()
        }
        assertEquals(4096, rules.size)
        assertEquals("x0", rules.first().selector.single())
        assertEquals("x4095", rules.last().selector.single())
    }
}

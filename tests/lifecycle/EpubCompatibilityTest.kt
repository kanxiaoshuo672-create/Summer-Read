package com.dsh.watchreader

import com.dsh.watchreader.epub.EpubBook
import com.dsh.watchreader.epub.EpubNavigation
import com.dsh.watchreader.epub.EpubPathResolver
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 真实 EPUB 常见的容器/OPF/导航边界：
 * 多个 rootfile、OPF 不在根目录、URL 编码与空格、路径越界、无效 spine idref、
 * 缺失 metadata、landmarks 与 toc 并存、NCX 与 nav 混合。
 */
class EpubCompatibilityTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun prefersPackageRootfileAndSupportsEncodedOpfPath() {
        val file = epub(
            "META-INF/container.xml" to
                """<container><rootfiles>""" +
                """<rootfile full-path="OPS%2Fbook.opf" media-type="application/oebps-package+xml"/>""" +
                """<rootfile full-path="ignored.opf" media-type="text/plain"/>""" +
                """</rootfiles></container>""",
            "OPS/book.opf" to opf(
                title = "编码路径",
                items = listOf("""<item id="c" href="text/ch%201.xhtml" media-type="application/xhtml+xml"/>"""),
                spine = listOf("c"),
            ),
            "OPS/text/ch 1.xhtml" to "<html><body><p>正文</p></body></html>",
        )
        val book = EpubBook(file)
        try {
            assertEquals("编码路径", book.title())
            assertEquals(1, book.chapterCount())
            assertTrue(book.chapterResourceExists(0))
        } finally {
            book.close()
        }
    }

    @Test
    fun clampsTraversalInsideArchiveRoot() {
        assertEquals("outside.xhtml", EpubPathResolver.resolve("OPS", "../../outside.xhtml"))
        assertEquals("OPS/ch.xhtml", EpubPathResolver.resolve("OPS", "/OPS/ch.xhtml"))
        assertEquals("", EpubPathResolver.resolve("OPS", "\u0000bad.xhtml"))
        assertEquals("book.opf", EpubPathResolver.resolve("", "OPS/../book.opf"))

        val file = epub(
            "META-INF/container.xml" to container("OPS/book.opf"),
            "OPS/book.opf" to opf(
                items = listOf("""<item id="c" href="../../outside.xhtml" media-type="application/xhtml+xml"/>"""),
                spine = listOf("c"),
            ),
            "outside.xhtml" to "<html><body><p>根目录资源</p></body></html>",
        )
        val book = EpubBook(file)
        try {
            assertTrue("越界路径必须被夹回根目录而不是读取失败", book.chapterResourceExists(0))
        } finally {
            book.close()
        }
    }

    @Test
    fun skipsInvalidSpineIdrefButKeepsReadableChapters() {
        val file = epub(
            "META-INF/container.xml" to container("book.opf"),
            "book.opf" to opf(
                items = listOf("""<item id="ok" href="ok.xhtml" media-type="application/xhtml+xml"/>"""),
                spine = listOf("missing", "ok", "also-missing"),
            ),
            "ok.xhtml" to "<html><body><p>可读正文</p></body></html>",
        )
        val book = EpubBook(file)
        try {
            assertEquals(1, book.chapterCount())
            assertTrue(book.chapterResourceExists(0))
        } finally {
            book.close()
        }
    }

    @Test
    fun missingMetadataFallsBackToFileNameAndEmptyAuthor() {
        val file = epub(
            "META-INF/container.xml" to container("book.opf"),
            "book.opf" to
                """<package><manifest>""" +
                """<item id="c" href="c.xhtml" media-type="application/xhtml+xml"/>""" +
                """</manifest><spine><itemref idref="c"/></spine></package>""",
            "c.xhtml" to "<html><body><p>正文</p></body></html>",
        )
        val book = EpubBook(file)
        try {
            assertEquals(file.nameWithoutExtension, book.title())
            assertEquals("", book.author())
        } finally {
            book.close()
        }
    }

    @Test
    fun duplicateManifestIdKeepsTheBookOpen() {
        val file = epub(
            "META-INF/container.xml" to container("book.opf"),
            "book.opf" to
                """<package><manifest>""" +
                """<item id="dup" href="first.xhtml" media-type="application/xhtml+xml"/>""" +
                """<item id="dup" href="second.xhtml" media-type="application/xhtml+xml"/>""" +
                """</manifest><spine><itemref idref="dup"/></spine></package>""",
            "first.xhtml" to "<html><body><p>第一份</p></body></html>",
            "second.xhtml" to "<html><body><p>第二份</p></body></html>",
        )
        val book = EpubBook(file)
        try {
            assertEquals(1, book.chapterCount())
            assertTrue(book.chapterResourceExists(0))
        } finally {
            book.close()
        }
    }

    @Test
    fun navUsesTocInsteadOfLandmarks() {
        val file = epub(
            "META-INF/container.xml" to container("OPS/book.opf"),
            "OPS/book.opf" to opf(
                items = listOf(
                    """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""",
                    """<item id="c" href="ch.xhtml" media-type="application/xhtml+xml"/>""",
                ),
                spine = listOf("c"),
            ),
            "OPS/nav.xhtml" to
                """<html><body>""" +
                """<nav epub:type="landmarks"><a href="ch.xhtml">封面</a></nav>""" +
                """<nav epub:type="toc"><a href="ch.xhtml">第一章 正文</a></nav>""" +
                """<nav epub:type="page-list"><a href="ch.xhtml">第 1 页</a></nav>""" +
                """</body></html>""",
            "OPS/ch.xhtml" to "<html><body><p>正文</p></body></html>",
        )
        val book = EpubBook(file)
        try {
            assertEquals("第一章 正文", book.chapterTitle(0))
        } finally {
            book.close()
        }
    }

    @Test
    fun navFillsEntriesMissingFromNcx() {
        val file = epub(
            "META-INF/container.xml" to container("OPS/book.opf"),
            "OPS/book.opf" to opf(
                items = listOf(
                    """<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""",
                    """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""",
                    """<item id="a" href="a.xhtml" media-type="application/xhtml+xml"/>""",
                    """<item id="b" href="b.xhtml" media-type="application/xhtml+xml"/>""",
                ),
                spine = listOf("a", "b"),
                toc = "ncx",
            ),
            "OPS/toc.ncx" to
                """<ncx><navMap><navPoint><navLabel><text>NCX 第一章</text></navLabel>""" +
                """<content src="a.xhtml"/></navPoint></navMap></ncx>""",
            "OPS/nav.xhtml" to
                """<html><body><nav epub:type="toc">""" +
                """<a href="a.xhtml">nav 第一章</a><a href="b.xhtml">nav 第二章</a>""" +
                """</nav></body></html>""",
            "OPS/a.xhtml" to "<html><body><p>a</p></body></html>",
            "OPS/b.xhtml" to "<html><body><p>b</p></body></html>",
        )
        val book = EpubBook(file)
        try {
            assertEquals("NCX 第一章", book.chapterTitle(0))
            assertEquals("nav 第二章", book.chapterTitle(1))
        } finally {
            book.close()
        }
    }

    @Test
    fun ncxDoesNotReuseTextFromPreviousNavPoint() {
        val titles = EpubNavigation.parseNcx(
            ByteArrayInputStream(
                """
                <ncx><navMap>
                  <navPoint><navLabel><text>没有链接</text></navLabel></navPoint>
                  <navPoint><navLabel><text>第二章</text></navLabel><content src="b.xhtml"/></navPoint>
                </navMap></ncx>
                """.trimIndent().toByteArray(),
            ),
            "toc.ncx",
        )
        assertEquals(mapOf("b.xhtml" to "第二章"), titles)
    }

    @Test
    fun navKeepsFirstTitleForMultipleAnchorsInOneFile() {
        val titles = EpubNavigation.parseNav(
            ByteArrayInputStream(
                ("""<html><body><nav epub:type="toc">""" +
                    """<a href="ch.xhtml#one">第一节</a><a href="ch.xhtml#two">第二节</a>""" +
                    """</nav></body></html>""").toByteArray(),
            ),
            "nav.xhtml",
        )
        assertEquals(mapOf("ch.xhtml" to "第一节"), titles)
    }

    @Test
    fun invalidContainerAndMissingOpfStayExplicitErrors() {
        val broken = epub("META-INF/container.xml" to "<container><rootfiles>")
        assertThrows(Exception::class.java) { EpubBook(broken) }

        val noRootfile = epub("META-INF/container.xml" to "<container><rootfiles/></container>")
        assertThrows(Exception::class.java) { EpubBook(noRootfile) }
    }

    private fun container(opf: String): String =
        """<container><rootfiles><rootfile full-path="$opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""

    private fun opf(
        title: String? = null,
        items: List<String>,
        spine: List<String>,
        toc: String? = null,
    ): String = buildString {
        append("<package><metadata>")
        if (title != null) append("<dc:title>").append(title).append("</dc:title>")
        append("</metadata><manifest>")
        items.forEach(::append)
        append("</manifest><spine")
        if (toc != null) append(" toc=\"").append(toc).append('"')
        append('>')
        spine.forEach { append("<itemref idref=\"").append(it).append("\"/>") }
        append("</spine></package>")
    }

    private fun epub(vararg entries: Pair<String, String>): File {
        val file = files.newFile("book-${System.nanoTime()}.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, value) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(value.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return file
    }
}

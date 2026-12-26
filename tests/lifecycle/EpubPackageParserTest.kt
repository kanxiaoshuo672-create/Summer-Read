package com.dsh.watchreader.epub

import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubPackageParserTest {
    @get:Rule
    val files = TemporaryFolder()

    @Test
    fun parsesContainerOpfMetadataSpineAndCover() {
        val file = fixture()
        EpubArchive(file).use { archive ->
            val parsed = EpubPackageParser.parse(archive, file)
            assertEquals("测试书", parsed.title)
            assertEquals("作者甲", parsed.author)
            assertEquals(listOf("OPS/text/ch1.xhtml"), parsed.spineHrefs)
            assertEquals("ncx", parsed.tocId)
            assertEquals("OPS/images/cover.png", parsed.coverPath)
            assertEquals("text/css", parsed.manifest.getValue("css").mediaType)
            assertTrue("nav" in parsed.manifest.getValue("nav").properties)
        }
    }

    @Test
    fun missingContainerIsRejectedWithTheExistingMessage() {
        val file = zip(mapOf("mimetype" to "application/epub+zip"))
        EpubArchive(file).use { archive ->
            val error = assertThrows(IOException::class.java) { EpubPackageParser.parse(archive, file) }
            assertEquals("不是有效的 EPUB：缺 OPF", error.message)
        }
    }

    @Test
    fun missingOpfAndDrmAndMalformedDocumentsAreRejected() {
        val missingOpf = zip(
            mapOf(
                "META-INF/container.xml" to
                    """<container><rootfiles><rootfile full-path="missing.opf"/></rootfiles></container>""",
            ),
        )
        EpubArchive(missingOpf).use { archive ->
            val error = assertThrows(IOException::class.java) { EpubPackageParser.parse(archive, missingOpf) }
            assertEquals("OPF 不存在", error.message)
        }

        val drm = zip(
            linkedMapOf(
                "META-INF/container.xml" to
                    """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""",
                "book.opf" to
                    """<package><manifest><item id="ch" href="ch.xhtml" media-type="application/xhtml+xml"/>""" +
                    """</manifest><spine><itemref idref="ch"/></spine></package>""",
                "META-INF/encryption.xml" to
                    """<encryption><EncryptedData><EncryptionMethod""" +
                    """ Algorithm="http://www.w3.org/2001/04/xmlenc#aes256-cbc"/>""" +
                    """<CipherData><CipherReference URI="ch.xhtml"/></CipherData></EncryptedData></encryption>""",
            ),
        )
        EpubArchive(drm).use { archive ->
            val error = assertThrows(IOException::class.java) { EpubPackageParser.parse(archive, drm) }
            assertEquals("这本 EPUB 有 DRM，暂不支持", error.message)
        }

        val malformedContainer = zip(mapOf("META-INF/container.xml" to "<container><rootfile"))
        EpubArchive(malformedContainer).use { archive ->
            val error = assertThrows(IOException::class.java) {
                EpubPackageParser.parse(archive, malformedContainer)
            }
            assertEquals("container.xml 解析失败", error.message)
        }

        val malformedOpf = zip(
            mapOf(
                "META-INF/container.xml" to
                    """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""",
                "book.opf" to "<",
            ),
        )
        EpubArchive(malformedOpf).use { archive ->
            val error = assertThrows(IOException::class.java) { EpubPackageParser.parse(archive, malformedOpf) }
            assertEquals("OPF 解析失败", error.message)
        }
    }

    @Test
    fun fontObfuscationIsReadAsFontMetadataRatherThanDrm() {
        val file = zip(
            linkedMapOf(
                "META-INF/container.xml" to
                    """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""",
                "book.opf" to
                    """<package unique-identifier="uid"><metadata>""" +
                    """<dc:identifier id="uid">urn:uuid:01234567-89ab-cdef-0123-456789abcdef</dc:identifier>""" +
                    """</metadata><manifest>""" +
                    """<item id="ch" href="ch.xhtml" media-type="application/xhtml+xml"/>""" +
                    """<item id="font" href="OPS/fonts/one.ttf" media-type="font/ttf"/>""" +
                    """</manifest><spine><itemref idref="ch"/></spine></package>""",
                "META-INF/encryption.xml" to
                    """<encryption><EncryptedData><EncryptionMethod""" +
                    """ Algorithm="http://www.idpf.org/2008/embedding"/>""" +
                    """<CipherData><CipherReference URI="OPS/fonts/one.ttf"/></CipherData>""" +
                    """</EncryptedData></encryption>""",
            ),
        )
        EpubArchive(file).use { archive ->
            val parsed = EpubPackageParser.parse(archive, file)
            assertEquals("urn:uuid:01234567-89ab-cdef-0123-456789abcdef", parsed.uniqueIdentifier)
            assertEquals(
                EpubEncryptionKind.IDPF_FONT,
                parsed.encryption.find("OPS/fonts/one.ttf")?.kind,
            )
            assertEquals(listOf("OPS/fonts/one.ttf"), parsed.fontItems.map { it.href })
        }
    }

    @Test
    fun missingMetadataFallsBackToTheFileNameAndEmptyAuthor() {
        val file = zip(
            linkedMapOf(
                "META-INF/container.xml" to
                    """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""",
                "book.opf" to
                    """<package><manifest><item id="ch" href="ch.xhtml" media-type="application/xhtml+xml"/>""" +
                    """</manifest><spine><itemref idref="ch"/></spine></package>""",
            ),
            "plain.epub",
        )
        EpubArchive(file).use { archive ->
            val parsed = EpubPackageParser.parse(archive, file)
            assertEquals("plain", parsed.title)
            assertEquals("", parsed.author)
            assertEquals(listOf("ch.xhtml"), parsed.spineHrefs)
            assertNotNull(parsed.manifest["ch"])
        }
    }

    @Test
    fun truncatesOversizedMetadata() {
        val huge = "长".repeat(1000)
        val file = zip(
            linkedMapOf(
                "META-INF/container.xml" to
                    """<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""",
                "book.opf" to
                    """<package><metadata><title>$huge</title><creator>$huge</creator></metadata>""" +
                    """<manifest><item id="ch" href="ch.xhtml" media-type="application/xhtml+xml"/>""" +
                    """</manifest><spine><itemref idref="ch"/></spine></package>""",
            ),
        )
        EpubArchive(file).use { archive ->
            val parsed = EpubPackageParser.parse(archive, file)
            assertEquals(512, parsed.title.length)
            assertEquals(512, parsed.author.length)
        }
    }

    private fun fixture(): File = zip(
        linkedMapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to
                """<container><rootfiles><rootfile full-path="OPS/book.opf"/></rootfiles></container>""",
            "OPS/book.opf" to
                """<package><metadata><title>测试书</title><creator>作者甲</creator></metadata>""" +
                """<manifest><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""" +
                """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""" +
                """<item id="css" href="style.css" media-type="text/css"/>""" +
                """<item id="cover" href="images/cover.png" media-type="image/png" properties="cover-image"/>""" +
                """<item id="ch" href="text/ch1.xhtml" media-type="application/xhtml+xml"/></manifest>""" +
                """<spine toc="ncx"><itemref idref="ch"/></spine></package>""",
            "OPS/toc.ncx" to
                """<ncx><navMap><navPoint><navLabel><text>第一章</text></navLabel>""" +
                """<content src="text/ch1.xhtml"/></navPoint></navMap></ncx>""",
            "OPS/nav.xhtml" to """<html><body><nav><a href="text/ch1.xhtml">第一章</a></nav></body></html>""",
            "OPS/style.css" to "p { text-indent: 2em; }",
            "OPS/text/ch1.xhtml" to "<html><body><p>正文</p></body></html>",
            "OPS/images/cover.png" to "not-a-real-png",
        ),
    )

    private fun zip(entries: Map<String, String>, name: String = "fixture-${System.nanoTime()}.epub"): File {
        val file = files.newFile(name)
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return file
    }
}

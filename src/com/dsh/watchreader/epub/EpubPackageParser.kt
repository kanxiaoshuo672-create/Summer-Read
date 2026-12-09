package com.dsh.watchreader.epub

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import org.xmlpull.v1.XmlPullParser

internal class EpubManifestItem(
    val href: String,
    val mediaType: String,
    val properties: String,
)

/** OPF/container 的解析结果；不包含章节正文和图片缓存。 */
internal class EpubPackage(
    val title: String,
    val author: String,
    val coverPath: String?,
    val spineHrefs: List<String>,
    val manifest: Map<String, EpubManifestItem>,
    val tocId: String?,
)

/**
 * 解析 EPUB 容器：META-INF/container.xml → OPF → manifest/spine/metadata。
 *
 * 只读 ZIP entry，不打开章节、不解析 CSS；解析失败保持原来的用户可见错误文案。
 */
internal object EpubPackageParser {
    fun parse(archive: EpubArchive, file: File): EpubPackage {
        if (archive.has("META-INF/encryption.xml")) {
            throw IOException("这本 EPUB 有 DRM，暂不支持")
        }
        val opfPath = findOpfPath(archive) ?: throw IOException("不是有效的 EPUB：缺 OPF")
        return parseOpf(archive, file, opfPath)
    }

    private fun findOpfPath(archive: EpubArchive): String? {
        if (!archive.has("META-INF/container.xml")) return null
        val bytes = archive.read("META-INF/container.xml") ?: return null
        val parser = EpubXml.parser()
        try {
            parser.setInput(ByteArrayInputStream(bytes), null)
            while (true) {
                when (parser.next()) {
                    XmlPullParser.END_DOCUMENT -> return null
                    XmlPullParser.START_TAG -> if (EpubXml.local(parser.name) == "rootfile") {
                        val path = parser.getAttributeValue(null, "full-path")
                        if (!path.isNullOrEmpty()) return path
                    }
                }
            }
        } catch (_: Exception) {
            throw IOException("container.xml 解析失败")
        }
    }

    private fun parseOpf(archive: EpubArchive, file: File, opfPath: String): EpubPackage {
        val bytes = archive.read(opfPath) ?: throw IOException("OPF 不存在")
        val parser = EpubXml.parser()
        var title = stripExtension(file.name)
        var author = ""
        var coverId: String? = null
        var spineToc: String? = null
        val spineIds = mutableListOf<String>()
        val manifest = linkedMapOf<String, EpubManifestItem>()
        try {
            parser.setInput(ByteArrayInputStream(bytes), null)
            var event = parser.next()
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (EpubXml.local(parser.name)) {
                        "item" -> {
                            val id = parser.getAttributeValue(null, "id")
                            val href = parser.getAttributeValue(null, "href")
                            val mediaType = parser.getAttributeValue(null, "media-type").orEmpty()
                            val properties = parser.getAttributeValue(null, "properties").orEmpty()
                            if (id != null && href != null) {
                                manifest[id] = EpubManifestItem(
                                    EpubPathResolver.resolve(EpubPathResolver.directory(opfPath), href),
                                    mediaType,
                                    properties,
                                )
                            }
                        }
                        "spine" -> spineToc = parser.getAttributeValue(null, "toc")
                        "itemref" -> {
                            val id = parser.getAttributeValue(null, "idref")
                            if (id != null) spineIds.add(id)
                        }
                        "meta" -> {
                            val name = parser.getAttributeValue(null, "name")
                            val content = parser.getAttributeValue(null, "content")
                            if (name == "cover" && content != null) coverId = content
                        }
                        "title" -> {
                            val text = EpubXml.safeText(parser)?.trimAscii()
                            if (!text.isNullOrEmpty()) title = text
                        }
                        "creator" -> {
                            val text = EpubXml.safeText(parser)
                            if (text != null) author = text.trimAscii()
                        }
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
            throw IOException("OPF 解析失败")
        }

        val spineHrefs = spineIds.mapNotNull { id -> manifest[id]?.href }
        val coverPath = coverId?.let { manifest[it]?.href }
            ?: manifest.values.firstOrNull { "cover-image" in it.properties }?.href
        return EpubPackage(
            title = title,
            author = author,
            coverPath = coverPath,
            spineHrefs = spineHrefs,
            manifest = manifest,
            tocId = spineToc,
        )
    }

    private fun stripExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }
}

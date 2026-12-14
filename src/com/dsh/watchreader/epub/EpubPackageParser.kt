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
    /** spine 里 idref 找不到 manifest 条目的数量；>0 表示这本书只能部分阅读。 */
    val spineSkipped: Int = 0,
)

/**
 * 解析 EPUB 容器：META-INF/container.xml → OPF → manifest/spine/metadata。
 *
 * 只读 ZIP entry，不打开章节、不解析 CSS；解析失败保持原来的用户可见错误文案。
 */
internal object EpubPackageParser {
    private const val MAX_METADATA_CHARS = 512
    private const val MAX_MANIFEST_ITEMS = 20_000
    private const val MAX_SPINE_ITEMS = 20_000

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
        var fallback: String? = null
        try {
            parser.setInput(ByteArrayInputStream(bytes), null)
            while (true) {
                when (parser.next()) {
                    XmlPullParser.END_DOCUMENT -> break
                    XmlPullParser.START_TAG -> if (EpubXml.local(parser.name) == "rootfile") {
                        val raw = parser.getAttributeValue(null, "full-path")
                        if (!raw.isNullOrEmpty()) {
                            val path = EpubPathResolver.resolve("", raw)
                            if (path.isNotEmpty()) {
                                // 多个 rootfile 时优先选 OPF 的 media-type；没有类型信息
                                // 的书仍取第一个，避免整本书打不开。
                                if (parser.getAttributeValue(null, "media-type") == "application/oebps-package+xml") {
                                    return path
                                }
                                if (fallback == null) fallback = path
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
            throw IOException("container.xml 解析失败")
        }
        return fallback
    }

    private fun parseOpf(archive: EpubArchive, file: File, opfPath: String): EpubPackage {
        val bytes = archive.read(opfPath) ?: throw IOException("OPF 不存在")
        val parser = EpubXml.parser()
        var title = stripExtension(file.name)
        var author = ""
        var coverId: String? = null
        var coverHref: String? = null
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
                            if (id != null && !href.isNullOrEmpty()) {
                                if (manifest.size >= MAX_MANIFEST_ITEMS) {
                                    throw IOException("OPF 清单条目过多")
                                }
                                val resolved = EpubPathResolver.resolve(EpubPathResolver.directory(opfPath), href)
                                if (resolved.isNotEmpty()) {
                                    manifest[id] = EpubManifestItem(resolved, mediaType, properties)
                                }
                            }
                        }
                        "spine" -> spineToc = parser.getAttributeValue(null, "toc")
                        "itemref" -> {
                            val id = parser.getAttributeValue(null, "idref")
                            if (id != null) {
                                if (spineIds.size >= MAX_SPINE_ITEMS) {
                                    throw IOException("OPF spine 条目过多")
                                }
                                spineIds.add(id)
                            }
                        }
                        "meta" -> {
                            val name = parser.getAttributeValue(null, "name")
                            val content = parser.getAttributeValue(null, "content")
                            if (name == "cover" && content != null) coverId = content
                            // EPUB3 也允许 <meta property="cover-image" href="..."/>；
                            // 不常见，但比忽略整条封面信息安全。
                            val property = parser.getAttributeValue(null, "property")
                            val href = parser.getAttributeValue(null, "href")
                            if (property == "cover-image" && !href.isNullOrEmpty()) coverHref = href
                        }
                        "title" -> {
                            val text = EpubXml.safeText(parser)?.trimAscii()
                            if (!text.isNullOrEmpty()) title = text.take(MAX_METADATA_CHARS)
                        }
                        "creator" -> {
                            val text = EpubXml.safeText(parser)
                            if (text != null) author = text.trimAscii().take(MAX_METADATA_CHARS)
                        }
                    }
                }
                event = parser.next()
            }
        } catch (error: IOException) {
            throw error
        } catch (_: Exception) {
            throw IOException("OPF 解析失败")
        }

        val spineHrefs = spineIds.mapNotNull { id -> manifest[id]?.href }
        val coverPath = coverId?.let { manifest[it]?.href }
            ?: coverHref?.let { EpubPathResolver.resolve(EpubPathResolver.directory(opfPath), it) }
            ?: manifest.values.firstOrNull { EpubCssParser.hasWord(it.properties, "cover-image") }?.href
        return EpubPackage(
            title = title,
            author = author,
            coverPath = coverPath,
            spineHrefs = spineHrefs,
            manifest = manifest,
            tocId = spineToc,
            spineSkipped = spineIds.size - spineHrefs.size,
        )
    }

    private fun stripExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }
}

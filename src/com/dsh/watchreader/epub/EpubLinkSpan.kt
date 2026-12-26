package com.dsh.watchreader.epub

import java.net.URI
import java.util.Locale

/** 正文链接的分类；只有 INTERNAL/SAME_CHAPTER/FOOTNOTE 会跳书内，EXTERNAL 仅允许 http(s)。 */
internal enum class EpubLinkKind {
    UNRESOLVED,
    SAME_CHAPTER,
    INTERNAL,
    EXTERNAL,
    FOOTNOTE,
    UNSUPPORTED,
}

/**
 * 一段可点击的正文文字范围。
 *
 * [targetChapter] 和 [targetFragment] 在 EpubBook 完成 spine 映射后填写；
 * [start]/[end] 是章内 UTF-16 偏移，和阅读进度、搜索坐标一致。
 */
internal data class EpubLinkSpan(
    val start: Int,
    val end: Int,
    val href: String,
    val kind: EpubLinkKind = EpubLinkKind.UNRESOLVED,
    val targetChapter: Int = -1,
    val targetFragment: String? = null,
    val footnoteTarget: String? = null,
    val noteref: Boolean = false,
) {
    fun contains(offset: Int): Boolean = offset >= start && offset < end
}

internal data class EpubLinkResolution(
    val kind: EpubLinkKind,
    val targetChapter: Int = -1,
    val targetFragment: String? = null,
    val footnoteTarget: String? = null,
)

/**
 * Pure link classification shared by production parsing and host tests.
 *
 * It deliberately refuses every scheme except http/https and every protocol-relative
 * address. A local file, javascript/data URL, or malformed URI is UNSUPPORTED and is
 * never handed to the platform Intent layer.
 */
internal object EpubLinkResolver {
    fun classify(
        href: String,
        baseDir: String,
        currentHref: String,
        currentChapter: Int,
        spineByHref: Map<String, Int>,
        noteref: Boolean,
    ): EpubLinkResolution {
        val target = href.trim { it <= ' ' || it == '\u00a0' }
        if (target.isEmpty() || target.any { it.isISOControl() }) {
            return EpubLinkResolution(EpubLinkKind.UNSUPPORTED)
        }
        if (target.startsWith("//")) return EpubLinkResolution(EpubLinkKind.UNSUPPORTED)

        val scheme = schemeOf(target)
        if (scheme != null) {
            if (scheme != "http" && scheme != "https") {
                return EpubLinkResolution(EpubLinkKind.UNSUPPORTED)
            }
            return if (validHttpUrl(target)) {
                EpubLinkResolution(EpubLinkKind.EXTERNAL)
            } else {
                EpubLinkResolution(EpubLinkKind.UNSUPPORTED)
            }
        }

        val reference = EpubPathResolver.resolveReference(baseDir, target)
        val rawPath = target.substringBefore('#').substringBefore('?')
        val path = if (rawPath.isEmpty()) currentHref else reference.path
        if (path.isEmpty()) return EpubLinkResolution(EpubLinkKind.UNSUPPORTED)
        val chapter = spineByHref[path] ?: return EpubLinkResolution(EpubLinkKind.UNSUPPORTED)
        val fragment = reference.fragment?.takeIf { it.isNotEmpty() }
        if (noteref && fragment != null) {
            return EpubLinkResolution(
                kind = EpubLinkKind.FOOTNOTE,
                targetChapter = chapter,
                targetFragment = fragment,
                footnoteTarget = fragment,
            )
        }
        return EpubLinkResolution(
            kind = if (chapter == currentChapter) EpubLinkKind.SAME_CHAPTER else EpubLinkKind.INTERNAL,
            targetChapter = chapter,
            targetFragment = fragment,
        )
    }

    private fun schemeOf(value: String): String? {
        val colon = value.indexOf(':')
        if (colon <= 0) return null
        for (index in 0 until colon) {
            val ch = value[index]
            val valid = if (index == 0) {
                ch in 'a'..'z' || ch in 'A'..'Z'
            } else {
                ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '+' || ch == '-' || ch == '.'
            }
            if (!valid) return null
        }
        return value.substring(0, colon).lowercase(Locale.US)
    }

    private fun validHttpUrl(value: String): Boolean {
        if (value.any { it.isWhitespace() }) return false
        return try {
            val uri = URI(value)
            val scheme = uri.scheme?.lowercase(Locale.US)
            (scheme == "http" || scheme == "https") && !uri.host.isNullOrEmpty()
        } catch (_: Exception) {
            false
        }
    }
}

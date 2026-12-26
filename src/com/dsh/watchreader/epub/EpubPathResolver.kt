package com.dsh.watchreader.epub

import java.net.URLDecoder
import java.util.ArrayDeque

/**
 * A resolved EPUB internal reference with its URL components kept separate.
 * [path] addresses a container entry; [query] and [fragment] are never silently
 * discarded, so links and anchors can round-trip without changing ZIP lookup.
 */
internal data class EpubReference(
    val path: String,
    val query: String?,
    val fragment: String?,
) {
    fun toHref(): String = buildString {
        append(path)
        if (query != null) append('?').append(query)
        if (fragment != null) append('#').append(fragment)
    }
}

/** Resolves EPUB-relative hrefs without allowing paths to escape the archive root. */
internal object EpubPathResolver {
    fun resolve(baseDir: String, href: String): String = resolveReference(baseDir, href).path

    fun resolveReference(baseDir: String, href: String): EpubReference {
        val normalized = href.replace('\\', '/')
        val hash = normalized.indexOf('#')
        val beforeFragment = if (hash >= 0) normalized.substring(0, hash) else normalized
        val rawFragment = if (hash >= 0) normalized.substring(hash + 1) else null
        val question = beforeFragment.indexOf('?')
        val rawPath = if (question >= 0) beforeFragment.substring(0, question) else beforeFragment
        val rawQuery = if (question >= 0) beforeFragment.substring(question + 1) else null
        val path = decodePath(rawPath)
        val fragment = rawFragment?.let { decodeComponent(it) ?: it }
        if (path == null) return EpubReference("", rawQuery, fragment)
        // EPUB allows a leading / to mean the container root; do not append baseDir.
        val base = if (path.startsWith("/")) "" else baseDir
        val relative = path.trimStart('/')
        val combined = if (base.isEmpty()) relative else "$base/$relative"
        val parts = ArrayDeque<String>()
        for (part in combined.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeLast() else Unit
                else -> parts.addLast(part)
            }
        }
        return EpubReference(parts.joinToString("/"), rawQuery, fragment)
    }

    fun directory(path: String): String {
        val slash = path.lastIndexOf('/')
        return if (slash > 0) path.substring(0, slash) else ""
    }

    private fun decodePath(value: String): String? {
        val decoded = decodeComponent(value) ?: value
        if ('\u0000' in decoded) return null
        return decoded
    }

    private fun decodeComponent(value: String): String? = try {
        // Keep literal '+' as '+'; URLDecoder would otherwise turn it into a space.
        URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    } catch (_: Exception) {
        null
    }
}

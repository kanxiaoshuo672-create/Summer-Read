package com.dsh.watchreader.epub

import java.net.URLDecoder
import java.util.ArrayDeque

/** Resolves EPUB-relative hrefs without allowing paths to escape the archive root. */
internal object EpubPathResolver {
    fun resolve(baseDir: String, href: String): String {
        var path = href.substringBefore('#').replace('\\', '/')
        try {
            path = URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
        }
        if (path.indexOf('\u0000') >= 0) return ""
        // EPUB 允许以 / 开头表示容器根目录；不能把它拼到 baseDir 后面。
        val base = if (path.startsWith("/")) "" else baseDir
        path = path.trimStart('/')
        val combined = if (base.isEmpty()) path else "$base/$path"
        val parts = ArrayDeque<String>()
        for (part in combined.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(part)
            }
        }
        return parts.joinToString("/")
    }

    fun directory(path: String): String {
        val slash = path.lastIndexOf('/')
        return if (slash > 0) path.substring(0, slash) else ""
    }
}

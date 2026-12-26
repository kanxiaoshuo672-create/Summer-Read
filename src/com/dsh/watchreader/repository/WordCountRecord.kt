package com.dsh.watchreader.repository

import java.io.File

/**
 * wordcount 记录的两种格式：
 * - 旧版 `size|mtime|count`，一律视为已完成；
 * - 新版 `2|size|mtime|total|done`，done 是已算完的章节数，-1 表示完成。
 *
 * 文件大小或修改时间变化后整条记录作废，断点不会串到另一本书上。
 */
internal class WordCountRecord(
    val size: Long,
    val modified: Long,
    val total: Long,
    val done: Int,
) {
    fun matches(file: File): Boolean = size == file.length() && modified == file.lastModified()

    fun completed(file: File): Long? = if (matches(file) && done < 0) total else null

    fun serialize(): String = "$VERSION|$size|$modified|$total|$done"

    companion object {
        const val VERSION = "2"

        fun of(file: File, total: Long, done: Int): WordCountRecord =
            WordCountRecord(file.length(), file.lastModified(), total, done)

        fun parse(raw: String?): WordCountRecord? {
            if (raw == null) return null
            val parts = raw.split('|')
            if (parts.size == 3) {
                val size = parts[0].toLongOrNull() ?: return null
                val modified = parts[1].toLongOrNull() ?: return null
                val count = parts[2].toLongOrNull() ?: return null
                return WordCountRecord(size, modified, count, -1)
            }
            if (parts.size != 5 || parts[0] != VERSION) return null
            val size = parts[1].toLongOrNull() ?: return null
            val modified = parts[2].toLongOrNull() ?: return null
            val total = parts[3].toLongOrNull() ?: return null
            val done = parts[4].toIntOrNull() ?: return null
            return WordCountRecord(size, modified, total, done)
        }
    }
}

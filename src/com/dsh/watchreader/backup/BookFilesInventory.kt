package com.dsh.watchreader.backup

import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.Book
import com.dsh.watchreader.data.Limits
import com.dsh.watchreader.engine.ReadingEngine
import java.io.Closeable

/** 生产环境的本地书籍探测：完整 SHA-256 + 按需打开书籍校验章节。 */
internal class BookFilesInventory(private val files: BookFileAccess) : LocalBookInventory, Closeable {
    private data class CachedState(val size: Long, val modified: Long, val state: LocalBookState)

    private val states = HashMap<String, CachedState?>()
    private val chapterCounts = HashMap<String, Int?>()
    // Keep only a couple of books open: chapterLength may parse a chapter, and an
    // unbounded map would retain every book's chapter cache during a large restore.
    private val opened = object : LinkedHashMap<String, Book>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Book>?): Boolean {
            if (size <= MAX_OPEN_BOOKS) return false
            eldest?.value?.let { runCatching { it.close() } }
            return true
        }
    }

    override fun find(name: String): LocalBookState? {
        val file = files.bookFile(name) ?: return null
        val size = file.length()
        val modified = file.lastModified()
        val cached = states[name]
        if (cached != null && cached.size == size && cached.modified == modified) return cached.state
        val state = LocalBookState(
            name = name,
            format = bookFormatOf(name),
            sizeBytes = size,
            sha256 = BookDigest.sha256(file),
            contentFingerprint = BookFingerprint.of(file),
        )
        states[name] = CachedState(size, modified, state)
        return state
    }

    override fun chapterCount(name: String): Int? {
        if (chapterCounts.containsKey(name)) return chapterCounts[name]
        val result = try {
            open(name)?.canonicalChapterCount()
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
        chapterCounts[name] = result
        return result
    }

    override fun chapterLength(name: String, chapter: Int): Int? = try {
        val book = open(name) ?: return null
        if (chapter < 0 || chapter >= book.canonicalChapterCount()) {
            null
        } else {
            book.canonicalChapterChars(chapter)
        }
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun open(name: String): Book? {
        opened[name]?.let { return it }
        val file = files.bookFile(name) ?: return null
        return try {
            ReadingEngine.open(file, chapterCharLimit = { Limits.MAX_CHAPTER_CHARS })
                .also { opened[name] = it }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    override fun close() {
        for (book in opened.values) runCatching { book.close() }
        opened.clear()
    }

    private companion object {
        const val MAX_OPEN_BOOKS = 2
    }
}

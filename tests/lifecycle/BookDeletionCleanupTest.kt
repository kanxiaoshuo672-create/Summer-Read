package com.dsh.watchreader.repository

import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.data.preferences.FakeSharedPreferences
import com.dsh.watchreader.data.preferences.PreferenceFiles
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.data.preferences.WordCountDataStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 删除文件成功后才清元数据；单个类别失败不能阻断其他类别，但必须如实返回 false。
 */
class BookDeletionCleanupTest {
    private val fake = FakeSharedPreferences()
    private val stores = ReaderStores.withAccess(PreferenceFiles.of(fake))
    private val wordCounts = WordCountDataStore(PreferenceFiles.of(fake))
    private val reading = FakeReading()
    private val cleanup = BookDeletionCleanup(
        reading,
        BookmarkRepository(stores.bookmarks),
        stores.collections,
        wordCounts,
        stores.shelf,
    )

    @Test
    fun removesProgressBookmarksCollectionsAndWordCacheForTheDeletedBook() {
        stores.progress.save("a.epub", 3, 20, 40, "第三章")
        stores.collections.assign("a.epub", "星海")
        stores.collections.assign("b.epub", "星海")
        stores.collections.setAutoIgnored("a.epub", true)
        stores.collections.setAutoIgnored("keep.epub", true)
        stores.shelf.setPinned("a.epub", true)
        stores.shelf.setPinned("keep.epub", true)
        assertTrue(stores.bookmarks.add("a.epub", Bookmark(1, 2, 3, "第一章", "片段", 10L)))
        wordCounts.write("a.epub", "1|2|3")

        assertTrue(cleanup.cleanup("a.epub"))

        assertEquals(0, stores.progress.read("a.epub").chapter)
        assertEquals("", stores.progress.read("a.epub").title)
        assertTrue(reading.clearedProgress.contains("a.epub"))
        assertEquals(listOf("b.epub"), stores.collections.list().single().books)
        assertEquals(setOf("keep.epub"), stores.collections.autoIgnored())
        assertTrue(stores.shelf.pinned("keep.epub"))
        assertFalse(stores.shelf.pinned("a.epub"))
        assertTrue(stores.bookmarks.list("a.epub").isEmpty())
        assertNull(wordCounts.read("a.epub"))
    }

    @Test
    fun cleanupDoesNotTouchOtherBooks() {
        stores.progress.save("keep.epub", 2, 10, 20, "第二章")
        stores.collections.assign("keep.epub", "保留")
        wordCounts.write("keep.epub", "1|2|3")

        assertTrue(cleanup.cleanup("missing.epub"))

        assertEquals(2, stores.progress.read("keep.epub").chapter)
        assertEquals(listOf("keep.epub"), stores.collections.list().single().books)
        assertEquals("1|2|3", wordCounts.read("keep.epub"))
    }

    @Test
    fun oneFailingCategoryDoesNotSkipTheOthersButReturnsFalse() {
        fake.failAllCommits = true

        assertFalse(cleanup.cleanup("a.epub"))

        assertTrue(reading.clearedProgress.contains("a.epub"))
    }

    private inner class FakeReading : ReadingStateStore {
        val clearedProgress = HashSet<String>()
        override fun resumeBook(): String? = null
        override fun clearResume(name: String) = Unit
        override fun clearProgress(name: String) {
            clearedProgress.add(name)
            // 复用真实 Store，覆盖“删除后重新导入不继承旧进度”的实际键清理。
            stores.progress.clear(name)
        }
        override fun progress(name: String) = ReadingProgress(0, 0, 0, "", 0L)
        override fun saveProgress(name: String, chapter: Int, offset: Int, percent: Int, title: String?, durable: Boolean) = true
        override fun bookSeconds(name: String) = 0
    }
}

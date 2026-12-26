package com.dsh.watchreader.repository

import com.dsh.watchreader.Bookmark
import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.contracts.BookPublishResult
import com.dsh.watchreader.data.preferences.FakeSharedPreferences
import com.dsh.watchreader.data.preferences.PreferenceFiles
import com.dsh.watchreader.data.preferences.ReaderStores
import com.dsh.watchreader.data.preferences.WordCountDataStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 统一删除入口：文件失败保留元数据，文件删除后元数据可幂等重试。 */
class BookDeletionServiceTest {
    @get:Rule val temp = TemporaryFolder()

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
        stores.identities,
    )

    private fun seed(name: String) {
        stores.progress.save(name, 3, 20, 40, "第三章")
        stores.collections.assign(name, "星海")
        stores.collections.setAutoIgnored(name, true)
        stores.shelf.setPinned(name, true)
        assertTrue(stores.bookmarks.add(name, Bookmark(1, 2, 3, "第一章", "片段", 10L)))
        wordCounts.write(name, "1|2|3")
    }

    private fun assertClean(name: String) {
        assertEquals(0, stores.progress.read(name).chapter)
        assertTrue(stores.bookmarks.list(name).isEmpty())
        assertTrue(stores.collections.list().isEmpty())
        assertFalse(stores.shelf.pinned(name))
        assertNull(wordCounts.read(name))
    }

    @Test
    fun fileDeleteFailureKeepsAllMetadata() {
        val directory = temp.newFolder("books")
        val file = File(directory, "a.epub").apply { writeText("book") }
        val files = FakeFiles(directory).apply { failDelete = true }
        val service = BookDeletionService(files, reading, cleanup)
        seed(file.name)

        assertFalse(service.delete(file.name))
        assertTrue(file.isFile)
        assertEquals(3, stores.progress.read(file.name).chapter)
        assertTrue(stores.bookmarks.list(file.name).isNotEmpty())
        assertTrue(stores.collections.list().isNotEmpty())
    }

    @Test
    fun repeatedDeleteIsIdempotentAndRetriesMetadataCleanup() {
        val directory = temp.newFolder("books")
        val file = File(directory, "a.epub").apply { writeText("book") }
        val service = BookDeletionService(FakeFiles(directory), reading, cleanup)
        seed(file.name)

        fake.failAllCommits = true
        assertFalse(service.delete(file.name))
        assertFalse(file.exists())

        // 文件已删除，但即使第一次清理未确认，重试也不会造成额外损坏。
        fake.failAllCommits = false
        assertTrue(service.delete(file.name))
        assertClean(file.name)
        assertTrue(service.delete(file.name))
        assertClean(file.name)
    }

    private class FakeFiles(private val directory: File) : BookFileAccess {
        var failDelete = false

        override fun bookDirectory(): File = directory
        override fun bookFiles(): List<File> = directory.listFiles().orEmpty().toList()
        override fun bookFile(name: String): File? = bookPath(name)?.takeIf { it.isFile }
        override fun bookPath(name: String): File? =
            if (name == File(name).name && (name.endsWith(".txt") || name.endsWith(".epub"))) {
                File(directory, name)
            } else {
                null
            }

        override fun publish(temp: File, target: File, overwrite: Boolean): BookPublishResult = BookPublishResult.Failed
        override fun publishUnique(
            temp: File,
            directory: File,
            preferred: File,
            keepBoth: Boolean,
        ): BookPublishResult = BookPublishResult.Failed

        override fun delete(target: File): Boolean = !failDelete && target.isFile && target.delete()
        override fun exists(target: File): Boolean = target.isFile
        override fun size(target: File): Long = if (target.isFile) target.length() else 0L
    }

    private inner class FakeReading : ReadingStateStore {
        override fun resumeBook(): String? = null
        override fun clearResume(name: String) = Unit
        override fun clearProgress(name: String) {
            stores.progress.clear(name)
        }
        override fun progress(name: String) = ReadingProgress(0, 0, 0, "", 0L)
        override fun saveProgress(
            name: String,
            chapter: Int,
            offset: Int,
            percent: Int,
            title: String?,
            durable: Boolean,
        ): Boolean = true
        override fun bookSeconds(name: String): Int = 0
    }
}

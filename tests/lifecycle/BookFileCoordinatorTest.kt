package com.dsh.watchreader.data

import com.dsh.watchreader.files.BookFileCoordinator
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookFileCoordinatorTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun publishesAtomicallyAndProtectsExistingFileOnConflict() {
        val dir = temp.newFolder()
        val target = File(dir, "book.txt")
        target.writeText("old")
        val incoming = File(dir, "incoming.tmp").apply { writeText("new") }

        assertEquals(BookFileCoordinator.Result.Conflict, BookFileCoordinator.publish(incoming, target, false))
        assertEquals("old", target.readText())
        assertEquals(BookFileCoordinator.Result.Saved, BookFileCoordinator.publish(incoming, target, true))
        assertEquals("new", target.readText())
        assertFalse(incoming.exists())
    }

    @Test fun fallbackCopyPublishesAcrossVolumesAndRemovesTheSource() {
        val sourceDir = temp.newFolder("internal")
        val targetDir = temp.newFolder("books")
        val source = File(sourceDir, "receive.part").apply { writeText("跨分区内容") }
        val target = File(targetDir, "book.txt")

        assertEquals(BookFileCoordinator.Result.Saved, BookFileCoordinator.copyIntoPlace(source, target, false))
        assertEquals("跨分区内容", target.readText())
        assertFalse("临时文件应被清理", source.exists())
        assertTrue(targetDir.listFiles()!!.none { it.name.startsWith(".publish-") })
    }

    @Test fun fallbackCopyNeverOverwritesOnConflict() {
        val dir = temp.newFolder()
        val target = File(dir, "book.txt").apply { writeText("old") }
        val source = temp.newFile("receive.part").apply { writeText("new") }

        assertEquals(BookFileCoordinator.Result.Conflict, BookFileCoordinator.copyIntoPlace(source, target, false))
        assertEquals("old", target.readText())
        assertTrue(source.exists())
    }

    @Test fun uniqueNamesAndDeletesShareTheMutationLock() {
        val dir = temp.newFolder()
        val original = File(dir, "book.epub").apply { writeText("first") }
        val copy = File(dir, ".tmp-copy").apply { writeText("second") }
        assertEquals(BookFileCoordinator.Result.Saved, BookFileCoordinator.publishUnique(copy, dir, original, true))
        assertEquals("second", File(dir, "book-1.epub").readText())
        assertTrue(BookFileCoordinator.delete(original))
        assertFalse(BookFileCoordinator.exists(original))
    }

    @Test fun concurrentUniquePublicationsNeverOverwriteEachOther() {
        val dir = temp.newFolder()
        val preferred = File(dir, "parallel.txt")
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val results = (1..2).map { index ->
                val tempFile = File(dir, ".tmp-$index").apply { writeText("payload-$index") }
                pool.submit<BookFileCoordinator.Result> {
                    ready.countDown()
                    check(start.await(5, TimeUnit.SECONDS))
                    BookFileCoordinator.publishUnique(tempFile, dir, preferred, true)
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            start.countDown()
            assertEquals(listOf(BookFileCoordinator.Result.Saved, BookFileCoordinator.Result.Saved), results.map { it.get(5, TimeUnit.SECONDS) })
            val payloads = dir.listFiles()!!.filter { it.isFile && it.name.startsWith("parallel") }.map { it.readText() }.toSet()
            assertEquals(setOf("payload-1", "payload-2"), payloads)
        } finally {
            pool.shutdownNow()
        }
    }
}

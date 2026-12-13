package com.dsh.watchreader.repository

import com.dsh.watchreader.data.preferences.FakeSharedPreferences
import com.dsh.watchreader.data.preferences.PreferenceFiles
import com.dsh.watchreader.data.preferences.ReaderStores
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Repository 只做 Store 之上的数据访问协调：批量接口必须把真实提交结果原样
 * 交给 ViewModel，不能把部分成功包装成全部成功。
 */
class RepositoryServicesTest {
    private val fake = FakeSharedPreferences()
    private val stores = ReaderStores.withAccess(PreferenceFiles.of(fake))
    private val collections = ReadingCollectionRepository(stores.collections)

    @Test
    fun collectionRepositoryBatchesRemovalsAndReadsOneSnapshot() {
        stores.collections.assign("a.epub", "星海")
        stores.collections.assign("b.epub", "星海")
        stores.collections.assign("b.epub", "另一套")
        stores.collections.setAutoIgnored("c.epub", true)

        assertTrue(collections.removeFromCollections(listOf("a.epub", "b.epub", "缺失.epub")))

        assertTrue(stores.collections.list().isEmpty())
        assertEquals(setOf("c.epub"), collections.snapshot().autoIgnored)
    }

    @Test
    fun collectionRepositoryReportsCommitFailureWithoutLying() {
        stores.collections.assign("a.epub", "星海")
        fake.failNextCommit = true

        assertFalse(collections.removeFromCollections(listOf("a.epub")))
        assertEquals(listOf("a.epub"), stores.collections.list().single().books)
    }

    @Test
    fun autoIgnoreBatchKeepsAllTargetsConsistent() {
        assertTrue(collections.setAutoIgnored(listOf("a.epub", "b.epub"), true))
        assertTrue(collections.setAutoIgnored(listOf("a.epub"), false))

        assertEquals(setOf("b.epub"), collections.snapshot().autoIgnored)
    }
}

package com.dsh.watchreader.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 批量置顶必须只改目标书，不能把“当前全部置顶集合”误当成目标集合，
 * 否则整组置顶会顺手取消其他置顶书籍。
 */
class ShelfDataStoreTest {
    private val fake = FakeSharedPreferences()
    private val store = ShelfDataStore(PreferenceFiles.of(fake))

    @Test
    fun updatePinnedMergesWithExistingPinsAndKeepsOthers() {
        store.setPinned("old-a.txt", true)
        store.setPinned("old-b.txt", true)
        val before = fake.commits

        assertTrue(store.updatePinned(listOf("group-1.txt", "group-2.txt", "group-1.txt"), true))

        assertEquals(1, fake.commits - before)
        assertEquals(setOf("old-a.txt", "old-b.txt", "group-1.txt", "group-2.txt"), store.snapshotPinned().keys)
    }

    @Test
    fun updatePinnedOnlyClearsRequestedBooks() {
        store.setPinned("keep.txt", true)
        store.setPinned("drop.txt", true)
        store.setPinned("also-keep.txt", true)

        assertTrue(store.updatePinned(listOf("drop.txt", "missing.txt"), false))

        assertEquals(setOf("keep.txt", "also-keep.txt"), store.snapshotPinned().keys)
    }

    @Test
    fun failedCommitKeepsPreviousPinnedState() {
        store.setPinned("keep.txt", true)
        store.setPinned("drop.txt", true)
        fake.failNextCommit = true

        assertFalse(store.updatePinned(listOf("drop.txt"), false))

        assertEquals(setOf("keep.txt", "drop.txt"), store.snapshotPinned().keys)
    }

    @Test
    fun emptyTargetsAreConfirmedWithoutWriting() {
        val before = fake.commits
        assertTrue(store.updatePinned(emptyList(), true))
        assertTrue(store.updatePinned(listOf("", ""), true))
        assertEquals(before, fake.commits)
    }
}

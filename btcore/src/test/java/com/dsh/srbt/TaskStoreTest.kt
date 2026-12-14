package com.dsh.srbt

import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask
import com.dsh.srbt.transfer.TaskStore
import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Persistence and crash-recovery rules, exercised with a real filesystem on the JVM. */
class TaskStoreTest {
    private lateinit var dir: File
    private lateinit var context: Context

    @Before
    fun setUp() {
        dir = File(System.getProperty("java.io.tmpdir"), "srbt-test-${UUID.randomUUID()}").apply { mkdirs() }
        context = TestContext(dir)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun roundTripsEveryFieldAndNullableValue() {
        val store = TaskStore(context)
        val id = UUID.randomUUID().toString()
        val source = File(dir, "source.epub").apply { writeBytes(ByteArray(16)) }
        val task = TransferTask(
            id = id,
            direction = TaskDirection.SEND,
            peerId = "peer-id",
            peerName = "Phone",
            fileName = "book.epub",
            size = 123456,
            sha256 = "a".repeat(64),
            chunkSize = 16384,
            mime = "application/epub+zip",
            state = TaskState.QUEUED,
            confirmedOffset = 32768,
            localPath = source.absolutePath,
            sourceUri = "content://book/1",
            startedAt = 111L,
            createdAt = 222L,
        )
        store.upsert(task)

        val reloaded = TaskStore(context).get(id)
        assertNotNull(reloaded)
        assertEquals(task, reloaded)
        assertEquals(111L, reloaded!!.startedAt)
        assertNull(reloaded.savedName)
        assertNull(reloaded.error)
    }

    @Test
    fun recoverKeepsDurableReceivePrefix() {
        val store = TaskStore(context)
        val id = UUID.randomUUID().toString()
        val temp = store.tempFile(id)
        temp.parentFile?.mkdirs()
        temp.writeBytes(ByteArray(8192) { 7 })
        store.upsert(
            TransferTask(
                id = id,
                direction = TaskDirection.RECEIVE,
                peerId = "peer",
                peerName = "Phone",
                fileName = "book.txt",
                size = 20000,
                sha256 = "b".repeat(64),
                chunkSize = 8192,
                state = TaskState.TRANSFERRING,
                confirmedOffset = 8192,
                localPath = temp.absolutePath,
            ),
        )

        val recovered = TaskStore(context).get(id)!!
        assertEquals(TaskState.INTERRUPTED, recovered.state)
        assertEquals(8192L, recovered.confirmedOffset)
    }

    @Test
    fun recoverResetsWhenTempIsShorterThanConfirmed() {
        val store = TaskStore(context)
        val id = UUID.randomUUID().toString()
        val temp = store.tempFile(id)
        temp.parentFile?.mkdirs()
        temp.writeBytes(ByteArray(1024))
        store.upsert(
            TransferTask(
                id = id,
                direction = TaskDirection.RECEIVE,
                peerId = "peer",
                peerName = "Phone",
                fileName = "book.txt",
                size = 20000,
                sha256 = "c".repeat(64),
                chunkSize = 8192,
                state = TaskState.TRANSFERRING,
                confirmedOffset = 8192,
                localPath = temp.absolutePath,
            ),
        )

        val recovered = TaskStore(context).get(id)!!
        assertEquals(0L, recovered.confirmedOffset)
        assertEquals(TaskState.INTERRUPTED, recovered.state)
    }

    @Test
    fun completedReceiveIsNotReopened() {
        val store = TaskStore(context)
        val id = UUID.randomUUID().toString()
        store.upsert(
            TransferTask(
                id = id,
                direction = TaskDirection.RECEIVE,
                peerId = "peer",
                peerName = "Phone",
                fileName = "book.txt",
                size = 100,
                sha256 = "d".repeat(64),
                state = TaskState.COMPLETED,
                confirmedOffset = 100,
                savedName = "book-1.txt",
            ),
        )
        val recovered = TaskStore(context).get(id)!!
        assertEquals(TaskState.COMPLETED, recovered.state)
        assertEquals("book-1.txt", recovered.savedName)
        assertEquals(100L, recovered.confirmedOffset)
    }

    @Test
    fun removeDropsTheRecordAndItsTempFile() {
        val store = TaskStore(context)
        val id = UUID.randomUUID().toString()
        store.upsert(
            TransferTask(
                id = id,
                direction = TaskDirection.RECEIVE,
                peerId = "peer",
                peerName = "Phone",
                fileName = "book.txt",
                size = 10,
                sha256 = "",
                state = TaskState.CANCELLED,
            ),
        )
        val temp = store.tempFile(id).apply { writeBytes(ByteArray(4)) }
        store.remove(id)
        assertNull(store.get(id))
        assertTrue(!temp.exists())
        assertNull(TaskStore(context).get(id))
    }

    @Test
    fun receiveAdmissionIsCappedAndTerminalTasksFreeASlot() {
        val store = TaskStore(context)
        assertTrue(store.admitReceive(receiveTask("r1"), 2))
        assertTrue(store.admitReceive(receiveTask("r2"), 2))
        assertFalse(store.admitReceive(receiveTask("r3"), 2))
        assertFalse(store.admitReceive(receiveTask("r1"), 2))
        assertTrue(store.get("r1") != null)
        assertFalse(store.get("r3") != null)

        // 等待确认中的任务不可淘汰；有可淘汰的中断/失败任务时，配额满也不应
        // 永久拒绝新报价。
        store.update("r1") { it.copy(state = TaskState.FAILED) }
        assertTrue(store.admitReceive(receiveTask("r3"), 2))
        assertNull(store.get("r1"))
        assertFalse(store.admitReceive(receiveTask("r4"), 2))

        // 失败的任务自动让位；终态（完成/取消）不占配额。
        store.update("r3") { it.copy(state = TaskState.FAILED) }
        assertTrue(store.admitReceive(receiveTask("r4"), 2))
        assertNull(store.get("r3"))
        store.update("r2") { it.copy(state = TaskState.COMPLETED) }
        assertTrue(store.admitReceive(receiveTask("r5"), 2))
    }

    private fun receiveTask(id: String) = TransferTask(
        id = id,
        direction = TaskDirection.RECEIVE,
        peerId = "peer",
        peerName = "Phone",
        fileName = "book.txt",
        size = 100,
        sha256 = "e".repeat(64),
        state = TaskState.WAITING_ACCEPT,
    )

    @Test
    fun corruptRegistryDoesNotCrashAndIsPreserved() {
        dir.resolve("bt-tasks.json").writeText("{not json")
        val store = TaskStore(context)
        assertTrue(store.all().isEmpty())
        assertTrue(dir.resolve("bt-tasks.corrupt.json").isFile)
    }

    private class TestContext(private val dir: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = dir
    }
}

package com.dsh.srbt

import android.content.Context
import android.content.ContextWrapper
import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask
import com.dsh.srbt.transfer.TaskStateRules
import com.dsh.srbt.transfer.TaskStore
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** 条件更新与旧 JSON 兼容性；模拟 PREPARING 取消与迟到回调竞争。 */
class TaskStoreTransitionTest {
    private lateinit var dir: File
    private lateinit var context: Context

    @Before
    fun setUp() {
        dir = File(System.getProperty("java.io.tmpdir"), "srbt-cond-${UUID.randomUUID()}").apply { mkdirs() }
        context = TestContext(dir)
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun conditionalUpdateDoesNotTouchCancelledPrepareTask() {
        val store = TaskStore(context)
        val id = UUID.randomUUID().toString()
        store.upsert(task(id, TaskState.PREPARING))
        store.updateIfState(id, setOf(TaskState.PREPARING)) { it.copy(state = TaskState.CANCELLED) }

        // 后台准备线程完成后尝试转 QUEUED，必须失败且不修改任何字段。
        val ready = store.updateIfState(id, setOf(TaskState.PREPARING)) {
            it.copy(state = TaskState.QUEUED, sha256 = "a".repeat(64), error = "不应写入")
        }
        assertNull(ready)
        val current = store.get(id)!!
        assertEquals(TaskState.CANCELLED, current.state)
        assertEquals("", current.sha256)
        assertNull(current.error)
    }

    @Test
    fun blockedTransitionIsRejectedAtomically() {
        val store = TaskStore(context)
        val id = UUID.randomUUID().toString()
        store.upsert(task(id, TaskState.CANCELLED, error = "用户取消"))

        val result = store.update(id) {
            it.copy(state = TaskState.QUEUED, error = "迟到回调")
        }
        assertNull(result)
        val current = store.get(id)!!
        assertEquals(TaskState.CANCELLED, current.state)
        assertEquals("用户取消", current.error)
    }

    @Test
    fun completedTaskDoesNotBecomeFailedOrInterrupted() {
        val store = TaskStore(context)
        val id = UUID.randomUUID().toString()
        store.upsert(task(id, TaskState.COMPLETED, error = null))

        assertNull(store.update(id) { it.copy(state = TaskState.FAILED, error = "late reject") })
        assertNull(store.update(id) { it.copy(state = TaskState.INTERRUPTED) })
        assertEquals(TaskState.COMPLETED, store.get(id)!!.state)
    }

    @Test
    fun lateAckRejectVerifiedCannotRewriteCancelledTask() {
        val store = TaskStore(context)
        val id = UUID.randomUUID().toString()
        store.upsert(task(id, TaskState.CANCELLED, error = "用户取消"))

        // 迟到 ACK 试图推进偏移并把状态拉回 TRANSFERRING
        assertNull(
            store.update(id) {
                it.copy(state = TaskState.TRANSFERRING, confirmedOffset = 80L)
            },
        )
        // 迟到 REJECT / 校验失败
        assertNull(store.update(id) { it.copy(state = TaskState.FAILED, error = "late reject") })
        val current = store.get(id)!!
        assertEquals(TaskState.CANCELLED, current.state)
        assertEquals(0L, current.confirmedOffset)
        assertEquals("用户取消", current.error)

        // 只有真实完成证据（VERIFIED=true）才把 CANCELLED 收敛为 COMPLETED。
        val completed = store.updateTracked(
            id,
            TaskStateRules.Evidence.VERIFIED_SUCCESS,
        ) {
            it.copy(state = TaskState.COMPLETED, confirmedOffset = it.size)
        }
        assertEquals(TaskState.COMPLETED, completed?.current?.state)
    }

    @Test
    fun oldJsonWithoutNewFieldsStillLoads() {
        val id = UUID.randomUUID().toString()
        dir.resolve("bt-tasks.json").writeText(
            """[{"id":"$id","direction":"RECEIVE","peerId":"peer","peerName":"Phone",""" +
                """"fileName":"book.txt","size":10,"sha256":"${"0".repeat(64)}","state":"INTERRUPTED"}]""",
            Charsets.UTF_8,
        )
        val loaded = TaskStore(context).get(id)
        assertNotNull(loaded)
        assertEquals(0L, loaded!!.finishedAt)
        assertNull(loaded.reasonCode)
        assertNull(loaded.lastAttemptDurationMs)
        assertNull(loaded.totalDurationMs)
    }

    @Test
    fun newFieldsRoundTrip() {
        val store = TaskStore(context)
        val id = UUID.randomUUID().toString()
        store.upsert(
            task(id, TaskState.COMPLETED, error = null).copy(
                finishedAt = 123_456L,
                reasonCode = "LINK_DISCONNECTED",
                lastAttemptDurationMs = 2_000L,
                totalDurationMs = 5_000L,
            ),
        )
        val reloaded = TaskStore(context).get(id)!!
        assertEquals(123_456L, reloaded.finishedAt)
        assertEquals("LINK_DISCONNECTED", reloaded.reasonCode)
        assertEquals(2_000L, reloaded.lastAttemptDurationMs)
        assertEquals(5_000L, reloaded.totalDurationMs)
    }

    private fun task(id: String, state: TaskState, error: String? = null) = TransferTask(
        id = id,
        direction = TaskDirection.SEND,
        peerId = "peer",
        peerName = "Phone",
        fileName = "book.txt",
        size = 100,
        sha256 = "",
        state = state,
        error = error,
    )

    private class TestContext(private val dir: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = dir
    }
}

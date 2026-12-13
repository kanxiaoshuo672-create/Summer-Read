package com.dsh.srbt.transfer

import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.ResumePolicy
import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask
import android.content.Context
import java.io.File
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Durable task registry. Every mutation is written through a temp file + rename so a process
 * kill can never leave a half-written JSON document behind.
 */
class TaskStore(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, "bt-tasks.json")
    private val lock = Any()
    private val tasks = LinkedHashMap<String, TransferTask>()

    val tempDir: File
        get() = File(appContext.filesDir, "bt-tmp").apply { if (!exists()) mkdirs() }

    fun tempFile(taskId: String): File = File(tempDir, "$taskId.part")

    init {
        load()
    }

    fun all(): List<TransferTask> = synchronized(lock) { tasks.values.sortedByDescending { it.updatedAt } }

    fun active(): List<TransferTask> = synchronized(lock) {
        tasks.values.filter { it.state == TaskState.TRANSFERRING || it.state == TaskState.WAITING_ACCEPT ||
            it.state == TaskState.QUEUED || it.state == TaskState.PREPARING }
    }

    fun get(id: String): TransferTask? = synchronized(lock) { tasks[id] }

    fun findReceive(taskId: String): TransferTask? = synchronized(lock) {
        tasks[taskId]?.takeIf { it.direction == TaskDirection.RECEIVE }
    }

    fun upsert(task: TransferTask, persist: Boolean = true) {
        synchronized(lock) {
            tasks[task.id] = task.copy(updatedAt = System.currentTimeMillis())
            if (persist) saveLocked()
        }
    }

    fun update(id: String, block: (TransferTask) -> TransferTask): TransferTask? {
        synchronized(lock) {
            val old = tasks[id] ?: return null
            val next = block(old).copy(updatedAt = System.currentTimeMillis())
            tasks[id] = next
            saveLocked()
            return next
        }
    }

    fun remove(id: String) {
        synchronized(lock) {
            tasks.remove(id)
            tempFile(id).delete()
            saveLocked()
        }
    }

    /** Removes finished history entries only; active/resumable tasks are kept. */
    fun clearFinished() {
        synchronized(lock) {
            val remove = tasks.values.filter { it.state == TaskState.COMPLETED || it.state == TaskState.CANCELLED }
            remove.forEach { tasks.remove(it.id) }
            if (remove.isNotEmpty()) saveLocked()
        }
    }

    fun cleanupOrphans() {
        synchronized(lock) {
            val referenced = tasks.values.mapNotNull { it.localPath }.toSet()
            val cutoff = System.currentTimeMillis() - BtConstants.RESUME_MAX_AGE_MS
            tempDir.listFiles().orEmpty().forEach { temp ->
                if (temp.absolutePath !in referenced && temp.lastModified() < cutoff) temp.delete()
            }
            // Drop receive tasks that can no longer be resumed after the retention window.
            val stale = tasks.values.filter {
                it.direction == TaskDirection.RECEIVE && !it.state.terminal &&
                    it.state != TaskState.TRANSFERRING && it.updatedAt < cutoff
            }
            stale.forEach {
                tasks.remove(it.id)
                tempFile(it.id).delete()
            }
            if (stale.isNotEmpty()) saveLocked()
        }
    }

    private fun load() {
        if (!file.isFile) return
        try {
            val array = JSONArray(file.readText(Charsets.UTF_8))
            for (index in 0 until array.length()) {
                val json = array.optJSONObject(index) ?: continue
                val task = decode(json) ?: continue
                tasks[task.id] = recover(task)
            }
        } catch (_: Exception) {
            // A corrupt registry must not block the app; keep the file for diagnostics.
            runCatching { file.renameTo(File(file.parentFile, "bt-tasks.corrupt.json")) }
        }
    }

    /** Restores invariants after a process death: nothing can still be "transferring". */
    private fun recover(task: TransferTask): TransferTask {
        var next = task
        if (task.direction == TaskDirection.RECEIVE) {
            val temp = task.localPath?.let(::File) ?: tempFile(task.id)
            val length = if (temp.isFile) temp.length() else 0L
            val safe = ResumePolicy.safeOffset(task.confirmedOffset, length, task.size, task.chunkSize)
            if (task.state == TaskState.COMPLETED) return task
            next = task.copy(
                confirmedOffset = safe,
                localPath = temp.absolutePath,
                state = when (task.state) {
                    TaskState.TRANSFERRING, TaskState.WAITING_ACCEPT -> TaskState.INTERRUPTED
                    else -> task.state
                },
                error = if (safe < task.confirmedOffset) "临时文件不完整，已从头恢复" else task.error,
            )
        } else {
            val source = task.localPath?.let(::File)
            next = when {
                task.state == TaskState.PREPARING -> task.copy(state = TaskState.FAILED, error = "应用重启，请重新发送")
                task.state == TaskState.TRANSFERRING || task.state == TaskState.WAITING_ACCEPT ->
                    task.copy(state = TaskState.INTERRUPTED)
                task.state == TaskState.QUEUED && (source == null || !source.isFile) ->
                    task.copy(state = TaskState.FAILED, error = "源文件已不可用")
                else -> task
            }
        }
        return next
    }

    private fun saveLocked() {
        val array = JSONArray()
        tasks.values.forEach { array.put(encode(it)) }
        val temp = File(file.parentFile, file.name + ".tmp")
        try {
            temp.writeText(array.toString(), Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.writeText(array.toString(), Charsets.UTF_8)
                temp.delete()
            }
        } catch (_: Exception) {
            temp.delete()
        }
    }

    private fun encode(task: TransferTask): JSONObject = JSONObject()
        .put("id", task.id)
        .put("direction", task.direction.name)
        .put("peerId", task.peerId)
        .put("peerName", task.peerName)
        .put("fileName", task.fileName)
        .put("size", task.size)
        .put("sha256", task.sha256)
        .put("chunkSize", task.chunkSize)
        .put("mime", task.mime)
        .put("state", task.state.name)
        .put("confirmedOffset", task.confirmedOffset)
        .put("localPath", task.localPath ?: JSONObject.NULL)
        .put("sourceUri", task.sourceUri ?: JSONObject.NULL)
        .put("savedName", task.savedName ?: JSONObject.NULL)
        .put("error", task.error ?: JSONObject.NULL)
        .put("startedAt", task.startedAt)
        .put("createdAt", task.createdAt)
        .put("updatedAt", task.updatedAt)

    private fun nullable(json: JSONObject, name: String): String? =
        if (!json.has(name) || json.isNull(name)) null
        else json.optString(name, "").takeIf { it.isNotEmpty() }

    private fun decode(json: JSONObject): TransferTask? {
        val id = json.optString("id", "")
        if (id.isBlank()) return null
        val direction = runCatching { TaskDirection.valueOf(json.getString("direction")) }.getOrNull() ?: return null
        val state = runCatching { TaskState.valueOf(json.getString("state")) }.getOrNull() ?: TaskState.FAILED
        val name = json.optString("fileName", "")
        if (name.isBlank()) return null
        return TransferTask(
            id = id,
            direction = direction,
            peerId = json.optString("peerId", ""),
            peerName = json.optString("peerName", ""),
            fileName = name,
            size = json.optLong("size", 0L),
            sha256 = json.optString("sha256", ""),
            chunkSize = json.optInt("chunkSize", BtConstants.CHUNK_SIZE).coerceIn(
                BtConstants.MIN_CHUNK_SIZE, BtConstants.MAX_CHUNK_SIZE,
            ),
            mime = json.optString("mime", "application/octet-stream"),
            state = state,
            confirmedOffset = json.optLong("confirmedOffset", 0L),
            localPath = nullable(json, "localPath"),
            sourceUri = nullable(json, "sourceUri"),
            savedName = nullable(json, "savedName"),
            error = nullable(json, "error"),
            startedAt = json.optLong("startedAt", 0L),
            createdAt = json.optLong("createdAt", System.currentTimeMillis()),
            updatedAt = json.optLong("updatedAt", System.currentTimeMillis()),
        )
    }
}

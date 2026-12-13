package com.dsh.watchreader.files

import com.dsh.watchreader.data.BookFiles
import com.dsh.watchreader.diagnostics.AppLog
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Serializes book-file namespace changes shared by SAF import, LAN transfer, and the shelf.
 * Every publish/delete/list is guarded by the same monitor so a name can never be claimed twice.
 */
object BookFileCoordinator {
    private val lock = Any()

    @JvmStatic
    fun publish(temp: File, target: File, overwrite: Boolean): Result = synchronized(lock) {
        publishLocked(temp, target, overwrite)
    }

    private fun publishLocked(temp: File, target: File, overwrite: Boolean): Result {
        if (!temp.isFile) return Result.Failed
        if (!overwrite && target.exists()) return Result.Conflict
        return try {
            // POSIX rename is atomic here: when overwrite is allowed it replaces the target in one step.
            if (temp.renameTo(target)) {
                Result.Saved
            } else if (!overwrite && target.exists()) {
                Result.Conflict
            } else {
                // 蓝牙接收的临时文件在应用内部存储，书库在外部存储；不同挂载点之间
                // renameTo 会返回 EXDEV。改为在同一目录暂存后原子改名，内容不会出现在
                // 目标文件名下直到完整落盘。
                copyIntoPlace(temp, target, overwrite)
            }
        } catch (error: Exception) {
            AppLog.w("BookFiles", "publish failed ${AppLog.errorClass(error)}")
            Result.Failed
        }
    }

    /**
     * 跨文件系统的发布回退：先复制到目标目录的隐藏暂存文件并 fsync，再原子改名。
     * 成功后会删除源临时文件；任何一步失败都只留下可清理的暂存文件，不会留下半本书。
     */
    internal fun copyIntoPlace(temp: File, target: File, overwrite: Boolean): Result {
        if (!overwrite && target.exists()) return Result.Conflict
        val directory = target.parentFile ?: return Result.Failed
        val staging = File(directory, ".publish-${UUID.randomUUID()}.tmp")
        return try {
            if (!directory.isDirectory && !directory.mkdirs()) return Result.Failed
            temp.inputStream().use { input ->
                FileOutputStream(staging).use { output ->
                    input.copyTo(output, 64 * 1024)
                    output.flush()
                    output.fd.sync()
                }
            }
            if (!overwrite && target.exists()) {
                staging.delete()
                return Result.Conflict
            }
            if (!staging.renameTo(target)) {
                staging.delete()
                return Result.Failed
            }
            temp.delete()
            Result.Saved
        } catch (error: Exception) {
            staging.delete()
            AppLog.w("BookFiles", "copy publish failed ${AppLog.errorClass(error)}")
            Result.Failed
        }
    }

    @JvmStatic
    fun publishUnique(temp: File, directory: File, preferred: File, keepBoth: Boolean): Result = synchronized(lock) {
        if (!temp.isFile) return@synchronized Result.Failed
        var target = preferred
        if (preferred.exists()) {
            if (!keepBoth) return@synchronized Result.Conflict
            val dot = preferred.name.lastIndexOf('.')
            val base = if (dot > 0) preferred.name.substring(0, dot) else preferred.name
            val ext = if (dot > 0) preferred.name.substring(dot) else ""
            target = (1..99).asSequence().map { File(directory, "$base-$it$ext") }.firstOrNull { !it.exists() }
                ?: return@synchronized Result.NoName
        }
        publishLocked(temp, target, overwrite = false)
    }

    @JvmStatic
    fun delete(target: File): Boolean = synchronized(lock) { target.isFile && target.delete() }

    @JvmStatic
    fun exists(target: File): Boolean = synchronized(lock) { target.isFile }

    @JvmStatic
    fun size(target: File): Long = synchronized(lock) { if (target.isFile) target.length() else 0L }

    @JvmStatic
    fun list(directory: File): List<File> = synchronized(lock) {
        directory.listFiles().orEmpty().filter { it.isFile }
    }

    enum class Result { Saved, Conflict, NoName, Failed }
}

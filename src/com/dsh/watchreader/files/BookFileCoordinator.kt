package com.dsh.watchreader.files

import com.dsh.watchreader.data.BookFiles
import com.dsh.watchreader.diagnostics.AppLog
import java.io.File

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
            if (temp.renameTo(target)) Result.Saved
            else if (!overwrite && target.exists()) Result.Conflict
            else Result.Failed
        } catch (error: Exception) {
            AppLog.w("BookFiles", "publish failed ${AppLog.errorClass(error)}")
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

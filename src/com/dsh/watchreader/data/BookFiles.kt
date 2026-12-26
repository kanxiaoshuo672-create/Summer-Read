package com.dsh.watchreader.data

import android.content.Context
import com.dsh.watchreader.contracts.BookFileAccess
import com.dsh.watchreader.contracts.BookPublishResult
import com.dsh.watchreader.files.BookFileCoordinator
import java.io.File
import java.util.Locale

internal class BookFiles(private val context: Context) : BookFileAccess {
    fun directory(): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "books").apply {
        if (!exists()) mkdirs()
    }

    fun list(): List<File> = BookFileCoordinator.list(directory()).filter { supports(it.name) }

    fun find(name: String): File? = path(name)?.takeIf { it.isFile }

    private fun path(name: String): File? {
        if (name != File(name).name || !supports(name)) return null
        return File(directory(), name)
    }

    override fun bookDirectory(): File = directory()
    override fun bookFiles(): List<File> = list()
    override fun bookFile(name: String): File? = find(name)
    override fun bookPath(name: String): File? = path(name)

    override fun publish(temp: File, target: File, overwrite: Boolean): BookPublishResult =
        when (BookFileCoordinator.publish(temp, target, overwrite)) {
            BookFileCoordinator.Result.Saved -> BookPublishResult.Saved
            BookFileCoordinator.Result.Conflict -> BookPublishResult.Conflict
            BookFileCoordinator.Result.NoName -> BookPublishResult.NoName
            BookFileCoordinator.Result.Failed -> BookPublishResult.Failed
        }

    override fun publishUnique(
        temp: File,
        directory: File,
        preferred: File,
        keepBoth: Boolean,
    ): BookPublishResult = when (BookFileCoordinator.publishUnique(temp, directory, preferred, keepBoth)) {
        BookFileCoordinator.Result.Saved -> BookPublishResult.Saved
        BookFileCoordinator.Result.Conflict -> BookPublishResult.Conflict
        BookFileCoordinator.Result.NoName -> BookPublishResult.NoName
        BookFileCoordinator.Result.Failed -> BookPublishResult.Failed
    }

    override fun delete(target: File): Boolean = BookFileCoordinator.delete(target)
    override fun exists(target: File): Boolean = BookFileCoordinator.exists(target)
    override fun size(target: File): Long = BookFileCoordinator.size(target)

    companion object {
        fun supports(name: String): Boolean {
            val lower = name.lowercase(Locale.ROOT)
            return lower.endsWith(".txt") || lower.endsWith(".epub")
        }
    }
}

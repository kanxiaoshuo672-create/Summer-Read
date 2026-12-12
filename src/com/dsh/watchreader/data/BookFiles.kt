package com.dsh.watchreader.data

import android.content.Context
import com.dsh.watchreader.backup.BookFileAccess
import java.io.File
import java.util.Locale

internal class BookFiles(private val context: Context) : BookFileAccess {
    fun directory(): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "books").apply {
        if (!exists()) mkdirs()
    }

    fun list(): List<File> = BookFileCoordinator.list(directory()).filter { supports(it.name) }

    fun find(name: String): File? {
        if (name != File(name).name || !supports(name)) return null
        return File(directory(), name).takeIf { it.isFile }
    }

    override fun bookDirectory(): File = directory()
    override fun bookFiles(): List<File> = list()
    override fun bookFile(name: String): File? = find(name)

    companion object {
        fun supports(name: String): Boolean {
            val lower = name.lowercase(Locale.ROOT)
            return lower.endsWith(".txt") || lower.endsWith(".epub")
        }
    }
}

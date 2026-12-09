package com.dsh.watchreader.data

import android.content.Context
import java.io.File
import java.util.Locale

internal class BookFiles(private val context: Context) {
    fun directory(): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "books").apply {
        if (!exists()) mkdirs()
    }

    fun list(): List<File> = BookFileCoordinator.list(directory()).filter { supports(it.name) }

    fun find(name: String): File? {
        if (name != File(name).name || !supports(name)) return null
        return File(directory(), name).takeIf { it.isFile }
    }

    companion object {
        fun supports(name: String): Boolean {
            val lower = name.lowercase(Locale.ROOT)
            return lower.endsWith(".txt") || lower.endsWith(".epub")
        }
    }
}

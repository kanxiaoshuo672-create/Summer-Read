package com.dsh.watchreader

import android.content.ContentResolver
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream

/** 分享 / 打开意图的导入：只接受 TXT 与 EPUB，先写临时文件再改名。 */
object Importer {
    fun fromIntent(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val action = intent.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE && action != Intent.ACTION_VIEW) {
            return emptyList()
        }
        val unique = LinkedHashSet<Uri>()
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) clip.getItemAt(i)?.uri?.let(unique::add)
        }
        @Suppress("DEPRECATION")
        (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let(unique::add)
        intent.data?.let(unique::add)
        return unique.filter { it.scheme == ContentResolver.SCHEME_CONTENT || it.scheme == "file" }
    }

    fun copy(resolver: ContentResolver, uri: Uri, dir: File): File? {
        val name = displayName(resolver, uri) ?: return null
        val lower = name.lowercase()
        val limit = when {
            lower.endsWith(".txt") -> Limits.TXT_BYTES
            lower.endsWith(".epub") -> Limits.SAF_BYTES
            else -> return null
        }
        val safe = name.replace('/', '_').replace('\u0000', '_')
        val target = File(dir, safe)
        val temp = File(dir, ".incoming-$safe")
        val input = resolver.openInputStream(uri) ?: return null
        try {
            var total = 0L
            FileOutputStream(temp).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > limit) throw IllegalStateException("文件超过上限")
                    output.write(buffer, 0, read)
                }
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            return target
        } finally {
            runCatching { input.close() }
            temp.delete()
        }
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        var cursor: Cursor? = null
        return try {
            cursor = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null && cursor.moveToFirst()) cursor.getString(0) else uri.lastPathSegment
        } catch (e: Exception) {
            uri.lastPathSegment
        } finally {
            cursor?.close()
        }
    }
}

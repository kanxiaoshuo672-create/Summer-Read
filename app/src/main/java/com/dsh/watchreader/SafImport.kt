package com.dsh.watchreader

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/** 从 SAF 文档树或多选结果导入书目；只接受 TXT / EPUB。 */
object SafImport {
    data class Doc(val uri: Uri, val name: String, val size: Long)

    fun fromUris(resolver: ContentResolver, uris: List<Uri>): List<Doc> =
        uris.mapNotNull { uri ->
            val name = displayName(resolver, uri) ?: return@mapNotNull null
            Doc(uri, name, sizeOf(resolver, uri))
        }

    fun fromTree(resolver: ContentResolver, tree: Uri): List<Doc> {
        val out = ArrayList<Doc>()
        val rootId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return out
        walk(resolver, tree, rootId, "", 0, out)
        return out
    }

    private fun walk(resolver: ContentResolver, tree: Uri, parentId: String, prefix: String, depth: Int, out: MutableList<Doc>) {
        if (depth > Limits.MAX_IMPORT_DEPTH || out.size >= Limits.MAX_IMPORT_FILES) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        runCatching {
            resolver.query(children, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext() && out.size < Limits.MAX_IMPORT_FILES) {
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2).orEmpty()
                    val size = if (cursor.isNull(3)) 0L else cursor.getLong(3)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walk(resolver, tree, id, "$prefix$name/", depth + 1, out)
                    } else {
                        val lower = name.lowercase(Locale.ROOT)
                        if (!lower.endsWith(".txt") && !lower.endsWith(".epub")) continue
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        out.add(Doc(uri, name, size))
                    }
                }
            }
        }
    }

    /** 返回成功写入的本书数量；失败项跳过。 */
    fun copyAll(
        resolver: ContentResolver,
        dir: File,
        docs: List<Doc>,
        onProgress: (done: Int) -> Unit = {},
    ): Int {
        val limited = docs.take(Limits.MAX_IMPORT_FILES)
        var saved = 0
        limited.forEachIndexed { index, doc ->
            if (copyOne(resolver, dir, doc)) saved++
            onProgress(index + 1)
        }
        return saved
    }

    private fun copyOne(resolver: ContentResolver, dir: File, doc: Doc): Boolean {
        val name = cleanName(doc.name) ?: return false
        val limit = Limits.bookBytesFor(name, Limits.SAF_BYTES)
        if (doc.size > limit) return false
        val target = uniqueFile(dir, name) ?: return false
        val temp = File.createTempFile(".import-", ".tmp", dir)
        return try {
            val input = resolver.openInputStream(doc.uri) ?: return false
            var total = 0L
            input.use { it ->
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = it.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > limit) return false
                        output.write(buffer, 0, read)
                    }
                }
            }
            temp.renameTo(target)
        } catch (e: Exception) {
            false
        } finally {
            temp.delete()
        }
    }

    private fun uniqueFile(dir: File, name: String): File? {
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        val first = File(dir, name)
        if (!first.exists()) return first
        for (n in 1..99) {
            val candidate = File(dir, "$base-$n$ext")
            if (!candidate.exists()) return candidate
        }
        return null
    }

    private fun cleanName(raw: String): String? {
        var name = raw.replace('\\', '/')
        val slash = name.lastIndexOf('/')
        if (slash >= 0) name = name.substring(slash + 1)
        val cleaned = name.map { if (it < ' ' || it == '\u0000') '_' else it }.joinToString("").trim()
        if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return null
        val lower = cleaned.lowercase(Locale.ROOT)
        if (!lower.endsWith(".txt") && !lower.endsWith(".epub")) return null
        return cleaned
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else uri.lastPathSegment
            }
        }.getOrNull()
    }

    private fun sizeOf(resolver: ContentResolver, uri: Uri): Long = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else 0L
        } ?: 0L
    }.getOrDefault(0L)
}

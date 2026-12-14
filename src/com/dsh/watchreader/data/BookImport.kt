package com.dsh.watchreader.data

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.files.BookFileCoordinator
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.Normalizer
import kotlinx.coroutines.CancellationException

internal class BookImport(context: Context, private val files: BookFiles) {
    private val contentResolver = context.contentResolver

    data class Result(val saved: Int, val total: Int, val oversize: Int)

    inner class Session {
        @Volatile var cancelled = false
            private set
        var saved = 0
        var skippedForSize = 0

        fun cancel(): Int = synchronized(this) {
            cancelled = true
            saved
        }

        suspend fun run(tree: Uri?, uris: List<Uri>, progress: suspend (Int, Int, String) -> Unit,
                        keepBoth: suspend (String) -> Boolean): Result {
            val items = mutableListOf<ImportItem>()
            if (tree != null) {
                collectTree(this, tree, DocumentsContract.getTreeDocumentId(tree), 0, items)
            } else {
                for (uri in uris) {
                    if (cancelled) break
                    val item = queryItem(uri)
                    if (item != null && BookFiles.supports(item.name)) items.add(item)
                }
            }
            for ((index, item) in items.withIndex()) {
                if (cancelled) break
                progress(index, items.size, item.name)
                copyOne(this, item, keepBoth)
            }
            return Result(saved, items.size, skippedForSize)
        }
    }

    private fun collectTree(batch: Session, tree: Uri, parentId: String, depth: Int, out: MutableList<ImportItem>) {
        if (batch.cancelled || depth > Limits.MAX_IMPORT_DEPTH || out.size >= Limits.MAX_IMPORT_FILES) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        var cursor: Cursor? = null
        try {
            cursor = contentResolver.query(children, arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            ), null, null, null)
            while (!batch.cancelled && cursor != null && cursor.moveToNext() && out.size < Limits.MAX_IMPORT_FILES) {
                val id = cursor.getString(0) ?: continue
                val name = cursor.getString(1)
                val mime = cursor.getString(2)
                val size = cursor.getLong(3)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    collectTree(batch, tree, id, depth + 1, out)
                } else if (name != null && BookFiles.supports(name)) {
                    out.add(ImportItem(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, size))
                }
            }
        } catch (error: Exception) {
            AppLog.d("BookFiles", "import tree scan failed ${AppLog.errorClass(error)}")
        } finally {
            cursor?.close()
        }
    }

    private fun queryItem(uri: Uri): ImportItem? {
        if (uri.scheme == "file") {
            return try {
                // Legacy file managers may send file://. Avoid exposing app-private files to exported intents.
                val path = uri.path ?: return null
                if (!uri.authority.isNullOrEmpty()) return null
                val file = File(path).canonicalFile
                val shared = Environment.getExternalStorageDirectory().canonicalPath + File.separator
                if (!file.path.startsWith(shared) || !file.isFile || !file.canRead()) return null
                ImportItem(Uri.fromFile(file), file.name, file.length())
            } catch (_: IOException) {
                null
            } catch (_: RuntimeException) {
                null
            }
        }
        if (uri.scheme != "content") return null
        var name: String? = null
        var size = -1L
        var cursor: Cursor? = null
        try {
            cursor = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            if (cursor != null && cursor.moveToFirst()) {
                name = cursor.getString(0)
                size = cursor.getLong(1)
            }
        } catch (error: Exception) {
            AppLog.d("BookFiles", "import metadata unavailable ${AppLog.errorClass(error)}")
        } finally {
            cursor?.close()
        }
        return (name ?: uri.lastPathSegment)?.let { ImportItem(uri, it, size) }
    }

    private suspend fun copyOne(batch: Session, item: ImportItem, askKeepBoth: suspend (String) -> Boolean) {
        val name = cleanName(item.name) ?: return
        val limit = Limits.bookBytesFor(name, Limits.SAF_BYTES)
        if (!BookFiles.supports(name)) return
        if (item.size > limit) {
            batch.skippedForSize++
            return
        }
        val dir = files.directory()
        val original = File(dir, name)
        var keepBoth = false
        if (original.exists()) {
            keepBoth = askKeepBoth(name)
            if (!keepBoth) return
        }
        var tempToClean: File? = null
        try {
            if (batch.cancelled) return
            val temp = File.createTempFile(".import-", ".tmp", dir)
            tempToClean = temp
            contentResolver.openInputStream(item.uri).use { input ->
                FileOutputStream(temp).use { output ->
                    if (input == null) return
                    var total = 0L
                    val buffer = ByteArray(32768)
                    while (!batch.cancelled) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        total += count
                        if (total > limit) {
                            batch.skippedForSize++
                            return
                        }
                        output.write(buffer, 0, count)
                    }
                }
            }
            while (!batch.cancelled) {
                if (batch.cancelled) return
                when (BookFileCoordinator.publishUnique(temp, dir, original, keepBoth)) {
                    BookFileCoordinator.Result.Saved -> {
                        batch.saved++
                        return
                    }
                    BookFileCoordinator.Result.NoName, BookFileCoordinator.Result.Failed -> return
                    BookFileCoordinator.Result.Conflict -> {
                        keepBoth = askKeepBoth(name)
                        if (!keepBoth) return
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            // An unreadable item counts as skipped. Continue with the rest of the batch.
            AppLog.d("BookFiles", "import read failed ${AppLog.errorClass(error)}")
        } catch (error: RuntimeException) {
            AppLog.d("BookFiles", "import runtime failed ${AppLog.errorClass(error)}")
        } finally {
            tempToClean?.delete()
        }
    }

    private class ImportItem(val uri: Uri, val name: String, val size: Long)

    private fun cleanName(raw: String): String? {
        val leaf = raw.replace('\\', '/').substringAfterLast('/')
        val name = Normalizer.normalize(
            buildString {
                for (ch in leaf) {
                    if (ch == '\r' || ch == '\n' || ch == '\t' || ch == '\u0000') continue
                    append(if (ch < ' ') '_' else ch)
                }
            },
            Normalizer.Form.NFC,
        ).trim { it <= ' ' }
        return name.takeUnless { it.isEmpty() || it == "." || it == ".." }
    }

}

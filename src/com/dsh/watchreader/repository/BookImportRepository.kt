package com.dsh.watchreader.repository

import android.content.Context
import android.net.Uri
import com.dsh.watchreader.data.BookFiles
import com.dsh.watchreader.data.BookImport

/** 导入仓储：把导入会话适配为可取消的批任务，文件发布仍由文件协调器串行化。 */
internal class BookImportRepository(
    private val app: Context,
    private val files: BookFiles,
) : BookImportStore {
    override fun newImport(): BookImportStore.ImportBatch {
        val session = BookImport(app, files).Session()
        return object : BookImportStore.ImportBatch {
            override fun cancel() = session.cancel()
            override suspend fun run(
                tree: Uri?, uris: List<Uri>, progress: suspend (Int, Int, String) -> Unit,
                keepBoth: suspend (String) -> Boolean,
            ) = session.run(tree, uris, progress, keepBoth).let {
                ImportResult(it.saved, it.total, it.oversize)
            }
        }
    }
}

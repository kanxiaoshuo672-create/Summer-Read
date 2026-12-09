package com.dsh.watchreader.imports

import android.content.Intent
import android.net.Uri
import android.os.Parcelable
import android.widget.Toast
import com.dsh.watchreader.ImportView
import com.dsh.watchreader.Limits
import com.dsh.watchreader.MainActivity
import com.dsh.watchreader.TransferHubView
import com.dsh.watchreader.navigation.AppNavigator

/**
 * 外部分享/打开 Intent 与系统文件选择器的唯一处理入口。
 *
 * 只负责“把 URI 交给 ImportView”；真正复制、重名和大小校验仍在
 * BookImport/ImportViewModel。消费标记由这里持有，Activity 只负责转发回调。
 */
internal class ImportIntentHandler(
    private val activity: MainActivity,
    private val navigator: AppNavigator,
) {
    var consumed: Boolean = false

    fun restoreConsumed(value: Boolean) {
        consumed = value
    }

    /** 返回 true 表示本次 Intent 已被导入流程消费。 */
    fun consume(): Boolean {
        if (consumed) return false
        val intent = activity.intent ?: return false
        when (intent.action) {
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_VIEW -> Unit
            else -> return false
        }
        consumed = true
        val uris = importUris(intent)
        if (uris.isEmpty()) {
            navigator.showLibrary()
            message("没有可读取的书籍文件，请在文件管理器中选择 TXT / EPUB 后分享")
        } else {
            startImport(null, uris)
        }
        return true
    }

    fun resetConsumed() {
        consumed = false
    }

    fun onNewIntent() {
        resetConsumed()
        consume()
    }

    fun pickFolder() {
        try {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            activity.startActivityForResult(picker, REQ_IMPORT_TREE)
        } catch (_: Exception) {
            message("当前手表没有文件夹选择器，请用传书导入")
        }
    }

    fun pickFiles() {
        try {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .putExtra(
                    Intent.EXTRA_MIME_TYPES,
                    arrayOf("text/plain", "application/epub+zip", "application/octet-stream"),
                )
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            activity.startActivityForResult(picker, REQ_IMPORT_FILES)
        } catch (_: Exception) {
            message("当前手表没有文件选择器，请用传书导入")
        }
    }

    fun pickOtherFiles() {
        try {
            // Some file managers label EPUB as zip/octet-stream. Validate filenames after picking.
            val picker = Intent(Intent.ACTION_GET_CONTENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            activity.startActivityForResult(
                Intent.createChooser(picker, "选择文件管理器（支持多选）"),
                REQ_IMPORT_FILES,
            )
        } catch (_: Exception) {
            message("没有可用的文件管理器，可在其他文件管理器中多选后分享给 Summer Read")
        }
    }

    /** 返回 true 表示该 requestCode 属于导入流程。 */
    fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent): Boolean {
        when (requestCode) {
            REQ_IMPORT_TREE -> {
                if (resultCode == android.app.Activity.RESULT_OK) data.data?.let { startImport(it, emptyList()) }
                return true
            }
            REQ_IMPORT_FILES -> {
                if (resultCode == android.app.Activity.RESULT_OK) {
                    val uris = importUris(data)
                    if (uris.isNotEmpty()) startImport(null, uris)
                }
                return true
            }
        }
        return false
    }

    fun cancelImport() {
        (activity.screen as? ImportView)?.cancelImport()
    }

    fun message(text: String) {
        activity.runOnUiThread {
            val view = activity.screen as? ImportView
            if (view != null) view.onMessage(text)
            else Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
        }
    }

    private fun startImport(tree: Uri?, uris: List<Uri>) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (activity.screen !is ImportView) {
            navigator.setScreen(ImportView(activity, TransferHubView(activity)))
        }
        navigator.closeReading()
        (activity.screen as ImportView).startImport(tree, uris)
    }

    companion object {
        const val REQ_IMPORT_TREE = 1201
        const val REQ_IMPORT_FILES = 1202

        /** 合并 provider 的多种返回方式，不重复导入同一 URI；只接受本地 scheme。 */
        fun importUris(data: Intent): List<Uri> {
            val unique = LinkedHashSet<Uri>()
            try {
                val clip = data.clipData
                if (clip != null) {
                    for (i in 0 until clip.itemCount) addImportUri(unique, clip.getItemAt(i).uri)
                }
                val stream = data.getParcelableExtra<Parcelable>(Intent.EXTRA_STREAM)
                if (stream is Uri) addImportUri(unique, stream)
            } catch (_: RuntimeException) {
            }
            try {
                val streams: List<*>? = data.getParcelableArrayListExtra<Parcelable>(Intent.EXTRA_STREAM)
                if (streams != null) {
                    for (stream in streams) {
                        if (stream is Uri) addImportUri(unique, stream)
                    }
                }
            } catch (_: RuntimeException) {
            }
            addImportUri(unique, data.data)
            return unique.toList()
        }

        private fun addImportUri(out: MutableSet<Uri>, uri: Uri?) {
            if (uri == null || out.size >= Limits.MAX_IMPORT_FILES) return
            val scheme = uri.scheme
            if ("content".equals(scheme, ignoreCase = true) || "file".equals(scheme, ignoreCase = true)) {
                out.add(uri.normalizeScheme())
            }
        }
    }
}

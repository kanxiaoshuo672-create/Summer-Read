package com.dsh.watchreader.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri

/**
 * 备份文件选择与结果分发的 Activity 适配器。
 *
 * 页面和 ViewModel 只处理已选中的 URI，不直接拼 SAF Intent、不重复判断请求码。
 * 文件选择器缺失时按原行为回退：备份到下载目录，或提示改用手机传书页。
 */
internal class BackupDocumentPicker(
    private val activity: Activity,
    private val showBackup: () -> Unit,
    private val exportSelected: (Uri) -> Unit,
    private val restoreSelected: (Uri) -> Unit,
    private val restoreLegacyStats: (Uri) -> Unit,
    private val showMessage: (String) -> Unit,
) {
    fun pickBackupDestination(suggestedName: String, fallbackDownload: () -> Unit) {
        try {
            val picker = Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, suggestedName)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            @Suppress("DEPRECATION")
            activity.startActivityForResult(picker, REQUEST_CREATE)
        } catch (_: Exception) {
            showMessage("当前手表没有文件选择器，改为保存到下载目录")
            fallbackDownload()
        }
    }

    /** 恢复：选择 ZIP 或旧版 JSON。 */
    fun pickBackupFile() {
        pickOpen(
            mimeTypes = arrayOf("application/zip", "application/json", "application/octet-stream", "text/plain"),
            requestCode = REQUEST_OPEN,
            failure = "当前手表没有文件选择器，请用手机传书页恢复",
        )
    }

    fun pickLegacyStatsFile() {
        pickOpen(
            mimeTypes = arrayOf(
                "application/json", "text/json", "text/plain", "application/octet-stream",
            ),
            requestCode = REQUEST_LEGACY_STATS,
            failure = "当前手表没有文件选择器，请用手机传书页恢复",
        )
    }

    private fun pickOpen(mimeTypes: Array<String>, requestCode: Int, failure: String) {
        try {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            @Suppress("DEPRECATION")
            activity.startActivityForResult(picker, requestCode)
        } catch (_: Exception) {
            showMessage(failure)
        }
    }

    /** @return true 表示本次结果由备份文件选择处理。 */
    fun handleResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (resultCode != Activity.RESULT_OK || data == null) return false
        val uri = data.data ?: return false
        return when (requestCode) {
            REQUEST_CREATE -> {
                showBackup()
                exportSelected(uri)
                true
            }
            REQUEST_OPEN -> {
                showBackup()
                restoreSelected(uri)
                true
            }
            REQUEST_LEGACY_STATS -> {
                showBackup()
                restoreLegacyStats(uri)
                true
            }
            else -> false
        }
    }

    private companion object {
        const val REQUEST_LEGACY_STATS = 1203
        const val REQUEST_CREATE = 1206
        const val REQUEST_OPEN = 1207
    }
}

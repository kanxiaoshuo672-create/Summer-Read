package com.dsh.link

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Android 16+（API 36+）实时活动 / ColorOS 流体云的能力检测与授权入口。
 *
 * 使用系统公开的 promoted ongoing notification 接口，不依赖 OPPO 私有 SDK。
 * 用户需要在系统“流体云 / 实时更新”设置中允许本应用；没有授权时只显示普通
 * 常驻进度通知，不影响传输本身。
 */
internal object LinkLiveUpdates {
    const val MIN_API = 36

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= MIN_API

    fun canPromote(context: Context): Boolean {
        if (!isSupported()) return false
        return runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.canPostPromotedNotifications() == true
        }.getOrDefault(false)
    }

    fun statusText(context: Context): String = when {
        !isSupported() -> "当前系统不支持实时活动 / 流体云"
        canPromote(context) -> "已允许在流体云 / 锁屏显示传输进度"
        else -> "尚未允许在流体云 / 锁屏显示传输进度"
    }

    /** 打开系统提升通知授权页；非系统页失败时逐级回退到应用通知设置。 */
    fun openPromotionSettings(context: Context) {
        if (isSupported()) {
            val standard = Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
            if (start(context, standard)) return
        }
        // ColorOS / OxygenOS / realme UI 的旧版或兼容入口，失败不影响回退。
        val oem = listOf(
            Intent("com.oplus.settings.action.LIVE_ALERTS_SETTINGS").apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            },
            Intent("com.coloros.settings.action.LIVE_ALERTS_SETTINGS"),
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            },
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            },
        )
        oem.forEach { if (start(context, it)) return }
    }

    private fun start(context: Context, intent: Intent): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}

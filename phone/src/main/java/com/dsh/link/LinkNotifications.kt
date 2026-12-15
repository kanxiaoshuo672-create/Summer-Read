package com.dsh.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TextMessage
import com.dsh.srbt.model.TransferTask

internal object LinkNotifications {
    const val CHANNEL_SERVICE = "link_service"
    const val CHANNEL_OFFERS = "link_offers"
    const val CHANNEL_MESSAGES = "link_messages"
    const val ONGOING_ID = 7201
    const val OFFER_ID = 7202
    const val MESSAGE_ID = 7203

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "蓝牙传输", NotificationManager.IMPORTANCE_LOW).apply {
                description = "等待连接与传输进度"
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_OFFERS, "接收文件确认", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "手表请求发送小说时提醒"
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, "蓝牙消息", NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    fun ongoing(context: Context, title: String, text: String): Notification {
        ensureChannels(context)
        return Notification.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp(context))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "停止接收",
                    PendingIntent.getBroadcast(
                        context,
                        7200,
                        Intent(context, LinkActionReceiver::class.java).setAction(LinkActionReceiver.ACTION_STOP),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                ).build(),
            )
            .build()
    }

    fun offer(context: Context, task: TransferTask): Notification {
        ensureChannels(context)
        val accept = PendingIntent.getBroadcast(
            context,
            requestCode(task.id, 1),
            Intent(context, LinkActionReceiver::class.java)
                .setAction(LinkActionReceiver.ACTION_ACCEPT)
                .putExtra(LinkActionReceiver.EXTRA_TASK, task.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val reject = PendingIntent.getBroadcast(
            context,
            requestCode(task.id, 2),
            Intent(context, LinkActionReceiver::class.java)
                .setAction(LinkActionReceiver.ACTION_REJECT)
                .putExtra(LinkActionReceiver.EXTRA_TASK, task.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val backup = BtUtil.isBackupArchive(task.fileName)
        return Notification.Builder(context, CHANNEL_OFFERS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (backup) "接收 Summer Read 备份" else "接收《${task.fileName}》")
            .setContentText(
                "${BtUtil.formatBytes(task.size)} · 来自 ${task.peerName.ifBlank { "手表" }}" +
                    if (backup) " · 含阅读时长" else "",
            )
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .setTimeoutAfter(60_000L)
            .addAction(Notification.Action.Builder(null, "接收", accept).build())
            .addAction(Notification.Action.Builder(null, "拒绝", reject).build())
            .build()
    }

    fun message(context: Context, message: TextMessage, from: String): Notification {
        ensureChannels(context)
        return Notification.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("来自 $from")
            .setContentText(message.text)
            .setStyle(Notification.BigTextStyle().bigText(message.text))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .build()
    }

    fun cancelOffer(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(OFFER_ID)
    }

    fun cancelOngoing(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ONGOING_ID)
    }

    fun activeSummary(tasks: List<TransferTask>): String {
        val active = tasks.firstOrNull {
            it.state == TaskState.TRANSFERRING || it.state == TaskState.WAITING_ACCEPT
        } ?: return ""
        val percent = (active.progress * 100).toInt()
        return "正在${if (active.peerName.isBlank()) "传输" else "与 ${active.peerName} 传输"}：" +
            "${active.fileName} $percent%"
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        7204,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun requestCode(id: String, salt: Int): Int = (id.hashCode() * 31 + salt) and 0x7fffffff
}

package com.dsh.watchreader.bt

import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.model.TextMessage
import com.dsh.srbt.model.TransferTask
import com.dsh.srbt.model.TaskState
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.dsh.watchreader.MainActivity

/** Notification channels and builders for the watch side. */
internal object BtNotifications {
    const val CHANNEL_SERVICE = "srbt_service"
    const val CHANNEL_OFFERS = "srbt_offers"
    const val CHANNEL_MESSAGES = "srbt_messages"
    const val ONGOING_ID = 7101
    const val OFFER_ID = 7102
    const val MESSAGE_ID = 7103

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_SERVICE, "蓝牙传输服务", NotificationManager.IMPORTANCE_LOW).apply {
                description = "等待连接和传输进度"
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_OFFERS, "接收文件确认", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "手机请求发送书籍时提醒"
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_MESSAGES, "蓝牙消息", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "手机与手表之间的文本消息"
            },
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
                        7100,
                        Intent(context, BtActionReceiver::class.java).setAction(BtActionReceiver.ACTION_STOP),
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
            Intent(context, BtActionReceiver::class.java)
                .setAction(BtActionReceiver.ACTION_ACCEPT)
                .putExtra(BtActionReceiver.EXTRA_TASK, task.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val reject = PendingIntent.getBroadcast(
            context,
            requestCode(task.id, 2),
            Intent(context, BtActionReceiver::class.java)
                .setAction(BtActionReceiver.ACTION_REJECT)
                .putExtra(BtActionReceiver.EXTRA_TASK, task.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(context, CHANNEL_OFFERS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("接收《${task.fileName}》")
            .setContentText("${BtUtil.formatBytes(task.size)} · 来自 ${task.peerName.ifBlank { "手机" }}")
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
        }
        if (active == null) return ""
        val percent = (active.progress * 100).toInt()
        val direction = if (active.peerName.isBlank()) "传输" else "与 ${active.peerName} 传输"
        return "$direction：${active.fileName} $percent%"
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        7104,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun requestCode(id: String, salt: Int): Int = (id.hashCode() * 31 + salt) and 0x7fffffff
}

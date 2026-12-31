package com.dsh.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.model.TaskDirection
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

    /** 进度条颜色，避免依赖 Compose 主题实现通知样式。 */
    private const val PROGRESS_COLOR = 0xFF2E9E7E.toInt()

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

    /**
     * 前台服务常驻通知。Android 16+ 且存在进行中的任务时会请求提升为实时活动，
     * ColorOS 16+ 将其显示为流体云；没有提升权限或旧系统会自动降级为普通进度通知。
     */
    fun ongoing(
        context: Context,
        title: String,
        text: String,
        tasks: List<TransferTask> = emptyList(),
    ): Notification {
        ensureChannels(context)
        val live = liveTask(tasks)
        val percent = live?.let(::progressPercent) ?: 0
        val builder = Notification.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp(context))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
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
        if (Build.VERSION.SDK_INT >= 36) {
            if (live != null) {
                builder.setStyle(
                    Notification.ProgressStyle()
                        .setStyledByProgress(false)
                        .setProgress(percent)
                        .setProgressSegments(
                            listOf(
                                Notification.ProgressStyle.Segment(100).setColor(PROGRESS_COLOR),
                            ),
                        ),
                )
                builder.setShortCriticalText(shortText(live, percent))
                builder.setCategory(Notification.CATEGORY_PROGRESS)
                // 没有系统提升权限时仍保留普通进度通知，不强行请求提升。
                builder.setRequestPromotedOngoing(LinkLiveUpdates.canPromote(context))
            } else {
                // 没有活动任务时主动退出提升态，避免流体云残留旧进度。
                builder.setRequestPromotedOngoing(false)
            }
        } else if (live != null) {
            builder.setProgress(100, percent, false)
        }
        return builder.build()
    }

    private fun liveTask(tasks: List<TransferTask>): TransferTask? =
        tasks.firstOrNull { it.state == TaskState.TRANSFERRING }
            ?: tasks.firstOrNull { it.state == TaskState.WAITING_ACCEPT }
            ?: tasks.firstOrNull { it.state == TaskState.PAUSED }

    private fun progressPercent(task: TransferTask): Int =
        if (task.size <= 0L) 0 else ((task.confirmedOffset * 100L) / task.size).toInt().coerceIn(0, 100)

    private fun shortText(task: TransferTask, percent: Int): String = when (task.state) {
        TaskState.WAITING_ACCEPT -> "等待确认"
        TaskState.PAUSED -> "已暂停"
        TaskState.TRANSFERRING -> "$percent%"
        else -> "传输中"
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
        val active = liveTask(tasks) ?: return ""
        val percent = progressPercent(active)
        val verb = when (active.state) {
            TaskState.TRANSFERRING ->
                if (active.direction == TaskDirection.SEND) "正在发送" else "正在接收"
            TaskState.WAITING_ACCEPT -> "等待确认"
            TaskState.PAUSED -> "已暂停"
            else -> "准备中"
        }
        return "$verb：${active.fileName} $percent%"
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        7204,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun requestCode(id: String, salt: Int): Int = (id.hashCode() * 31 + salt) and 0x7fffffff
}

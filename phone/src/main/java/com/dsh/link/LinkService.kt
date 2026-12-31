package com.dsh.link

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.dsh.srbt.BtEngine
import com.dsh.srbt.model.BtPeer
import com.dsh.srbt.link.ConnectionPhase
import com.dsh.srbt.model.TextMessage
import com.dsh.srbt.model.TransferTask
import android.util.Log

/** Foreground host for BtEngine so transfers survive the phone UI leaving the foreground. */
class LinkService : Service() {
    private lateinit var engine: BtEngine
    private var started = false
    private var lastNotificationAt = 0L

    private val listener = object : BtEngine.Listener {
        override fun onStateChanged(state: BtEngine.EngineState) = updateOngoing()

        override fun onTasksChanged(tasks: List<TransferTask>) {
            val now = System.currentTimeMillis()
            if (now - lastNotificationAt < 700L) return
            lastNotificationAt = now
            updateOngoing(tasks)
        }

        override fun onOffer(task: TransferTask) {
            notify(LinkNotifications.OFFER_ID, LinkNotifications.offer(this@LinkService, task))
        }

        override fun onTextMessage(message: TextMessage, from: BtPeer?) {
            notify(
                LinkNotifications.MESSAGE_ID,
                LinkNotifications.message(this@LinkService, message, from?.name ?: "手表"),
            )
        }

        override fun onNotice(message: String) {
            Log.d("LinkService", message)
        }
    }

    override fun onCreate() {
        super.onCreate()
        LinkNotifications.ensureChannels(this)
        engine = BtEngine.get(this)
        engine.addListener(listener)
        if (engine.wantsListening() && !engine.snapshot().listening) engine.startListening()
        startForegroundSafely()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) startForegroundSafely()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        engine.removeListener(listener)
        LinkNotifications.cancelOngoing(this)
        started = false
        super.onDestroy()
    }

    private fun startForegroundSafely() {
        if (started) return
        try {
            val tasks = engine.tasks()
            val notification = LinkNotifications.ongoing(this, "Summer Link", statusText(tasks), tasks)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    LinkNotifications.ONGOING_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            } else {
                startForeground(LinkNotifications.ONGOING_ID, notification)
            }
            started = true
        } catch (error: Exception) {
            Log.w("LinkService", "foreground start failed", error)
            stopSelf()
        }
    }

    private fun updateOngoing(tasks: List<TransferTask> = engine.tasks()) {
        if (!started) return
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(
                LinkNotifications.ONGOING_ID,
                LinkNotifications.ongoing(this, "Summer Link", statusText(tasks), tasks),
            )
        }
    }

    private fun statusText(tasks: List<TransferTask>): String {
        val active = LinkNotifications.activeSummary(tasks)
        if (active.isNotEmpty()) return active
        val state = engine.snapshot()
        if (state.phase == ConnectionPhase.CONNECTED) {
            val channel = state.channel
            return if (channel.isNullOrBlank()) "已连接 ${state.peer?.name ?: "手表"}"
            else "已连接 ${state.peer?.name ?: "手表"}（$channel）"
        }
        return if (state.listening) "等待手表连接" else "蓝牙传输已暂停"
    }

    private fun notify(id: Int, notification: android.app.Notification) {
        runCatching { getSystemService(NotificationManager::class.java)?.notify(id, notification) }
    }

    companion object {
        const val ACTION_STOP = "com.dsh.link.STOP_FROM_NOTIFICATION"

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, LinkService::class.java))
            } catch (error: Exception) {
                Log.w("LinkService", "start failed", error)
            }
        }

        fun stop(context: Context) {
            LinkNotifications.cancelOngoing(context)
            runCatching { context.stopService(Intent(context, LinkService::class.java)) }
        }
    }
}

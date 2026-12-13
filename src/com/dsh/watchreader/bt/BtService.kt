package com.dsh.watchreader.bt

import com.dsh.srbt.link.ConnectionPhase
import com.dsh.srbt.model.TextMessage
import com.dsh.srbt.model.TransferTask
import com.dsh.srbt.model.BtPeer
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.dsh.srbt.BtEngine
import com.dsh.watchreader.app.SummerReadApp
import com.dsh.watchreader.diagnostics.AppLog

/**
 * Keeps the BLE L2CAP server and an in-flight transfer alive when the reading UI is not visible.
 * The service owns no protocol state; it only hosts [BtEngine] and its notification.
 */
class BtService : Service() {
    private lateinit var engine: BtEngine
    private var started = false
    private var lastNotificationAt = 0L

    private val listener = object : BtEngine.Listener {
        override fun onStateChanged(state: BtEngine.EngineState) {
            updateOngoing()
        }

        override fun onTasksChanged(tasks: List<TransferTask>) {
            val now = System.currentTimeMillis()
            if (now - lastNotificationAt < 700L) return
            lastNotificationAt = now
            updateOngoing(tasks)
        }

        override fun onOffer(task: TransferTask) {
            notify(BtNotifications.OFFER_ID, BtNotifications.offer(this@BtService, task))
        }

        override fun onTextMessage(message: TextMessage, from: BtPeer?) {
            notify(
                BtNotifications.MESSAGE_ID,
                BtNotifications.message(this@BtService, message, from?.name ?: "手机"),
            )
        }

        override fun onNotice(message: String) {
            AppLog.d("BtService", message)
        }
    }

    override fun onCreate() {
        super.onCreate()
        BtNotifications.ensureChannels(this)
        engine = BtEngine.get(this)
        engine.setReceiveSizeLimit(WatchPublish::receiveLimit)
        val graph = (application as SummerReadApp).graph
        engine.publishCallback = { task, temp -> WatchPublish.publish(graph.bookFiles, task, temp) }
        engine.addListener(listener)
        if (engine.wantsListening() && !engine.snapshot().listening) {
            engine.startListening()
        }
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
        BtNotifications.cancelOngoing(this)
        started = false
        super.onDestroy()
    }

    private fun startForegroundSafely() {
        if (started) return
        val notification = BtNotifications.ongoing(this, "蓝牙传书", statusText())
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    BtNotifications.ONGOING_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            } else {
                startForeground(BtNotifications.ONGOING_ID, notification)
            }
            started = true
        } catch (error: Exception) {
            AppLog.w("BtService", "foreground start failed ${AppLog.errorClass(error)}")
            stopSelf()
        }
    }

    private fun updateOngoing(tasks: List<TransferTask> = engine.tasks()) {
        if (!started) return
        val notification = BtNotifications.ongoing(this, "蓝牙传书", statusText(tasks))
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.notify(BtNotifications.ONGOING_ID, notification)
        }
    }

    private fun statusText(tasks: List<TransferTask> = engine.tasks()): String {
        val state = engine.snapshot()
        val active = BtNotifications.activeSummary(tasks)
        if (active.isNotEmpty()) return active
        if (state.phase == ConnectionPhase.CONNECTED) {
            val channel = state.channel
            return if (channel.isNullOrBlank()) "已连接 ${state.peer?.name ?: "手机"}"
            else "已连接 ${state.peer?.name ?: "手机"}（$channel）"
        }
        return if (state.listening) "等待手机连接" else "蓝牙传输已暂停"
    }

    private fun notify(id: Int, notification: android.app.Notification) {
        runCatching { getSystemService(NotificationManager::class.java)?.notify(id, notification) }
    }

    companion object {
        const val ACTION_STOP = "com.dsh.watchreader.bt.STOP"

        fun start(context: Context) {
            val intent = Intent(context, BtService::class.java)
            try {
                context.startForegroundService(intent)
            } catch (error: Exception) {
                AppLog.w("BtService", "start failed ${AppLog.errorClass(error)}")
            }
        }

        fun stop(context: Context) {
            BtNotifications.cancelOngoing(context)
            runCatching { context.stopService(Intent(context, BtService::class.java)) }
        }
    }
}

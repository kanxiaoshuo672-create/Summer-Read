package com.dsh.watchreader.bt

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dsh.srbt.BtEngine

/** Notification actions for incoming file offers and for stopping the receive service. */
class BtActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val engine = BtEngine.get(context)
        when (intent.action) {
            ACTION_ACCEPT -> {
                val taskId = intent.getStringExtra(EXTRA_TASK) ?: return
                BtService.start(context)
                engine.acceptOffer(taskId)
                BtNotifications.cancelOffer(context)
            }
            ACTION_REJECT -> {
                val taskId = intent.getStringExtra(EXTRA_TASK) ?: return
                engine.rejectOffer(taskId)
                BtNotifications.cancelOffer(context)
            }
            ACTION_STOP -> {
                engine.stopListening()
                BtNotifications.cancelOffer(context)
                context.stopService(Intent(context, BtService::class.java))
            }
        }
    }

    companion object {
        const val ACTION_ACCEPT = "com.dsh.watchreader.bt.ACCEPT"
        const val ACTION_REJECT = "com.dsh.watchreader.bt.REJECT"
        const val ACTION_STOP = "com.dsh.watchreader.bt.STOP_FROM_NOTIFICATION"
        const val EXTRA_TASK = "taskId"
    }
}

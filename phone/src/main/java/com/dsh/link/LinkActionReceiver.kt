package com.dsh.link

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.dsh.srbt.BtEngine

class LinkActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val engine = BtEngine.get(context)
        when (intent.action) {
            ACTION_ACCEPT -> {
                val taskId = intent.getStringExtra(EXTRA_TASK) ?: return
                LinkService.start(context)
                engine.acceptOffer(taskId)
                LinkNotifications.cancelOffer(context)
            }
            ACTION_REJECT -> {
                val taskId = intent.getStringExtra(EXTRA_TASK) ?: return
                engine.rejectOffer(taskId)
                LinkNotifications.cancelOffer(context)
            }
            ACTION_STOP -> {
                engine.stopListening()
                LinkNotifications.cancelOffer(context)
                context.stopService(Intent(context, LinkService::class.java))
            }
        }
    }

    companion object {
        const val ACTION_ACCEPT = "com.dsh.link.ACCEPT"
        const val ACTION_REJECT = "com.dsh.link.REJECT"
        const val ACTION_STOP = "com.dsh.link.STOP"
        const val EXTRA_TASK = "taskId"
    }
}

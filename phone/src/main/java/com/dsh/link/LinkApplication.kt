package com.dsh.link

import android.app.Application
import com.dsh.srbt.BtEngine

class LinkApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val engine = BtEngine.get(this)
        engine.publishCallback = { task, temp -> PhonePublish.publish(this, task, temp) }
        LinkNotifications.ensureChannels(this)
    }
}

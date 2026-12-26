package com.dsh.watchreader.bt

import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.dsh.srbt.BtEngine
import com.dsh.srbt.model.BtPermissions
import com.dsh.srbt.model.TaskDirection
import com.dsh.srbt.model.TaskState
import com.dsh.srbt.model.TransferTask
import com.dsh.watchreader.contracts.BookFileAccess
import java.io.File

/**
 * Activity 侧蓝牙生命周期协调器。
 *
 * 集中管理 BtEngine 的发布回调、权限请求、监听器成对注册/注销和“接收完成后
 * 刷新书架”事件。Activity 只保留入口和页面协调，不再自己保存蓝牙监听器集合；
 * 引擎仍由 BtService 在应用级持有，不依赖具体 Activity 实例。
 */
internal class BtActivityCoordinator(
    private val appContext: Context,
    private val files: BookFileAccess,
    /** 接收任务完成；只要求宿主安排书架刷新，不规定实现细节。 */
    private val onShelfRefreshRequested: () -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val seenCompleted = HashSet<String>()
    private var attached = false
    private var initialized = false

    private val shelfListener = object : BtEngine.Listener {
        override fun onTasksChanged(tasks: List<TransferTask>) {
            val fresh = synchronized(seenCompleted) {
                tasks.filter {
                    it.direction == TaskDirection.RECEIVE && it.state == TaskState.COMPLETED
                }.map { it.id }.filter { seenCompleted.add(it) }
            }
            if (fresh.isNotEmpty()) mainHandler.post { onShelfRefreshRequested() }
        }
    }

    /** 只做一次引擎级配置；可以早于 onStart 调用。 */
    fun initialize() {
        if (initialized) return
        initialized = true
        val engine = BtEngine.get(appContext)
        engine.setReceiveSizeLimit(WatchPublish::receiveLimit)
        // 只用 application context：引擎会比 Activity 活得更久，不能持有 Activity。
        engine.publishCallback = { task, temp -> WatchPublish.publish(files, task, temp) }
        if (engine.wantsListening() && BtPermissions.canConnect(appContext) && engine.isAdapterEnabled()) {
            BtService.start(appContext)
            engine.startListening()
        }
    }

    /** Activity 可见时注册；重复调用不会产生重复回调。 */
    fun start() {
        if (attached) return
        attached = true
        BtEngine.get(appContext).addListener(shelfListener)
    }

    /** Activity 不可见或销毁时注销；与 [start] 严格成对且幂等。 */
    fun stop() {
        if (!attached) return
        attached = false
        BtEngine.get(appContext).removeListener(shelfListener)
    }

    /** 关闭蓝牙权限/开关请求仍由 Activity 发起，但权限集合与防重复逻辑在这里统一。 */
    fun requestPermissions(activity: Activity) {
        val permissions = (BtPermissions.requiredForScan(activity) +
            BtPermissions.requiredForNotifications(activity)).distinct()
        activity.requestPermissions(permissions.toTypedArray(), REQUEST_PERMISSIONS)
    }

    fun requestEnableBluetooth(activity: Activity) {
        if (!BtPermissions.canConnect(activity)) {
            requestPermissions(activity)
            return
        }
        try {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQUEST_ENABLE)
        } catch (_: SecurityException) {
            Toast.makeText(activity, "无法打开蓝牙开关，请先授予蓝牙权限", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(activity, "无法打开蓝牙开关", Toast.LENGTH_SHORT).show()
        }
    }

    /** 备份页一键发送：队列里保留本地 ZIP，连接手机后自动续传。 */
    fun sendBackup(file: File) {
        val engine = BtEngine.get(appContext)
        if (engine.isAdapterEnabled() && BtPermissions.canConnect(appContext)) {
            BtService.start(appContext)
            if (!engine.snapshot().listening) engine.startListening()
        }
        engine.enqueueBackup(file)
    }

    companion object {
        const val REQUEST_PERMISSIONS = 1204
        const val REQUEST_ENABLE = 1205
    }
}

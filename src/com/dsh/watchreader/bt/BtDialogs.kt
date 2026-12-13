package com.dsh.watchreader.bt

import android.app.Dialog
import com.dsh.srbt.BtEngine
import com.dsh.srbt.model.BtDeviceInfo
import com.dsh.srbt.model.BtUtil
import com.dsh.srbt.model.TransferTask
import com.dsh.watchreader.ScreenHost
import com.dsh.watchreader.ui.M3eDialogs

/**
 * 蓝牙页面的确认弹窗。
 *
 * 接收文件、取消传输、连接/配对设备共用同一套 M3E 布局和文案口径；页面只关心
 * “点了哪个动作”，不再各自维护 AlertDialog 的拼接方式。
 */
internal object BtDialogs {
    /** 收到对方发来的文件：接收 / 拒绝（返回键等同拒绝）。 */
    fun offer(host: ScreenHost, engine: BtEngine, task: TransferTask): Dialog =
        M3eDialogs.show(
            host = host,
            title = "接收文件",
            message = task.fileName,
            meta = "${BtUtil.formatBytes(task.size)} · 来自 ${task.peerName.ifBlank { "手机" }}",
            confirmLabel = "接收",
            dismissLabel = "拒绝",
            onConfirm = { engine.acceptOffer(task.id) },
            onDismiss = { engine.rejectOffer(task.id) },
        )

    /** 长按传输任务：取消任务 / 继续。 */
    fun cancel(host: ScreenHost, engine: BtEngine, task: TransferTask): Dialog =
        M3eDialogs.show(
            host = host,
            title = "取消传输",
            message = task.fileName,
            meta = null,
            confirmLabel = "取消任务",
            dismissLabel = "继续",
            destructive = true,
            onConfirm = { engine.cancelTask(task.id) },
        )

    /** 设备列表点按：已配对设备连接，未配对设备先配对。 */
    fun connect(host: ScreenHost, device: BtDeviceInfo, onConnect: () -> Unit): Dialog =
        M3eDialogs.show(
            host = host,
            title = if (device.bonded) "连接设备" else "配对设备",
            message = device.displayName,
            meta = device.address,
            confirmLabel = if (device.bonded) "连接" else "配对",
            dismissLabel = "取消",
            onConfirm = onConnect,
        )
}

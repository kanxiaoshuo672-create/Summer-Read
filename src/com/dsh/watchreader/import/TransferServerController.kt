package com.dsh.watchreader.imports

import com.dsh.watchreader.MainActivity
import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.PowerManager
import com.dsh.watchreader.backup.ReadingBackupStore
import com.dsh.watchreader.repository.TransferBookStore
import com.dsh.watchreader.backup.ReadingRestoreResult
import com.dsh.watchreader.diagnostics.AppLog
import java.net.Inet4Address

/**
 * 传书服务的 Activity 侧生命周期控制器。
 *
 * 负责创建/停止服务、注入统计备份入口、维护 Wi-Fi 锁和地址提供器；
 * Activity 只转发 ensure/stop，页面切换与阅读器生命周期仍由 AppNavigator 负责。
 */
internal class TransferServerController(
    private val activity: MainActivity,
    private val books: TransferBookStore,
    private val backup: ReadingBackupStore,
    private val listener: TransferServer.Listener,
) {
    private var server: TransferServer? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var cpuLock: PowerManager.WakeLock? = null

    /** 需要时启动传书服务；返回 null 表示端口被占用。 */
    fun ensure(): TransferServer? {
        val existing = server
        if (existing?.isRunning == true) {
            // 已有服务也要保证任务锁仍在；CPU 锁用于等待手机发起上传。
            holdWifi()
            holdCpu()
            return existing
        }
        existing?.stop()
        server = null
        // A failed/restarted server must not leave the previous task locks held.
        releaseWifi()
        releaseCpu()
        val transfer = TransferServer(books.booksDirectory(), books.transferPage(), listener)
        server = transfer
        transfer.setAddressProvider { wifiAddress() }
        transfer.setBookDeletionHandler { name -> books.deleteBook(name) }
        transfer.setStatsProvider(object : TransferServer.StatsProvider {
            override fun exportJson(): String = backup.exportJson()

            override fun exportCsv(): String = backup.exportCsv()

            override fun importJson(json: String?): ReadingRestoreResult = backup.restoreText(json)
        })
        if (!transfer.start()) {
            AppLog.w("Activity", "transfer server failed to start")
            server = null
            releaseWifi()
            releaseCpu()
            return null
        }
        holdWifi()
        // 传书页是任务页：等待手机连接期间也保持 CPU 可运行，离开页面由 stop() 释放。
        holdCpu()
        return transfer
    }

    fun stop() {
        releaseWifi()
        releaseCpu()
        val stopped = server
        server = null
        stopped?.stop()
        if (stopped != null) AppLog.d("Activity", "transfer server stopped")
    }

    private fun releaseWifi() {
        wifiLock?.let {
            try {
                if (it.isHeld) it.release()
            } catch (error: Exception) {
                AppLog.w("Activity", "wifi lock release failed ${AppLog.errorClass(error)}")
            }
        }
        wifiLock = null
    }

    /** 真实上传开始/进行时的幂等确认；锁已由 ensure() 持有到 stop()。 */
    fun onTransferStarted() {
        if (server?.isRunning == true) holdCpu()
    }

    fun onTransferProgress() {
        if (server?.isRunning == true) holdCpu()
    }

    private fun releaseCpu() {
        cpuLock?.let {
            try {
                if (it.isHeld) it.release()
            } catch (error: Exception) {
                AppLog.w("Activity", "transfer wake lock release failed ${AppLog.errorClass(error)}")
            }
        }
        cpuLock = null
    }

    /** 屏幕熄灭时仍要让局域网接收线程继续运行；与 WifiLock 分开持有和释放。 */
    @SuppressLint("WakelockTimeout")
    private fun holdCpu() {
        if (cpuLock?.isHeld == true) return
        val power = activity.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        var lock: PowerManager.WakeLock? = null
        try {
            lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SummerRead:transfer")
            lock.setReferenceCounted(false)
            lock.acquire()
            cpuLock = lock
        } catch (error: Exception) {
            try {
                lock?.release()
            } catch (_: Exception) {
            }
            cpuLock = null
            AppLog.w("Activity", "transfer wake lock unavailable ${AppLog.errorClass(error)}")
        }
    }

    @Suppress("DEPRECATION")
    private fun holdWifi() {
        if (wifiLock?.isHeld == true) return
        val wifi = activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager? ?: return
        var lock: WifiManager.WifiLock? = null
        try {
            // 局域网传书只需要“别让 Wi-Fi 掉线”，不需要 HIGH_PERF 把射频功率拉满；
            // 传书页可能开着不动，省下的射频功耗是实打实的。
            lock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL, "SummerRead:transfer")
            lock.setReferenceCounted(false)
            lock.acquire()
            wifiLock = lock
        } catch (error: Exception) {
            try {
                lock?.release()
            } catch (releaseError: Exception) {
                AppLog.d("Activity", "wifi lock cleanup failed ${AppLog.errorClass(releaseError)}")
            }
            wifiLock = null
            AppLog.w("Activity", "wifi lock unavailable ${AppLog.errorClass(error)}")
        }
    }

    private fun wifiAddress(): String? {
        // Watches can expose Bluetooth proxy, VPN and Wi-Fi interfaces together.
        // Only advertise the address belonging to a real Wi-Fi network.
        val manager = activity.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager? ?: return null
        for (network in manager.allNetworks) {
            val caps = manager.getNetworkCapabilities(network) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            ) continue
            val links = manager.getLinkProperties(network) ?: continue
            for (link in links.linkAddresses) {
                val ip = link.address
                if (ip is Inet4Address && !ip.isLoopbackAddress && !ip.isLinkLocalAddress) return ip.hostAddress
            }
        }
        return null
    }
}

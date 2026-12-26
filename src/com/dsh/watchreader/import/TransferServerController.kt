package com.dsh.watchreader.imports

import com.dsh.watchreader.MainActivity
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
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

    /** 需要时启动传书服务；返回 null 表示端口被占用。 */
    fun ensure(): TransferServer? {
        val existing = server
        if (existing?.isRunning == true) return existing
        existing?.stop()
        server = null
        // A failed/restarted server must not leave the previous Wi-Fi lock held.
        releaseWifi()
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
            return null
        }
        holdWifi()
        return transfer
    }

    fun stop() {
        releaseWifi()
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

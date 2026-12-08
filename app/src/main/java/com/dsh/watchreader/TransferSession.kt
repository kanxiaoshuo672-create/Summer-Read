package com.dsh.watchreader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.util.EnumMap

data class UploadStatus(
    val name: String = "",
    val progress: Float = 0f,
    val bytes: Long = 0,
    val total: Long = 0,
    val saved: Boolean = false,
)

/** 传书服务的生命周期与状态；Activity 只负责显示。 */
class TransferSession(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var wifiLock: WifiManager.WifiLock? = null

    var server: TransferServer? = null
        private set

    val status = MutableStateFlow<UploadStatus?>(null)
    val uploaded = MutableStateFlow(0)

    fun start(): TransferServer? {
        server?.let { if (it.isRunning()) return it else it.stop() }
        var created: TransferServer? = null
        created = TransferServer(Books.dir(context), loadPage(), object : TransferServer.Listener {
            override fun onUploadStarted(name: String, totalBytes: Long) {
                post { status.value = UploadStatus(name = name, total = totalBytes) }
            }

            override fun onUploadProgress(name: String, progress: Float, bytesRead: Long, totalBytes: Long) {
                post { status.value = UploadStatus(name = name, progress = progress, bytes = bytesRead, total = totalBytes) }
            }

            override fun onUploadSaved(name: String) {
                post {
                    status.value = UploadStatus(name = name, progress = 1f, saved = true)
                    uploaded.value = created?.uploadedCount() ?: 0
                }
            }

            override fun onUploadAborted() {
                post { status.value = null }
            }

            override fun onBookDeleted(name: String) {
                if (name.isNullOrEmpty()) return
                Bookmarks.clear(context, name)
                if (name == Prefs.lastBook(context)) {
                    Prefs.clearLastBook(context)
                    Prefs.setReadingActive(context, false)
                }
            }
        })
        created.setAddressProvider { wifiAddress(context) }
        created.setStatsProvider(object : TransferServer.StatsProvider {
            override fun exportJson(): String = StatsBackup.exportJson(context)
            override fun exportCsv(): String = StatsBackup.exportCsv(context)
            override fun importJson(json: String): StatsBackup.Result = StatsBackup.restoreJson(context, json)
        })
        if (!created.start()) return null
        server = created
        uploaded.value = created.uploadedCount()
        holdWifi()
        return created
    }

    fun stop() {
        server?.stop()
        server = null
        releaseWifi()
        status.value = null
    }

    private fun post(block: () -> Unit) {
        main.post(block)
    }

    private fun loadPage(): String? = runCatching {
        context.assets.open("transfer.html").use { input ->
            val out = ByteArrayOutputStream()
            input.copyTo(out)
            String(out.toByteArray(), Charsets.UTF_8)
        }
    }.getOrNull()

    private fun holdWifi() {
        if (wifiLock?.isHeld == true) return
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        runCatching {
            wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SummerRead:transfer").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure { wifiLock = null }
    }

    private fun releaseWifi() {
        runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
        wifiLock = null
    }

    companion object {
        /** 手表可能同时有蓝牙代理、VPN 和 Wi-Fi，优先广播真实 Wi-Fi 地址。 */
        fun wifiAddress(context: Context): String? {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                for (network in cm.allNetworks) {
                    val caps = cm.getNetworkCapabilities(network) ?: continue
                    if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                    val links = cm.getLinkProperties(network) ?: continue
                    for (link in links.linkAddresses) {
                        val ip = link.address
                        if (ip is Inet4Address && !ip.isLoopbackAddress && !ip.isLinkLocalAddress) {
                            return ip.hostAddress
                        }
                    }
                }
            }
            // 少数系统把 Wi-Fi 暴露成以太网；没有 Wi-Fi 传输声明时退回站点本地地址。
            return runCatching {
                java.net.NetworkInterface.getNetworkInterfaces()?.asSequence()
                    ?.flatMap { it.inetAddresses.asSequence() }
                    ?.filterIsInstance<Inet4Address>()
                    ?.firstOrNull { it.isSiteLocalAddress }
                    ?.hostAddress
            }.getOrNull()
        }

        fun qrBitmap(text: String, size: Int): Bitmap? = runCatching {
            val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
                put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M)
                put(EncodeHintType.MARGIN, 0)
            }
            val matrix: BitMatrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
            val pixels = IntArray(matrix.width * matrix.height)
            for (y in 0 until matrix.height) {
                val offset = y * matrix.width
                for (x in 0 until matrix.width) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
        }.getOrNull()
    }
}

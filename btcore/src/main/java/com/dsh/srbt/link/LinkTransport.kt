package com.dsh.srbt.link

import com.dsh.srbt.model.BtConstants
import com.dsh.srbt.model.BtDeviceInfo
import com.dsh.srbt.security.HandshakeManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.util.Log
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 建链结果：成功带流，失败带原因。
 *
 * 统一结果类型让拨号梯子能记录“哪个通道为什么失败”，而不是只得到 null；
 * 失败不会向用户抛异常，也不会改变既有的通道回退顺序。
 */
internal sealed class LinkOpenResult {
    class Connected(val stream: LinkStream) : LinkOpenResult()
    class Failed(val reason: String, val cause: Throwable? = null) : LinkOpenResult()
}

/**
 * 一种物理传输的“打开字节流”实现。
 *
 * 传输只负责建链与连接超时，不参与握手、身份判断、仲裁或读线程；这些分别由
 * [HandshakeManager] 与连接协调层负责，避免把协议逻辑散落在各通道里。
 */
internal interface LinkTransport {
    val channel: LinkChannel

    /** 建立已连接的字节流；失败返回带原因的结果（超时由内部关闭 socket 解除阻塞）。 */
    fun open(device: BtDeviceInfo): LinkOpenResult
}

/**
 * 拨号时的通道顺序与可用性判断。
 *
 * 保持 9.1/9.2 的既有回退顺序：BLE L2CAP secure → insecure → GATT → 经典 RFCOMM
 * （secure 自定义 UUID → SPP → insecure）。经典 RFCOMM 只在系统已配对时尝试。
 */
internal object TransportSelector {
    fun select(device: BtDeviceInfo, bleReady: Boolean): List<LinkChannel> = buildList {
        if (bleReady) {
            if (device.supportsL2cap && (device.securePsm ?: 0) > 0) add(LinkChannel.BLE_L2CAP_SECURE)
            if (device.supportsL2cap && (device.insecurePsm ?: 0) > 0) add(LinkChannel.BLE_L2CAP_INSECURE)
            if (device.supportsGatt) add(LinkChannel.BLE_GATT)
        }
        if (device.bonded) {
            add(LinkChannel.RFCOMM_SECURE)
            add(LinkChannel.RFCOMM_SPP)
            add(LinkChannel.RFCOMM_INSECURE)
        }
    }
}

private const val TRANSPORT_TAG = "SummerLink"

/**
 * BLE L2CAP CoC。必须复用扫描结果里的 [BluetoothDevice]，它携带远端地址类型；
 * 用 [BluetoothAdapter.getRemoteDevice] 重建的 public 地址连不上随机地址设备。
 */
internal class L2capTransport(
    override val channel: LinkChannel,
    private val secure: Boolean,
    private val resolveBleDevice: (String) -> BluetoothDevice?,
) : LinkTransport {
    override fun open(device: BtDeviceInfo): LinkOpenResult {
        val psm = if (secure) device.securePsm ?: 0 else device.insecurePsm ?: 0
        if (psm <= 0) return LinkOpenResult.Failed("未广播 ${if (secure) "secure" else "insecure"} PSM")
        val remote = resolveBleDevice(device.address)
            ?: return LinkOpenResult.Failed("找不到目标设备")
        val socket = try {
            if (secure) remote.createL2capChannel(psm) else remote.createInsecureL2capChannel(psm)
        } catch (error: Exception) {
            Log.w(TRANSPORT_TAG, "L2CAP open failed secure=$secure psm=$psm", error)
            return LinkOpenResult.Failed("L2CAP 打开失败", error)
        }
        val timedOut = AtomicBoolean(false)
        val cancel = LinkDeadline.arm(BtConstants.L2CAP_TIMEOUT_MS, timedOut) { runCatching { socket.close() } }
        try {
            socket.connect()
        } catch (error: Exception) {
            Log.w(TRANSPORT_TAG, "L2CAP connect failed secure=$secure psm=$psm", error)
            runCatching { socket.close() }
            return LinkOpenResult.Failed("L2CAP 连接失败", error)
        } finally {
            cancel()
        }
        if (timedOut.get()) {
            runCatching { socket.close() }
            return LinkOpenResult.Failed("L2CAP 连接超时")
        }
        return LinkOpenResult.Connected(SocketLinkStream(socket))
    }
}

/** 经典 RFCOMM：secure / insecure 只是系统链路保护，与应用层加密无关。 */
internal class RfcommTransport(
    override val channel: LinkChannel,
    private val service: UUID,
    private val secure: Boolean,
    private val adapter: () -> BluetoothAdapter?,
    private val resolveClassicDevice: (String) -> BluetoothDevice?,
) : LinkTransport {
    override fun open(device: BtDeviceInfo): LinkOpenResult {
        val localAdapter = adapter() ?: return LinkOpenResult.Failed("蓝牙适配器不可用")
        val remote = resolveClassicDevice(device.address)
            ?: return LinkOpenResult.Failed("找不到目标设备")
        runCatching { localAdapter.cancelDiscovery() }
        val socket = try {
            if (secure) remote.createRfcommSocketToServiceRecord(service)
            else remote.createInsecureRfcommSocketToServiceRecord(service)
        } catch (error: Exception) {
            Log.w(TRANSPORT_TAG, "RFCOMM create failed ${service.toString().take(8)}", error)
            return LinkOpenResult.Failed("RFCOMM 创建失败", error)
        }
        val timedOut = AtomicBoolean(false)
        val cancel = LinkDeadline.arm(BtConstants.RFCOMM_TIMEOUT_MS, timedOut) { runCatching { socket.close() } }
        try {
            socket.connect()
        } catch (error: Exception) {
            Log.w(TRANSPORT_TAG, "RFCOMM connect failed ${service.toString().take(8)}", error)
            runCatching { socket.close() }
            return LinkOpenResult.Failed("RFCOMM 连接失败", error)
        } finally {
            cancel()
        }
        if (timedOut.get()) {
            runCatching { socket.close() }
            return LinkOpenResult.Failed("RFCOMM 连接超时")
        }
        return LinkOpenResult.Connected(SocketLinkStream(socket))
    }
}

/** BLE GATT：把 write/notify 回调适配成字节流，分片与 CRC 由 [GattPacket] 负责。 */
internal class GattTransport(
    private val context: Context,
    private val resolveBleDevice: (String) -> BluetoothDevice?,
) : LinkTransport {
    override val channel: LinkChannel = LinkChannel.BLE_GATT

    override fun open(device: BtDeviceInfo): LinkOpenResult {
        val remote = resolveBleDevice(device.address)
            ?: return LinkOpenResult.Failed("找不到目标设备")
        val client = GattClientChannel(context, remote) { message ->
            Log.i(TRANSPORT_TAG, "GATT: $message")
        }
        if (!client.start()) {
            client.close()
            return LinkOpenResult.Failed("GATT 客户端启动失败")
        }
        val stream = try {
            client.awaitStream()
        } catch (_: InterruptedException) {
            client.close()
            return LinkOpenResult.Failed("GATT 等待连接被中断")
        }
        if (stream == null) {
            val problem = client.problem()
            Log.w(TRANSPORT_TAG, "GATT stream unavailable: $problem")
            client.close()
            return LinkOpenResult.Failed("GATT 未建立：$problem")
        }
        return LinkOpenResult.Connected(stream)
    }
}

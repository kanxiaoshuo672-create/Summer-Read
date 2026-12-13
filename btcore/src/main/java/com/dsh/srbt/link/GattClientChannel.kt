package com.dsh.srbt.link

import com.dsh.srbt.model.BtConstants
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phone side: connects as a GATT client, enables notifications and hands the resulting stream
 * to the link manager. All GATT operations are asynchronous, so one background thread waits
 * for the stream (or the failure) with a bounded timeout.
 */
internal class GattClientChannel(
    private val context: Context,
    private val device: BluetoothDevice,
    private val onLog: (String) -> Unit,
) {
    private val tag = "SummerGatt"
    private val lock = Any()
    private val ready = CountDownLatch(1)
    private val windowLock = Object()
    private val inFlight = AtomicInteger(0)
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var rx: BluetoothGattCharacteristic? = null
    @Volatile private var tx: BluetoothGattCharacteristic? = null
    @Volatile private var stream: GattStream? = null
    /** True once the channel is closed or failed; no further GATT work is started. */
    @Volatile private var closed = false
    /** True once negotiation finished (success or failure), used to stop the watchdog. */
    @Volatile private var negotiationDone = false
    @Volatile private var problem: String? = null
    @Volatile private var mtu = 23
    @Volatile private var discovered = false

    fun start(): Boolean {
        val connection = try {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (error: Exception) {
            Log.w(tag, "connectGatt failed", error)
            null
        } ?: return false
        gatt = connection
        onLog("GATT 连接中…")
        val watchdog = Thread({
            try {
                Thread.sleep(1_500L)
            } catch (_: InterruptedException) {
                return@Thread
            }
            // Some stacks never deliver onMtuChanged; discovery must not depend on it.
            if (!discovered && !closed) {
                runCatching { gatt?.discoverServices() }
            }
            try {
                Thread.sleep(BtConstants.GATT_TIMEOUT_MS)
            } catch (_: InterruptedException) {
                return@Thread
            }
            if (!negotiationDone) fail("GATT 协商超时")
        }, "srbt-gatt-watchdog")
        watchdog.isDaemon = true
        watchdog.start()
        return true
    }

    /** Blocks until the byte stream is ready or the channel failed. */
    fun awaitStream(): GattStream? {
        ready.await(BtConstants.GATT_TIMEOUT_MS + 2_000L, TimeUnit.MILLISECONDS)
        if (problem == null) stream?.let { return it }
        return null
    }

    fun problem(): String? = problem

    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            negotiationDone = true
            ready.countDown()
            stream?.close()
            closeGatt()
        }
    }

    private fun fail(reason: String) {
        synchronized(lock) {
            if (closed) return
            closed = true
            negotiationDone = true
            problem = reason
            ready.countDown()
            stream?.close()
            closeGatt()
        }
        onLog(reason)
    }

    private fun complete(local: GattStream) {
        synchronized(lock) {
            if (closed) {
                local.close()
                return
            }
            stream = local
            negotiationDone = true
            ready.countDown()
        }
    }

    private fun closeGatt() {
        val connection = gatt
        gatt = null
        if (connection != null) {
            runCatching { connection.disconnect() }
            Thread({
                Thread.sleep(250L)
                runCatching { connection.close() }
            }, "srbt-gatt-close").apply { isDaemon = true }.start()
        }
    }

    private fun acquireSlot(): Boolean {
        synchronized(windowLock) {
            val deadline = System.currentTimeMillis() + 3_000L
            while (inFlight.get() >= BtConstants.GATT_WRITE_WINDOW) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) return false
                try {
                    windowLock.wait(remaining)
                } catch (_: InterruptedException) {
                    return false
                }
            }
            inFlight.incrementAndGet()
            return true
        }
    }

    private fun releaseSlot() {
        synchronized(windowLock) {
            if (inFlight.get() > 0) inFlight.decrementAndGet()
            windowLock.notifyAll()
        }
    }

    private fun send(packet: ByteArray): Boolean {
        if (closed) return false
        val windowed = acquireSlot()
        if (!windowed) {
            // Some vendor stacks never deliver onCharacteristicWrite for write-without-response.
            // Sending without a credit keeps the stream alive; GattPacket sequence checks turn
            // any resulting loss into a clean reconnect instead of a silent stall.
            Log.w(tag, "GATT write window stalled, sending without credit")
        }
        val connection = gatt
        val characteristic = rx
        if (connection == null || characteristic == null) {
            if (windowed) releaseSlot()
            return false
        }
        val accepted: Boolean = try {
            if (Build.VERSION.SDK_INT >= 33) {
                connection.writeCharacteristic(
                    characteristic,
                    packet,
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE,
                ) == 0
            } else {
                @Suppress("DEPRECATION")
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                characteristic.value = packet
                @Suppress("DEPRECATION")
                connection.writeCharacteristic(characteristic)
            }
        } catch (error: Exception) {
            Log.w(tag, "write failed", error)
            false
        }
        if (!accepted && windowed) releaseSlot()
        return accepted
    }

    private fun readyStream(): GattStream = GattStream(
        remoteAddress = runCatching { device.address }.getOrDefault(""),
        initialPacketSize = (mtu - 3).coerceAtLeast(GattPacket.HEADER_BYTES + 8),
        sender = ::send,
        onClosed = { closeGatt() },
    )

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            Log.i(tag, "client connection status=$status state=$newState")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("GATT 连接失败（$status）")
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                onLog("GATT 已连接，协商 MTU…")
                val requested = runCatching { gatt.requestMtu(BtConstants.GATT_MTU_REQUEST) }.getOrDefault(false)
                if (!requested) {
                    runCatching { gatt.discoverServices() }
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                fail("GATT 连接已断开")
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            this@GattClientChannel.mtu = mtu.coerceAtLeast(23)
            stream?.packetSize = (this@GattClientChannel.mtu - 3).coerceAtLeast(GattPacket.HEADER_BYTES + 8)
            Log.i(tag, "client mtu=$mtu status=$status")
            runCatching { gatt.discoverServices() }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            discovered = true
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("GATT 服务发现失败（$status）")
                return
            }
            val service = gatt.getService(BtConstants.SERVICE_UUID)
            val dataOut = service?.getCharacteristic(BtConstants.GATT_RX_UUID)
            val dataIn = service?.getCharacteristic(BtConstants.GATT_TX_UUID)
            if (service == null || dataOut == null || dataIn == null) {
                fail("手表没有提供 GATT 数据服务")
                return
            }
            rx = dataOut
            tx = dataIn
            val enabled = runCatching { gatt.setCharacteristicNotification(dataIn, true) }.getOrDefault(false)
            if (!enabled) {
                fail("无法订阅 GATT 通知")
                return
            }
            val descriptor = dataIn.getDescriptor(BtConstants.CCCD_UUID)
            if (descriptor == null) {
                fail("GATT 通知缺少描述符")
                return
            }
            val written = runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == 0
                } else {
                    @Suppress("DEPRECATION")
                    descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    @Suppress("DEPRECATION")
                    gatt.writeDescriptor(descriptor)
                }
            }.getOrDefault(false)
            if (!written) fail("无法启用 GATT 通知")
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (descriptor.uuid != BtConstants.CCCD_UUID) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                fail("GATT 通知订阅失败（$status）")
                return
            }
            val local = readyStream()
            local.packetSize = (mtu - 3).coerceAtLeast(GattPacket.HEADER_BYTES + 8)
            complete(local)
            onLog("GATT 通道就绪")
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            releaseSlot()
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            stream?.onPacket(value)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            stream?.onPacket(value)
        }
    }
}

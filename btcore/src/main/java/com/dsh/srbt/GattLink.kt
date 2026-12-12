package com.dsh.srbt

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * BLE GATT byte stream.
 *
 * A GATT connection is available on almost every Android watch, even when the vendor stack
 * refuses to expose LE L2CAP CoC. Each GATT write/notification carries one [GattPacket]
 * (sequence + CRC + payload); a lost packet closes the stream instead of corrupting the SRBT
 * frame stream, and the file protocol reconnects and resumes from the last acknowledged offset.
 */
internal class GattStream(
    override val remoteAddress: String,
    initialPacketSize: Int,
    private val sender: (ByteArray) -> Boolean,
    private val onClosed: () -> Unit,
) : LinkStream {
    /** Largest attribute value the peer accepts, i.e. MTU - 3. */
    @Volatile var packetSize: Int = initialPacketSize.coerceAtLeast(GattPacket.HEADER_BYTES + 8)

    private val sequence = AtomicInteger(0)
    private val queue = LinkedBlockingQueue<ByteArray>(1024)
    private val done = AtomicBoolean(false)
    @Volatile private var failure: IOException? = null
    @Volatile private var expected = 0

    override val input: InputStream = object : InputStream() {
        private var chunk: ByteArray? = null
        private var index = 0

        override fun read(): Int {
            val one = ByteArray(1)
            val count = read(one, 0, 1)
            return if (count <= 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            while (true) {
                val current = chunk
                if (current != null && index < current.size) {
                    val count = minOf(length, current.size - index)
                    System.arraycopy(current, index, target, offset, count)
                    index += count
                    return count
                }
                val next = queue.poll(500, TimeUnit.MILLISECONDS)
                if (next != null) {
                    chunk = next
                    index = 0
                    continue
                }
                if (done.get() && queue.isEmpty()) {
                    failure?.let { throw it }
                    return -1
                }
            }
        }
    }

    override val output: OutputStream = object : OutputStream() {
        override fun write(one: Int) {
            write(byteArrayOf(one.toByte()), 0, 1)
        }

        override fun write(source: ByteArray, offset: Int, length: Int) {
            if (length <= 0) return
            if (done.get()) throw IOException("GATT 通道已关闭")
            val maxPayload = (packetSize - GattPacket.HEADER_BYTES).coerceAtLeast(1)
            var position = offset
            val end = offset + length
            while (position < end) {
                val size = minOf(maxPayload, end - position)
                val seq = sequence.get()
                val packet = GattPacket.encode(seq, source, position, size)
                if (!sendWithRetry(packet)) throw IOException("GATT 发送失败")
                sequence.set(if (seq == Int.MAX_VALUE) 0 else seq + 1)
                position += size
            }
        }
    }

    private fun sendWithRetry(packet: ByteArray): Boolean {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            if (done.get()) return false
            if (sender(packet)) return true
            try {
                Thread.sleep(15L)
            } catch (_: InterruptedException) {
                break
            }
        }
        return false
    }

    /** Called from GATT callbacks with one received datagram, in order. */
    fun onPacket(packet: ByteArray) {
        if (done.get()) return
        val decoded = GattPacket.decode(packet)
        if (decoded == null) {
            fail("GATT 数据校验失败")
            return
        }
        if (decoded.seq != expected) {
            fail("GATT 丢包（期望 ${expected}，收到 ${decoded.seq}）")
            return
        }
        expected = if (decoded.seq == Int.MAX_VALUE) 0 else decoded.seq + 1
        if (!queue.offer(decoded.body, 5, TimeUnit.SECONDS)) {
            fail("GATT 接收缓冲已满")
        }
    }

    private fun fail(reason: String) {
        if (done.compareAndSet(false, true)) {
            failure = IOException(reason)
            Log.w("SummerGatt", "$reason ($remoteAddress)")
            runCatching { onClosed() }
        }
    }

    override fun close() {
        if (done.compareAndSet(false, true)) {
            runCatching { onClosed() }
        }
    }
}

/**
 * Watcher side: exposes the SRBT GATT service and hands every accepted connection to the
 * link manager as a [GattStream]. The phone is the GATT client.
 */
internal class GattServerChannel(
    private val context: Context,
    private val onStream: (GattStream) -> Unit,
    private val onLog: (String) -> Unit,
) {
    private val tag = "SummerGatt"
    private val lock = Any()
    private val notifyLock = Object()
    @Volatile private var server: BluetoothGattServer? = null
    @Volatile private var tx: BluetoothGattCharacteristic? = null
    @Volatile private var device: BluetoothDevice? = null
    @Volatile private var stream: GattStream? = null
    @Volatile private var notifyPending = false

    fun start(): Boolean {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return false
        val gattServer = try {
            manager.openGattServer(context, callback)
        } catch (error: Exception) {
            Log.w(tag, "openGattServer failed", error)
            null
        } ?: return false
        val service = BluetoothGattService(BtConstants.SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val rx = BluetoothGattCharacteristic(
            BtConstants.GATT_RX_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE,
        )
        val txChar = BluetoothGattCharacteristic(
            BtConstants.GATT_TX_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ,
        )
        txChar.addDescriptor(
            BluetoothGattDescriptor(
                BtConstants.CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
            ),
        )
        service.addCharacteristic(rx)
        service.addCharacteristic(txChar)
        val added = try {
            gattServer.addService(service)
        } catch (error: Exception) {
            Log.w(tag, "addService failed", error)
            false
        }
        if (!added) {
            runCatching { gattServer.close() }
            return false
        }
        server = gattServer
        tx = txChar
        onLog("GATT 服务已注册")
        return true
    }

    fun close() {
        synchronized(lock) {
            stream?.close()
            stream = null
            device?.let { runCatching { server?.cancelConnection(it) } }
            device = null
            runCatching { server?.close() }
            server = null
            tx = null
        }
    }

    private fun send(packet: ByteArray): Boolean {
        val gattServer = server ?: return false
        val target = device ?: return false
        val characteristic = tx ?: return false
        synchronized(notifyLock) {
            notifyPending = true
            val accepted: Boolean = try {
                if (Build.VERSION.SDK_INT >= 33) {
                    // The API 33 overload reports a BluetoothStatusCodes value, 0 == SUCCESS.
                    gattServer.notifyCharacteristicChanged(target, characteristic, false, packet) == 0
                } else {
                    @Suppress("DEPRECATION")
                    characteristic.value = packet
                    @Suppress("DEPRECATION")
                    gattServer.notifyCharacteristicChanged(target, characteristic, false)
                }
            } catch (error: Exception) {
                Log.w(tag, "notify failed", error)
                false
            }
            if (!accepted) {
                notifyPending = false
                return false
            }
            val deadline = System.currentTimeMillis() + 2_000L
            while (notifyPending && System.currentTimeMillis() < deadline) {
                try {
                    notifyLock.wait(50L)
                } catch (_: InterruptedException) {
                    break
                }
            }
            notifyPending = false
            return true
        }
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            Log.i(tag, "server connection status=$status state=$newState")
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                synchronized(lock) {
                    val previous = stream
                    stream = null
                    previous?.close()
                    this@GattServerChannel.device = device
                    lateinit var local: GattStream
                    local = GattStream(
                        remoteAddress = runCatching { device.address }.getOrDefault(""),
                        initialPacketSize = 20,
                        sender = ::send,
                        onClosed = {
                            // Only tear down the GATT link when this stream is still the
                            // accepted one; closing a replaced stream must not cancel the
                            // newly accepted connection.
                            val active = synchronized(lock) {
                                if (stream === local) {
                                    stream = null
                                    true
                                } else {
                                    false
                                }
                            }
                            if (active) {
                                runCatching { server?.cancelConnection(device) }
                            }
                        },
                    )
                    stream = local
                    onStream(local)
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                synchronized(lock) {
                    stream?.close()
                    stream = null
                    if (this@GattServerChannel.device?.address == device.address) {
                        this@GattServerChannel.device = null
                    }
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            val size = (mtu - 3).coerceAtLeast(GattPacket.HEADER_BYTES + 8)
            stream?.packetSize = size
            Log.i(tag, "server mtu=$mtu packet=$size")
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            val accepted = characteristic.uuid == BtConstants.GATT_RX_UUID && !preparedWrite
            if (accepted) {
                stream?.onPacket(value)
            }
            if (responseNeeded) {
                runCatching {
                    server?.sendResponse(
                        device,
                        requestId,
                        if (accepted) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE,
                        0,
                        null,
                    )
                }
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            if (responseNeeded) {
                runCatching { server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, null) }
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            synchronized(notifyLock) {
                notifyPending = false
                notifyLock.notifyAll()
            }
        }
    }
}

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

package com.dsh.srbt.link

import com.dsh.srbt.model.BtConstants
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
    @Volatile private var notifyStatus: Int = BluetoothGatt.GATT_FAILURE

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
            notifyStatus = BluetoothGatt.GATT_FAILURE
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
            val completed = !notifyPending
            notifyPending = false
            // A timeout or a non-success onNotificationSent status is a real failure; never
            // report the notification as sent.
            val ok = completed && notifyStatus == BluetoothGatt.GATT_SUCCESS
            if (!ok) {
                val reason = if (completed) {
                    "GATT 通知发送失败（status=$notifyStatus）"
                } else {
                    "GATT 通知超时"
                }
                Log.w(tag, reason)
                stream?.fail(reason)
            }
            return ok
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
                notifyStatus = status
                notifyPending = false
                notifyLock.notifyAll()
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                stream?.fail("GATT 通知发送失败（status=$status）")
            }
        }
    }
}

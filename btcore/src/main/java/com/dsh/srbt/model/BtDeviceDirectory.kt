package com.dsh.srbt.model

import java.util.concurrent.ConcurrentHashMap

/**
 * 已发现设备的线程安全目录。
 *
 * BtEngine 只负责扫描/连接调度，设备信息在这里合并：经典蓝牙广播只补充首次
 * 发现，BLE 广播每次都可以刷新 RSSI/PSM/通道位；配对设备作为基础信息，发现
 * 结果只覆盖它实际提供的字段。这样重复广播和扫描清理不会相互覆盖。
 */
internal class BtDeviceDirectory {
    private val found = ConcurrentHashMap<String, BtDeviceInfo>()

    fun find(address: String): BtDeviceInfo? = found[address]

    /** 第一次收到经典蓝牙发现广播时返回 true，重复广播不重复通知。 */
    fun recordClassic(device: BtDeviceInfo): Boolean = found.putIfAbsent(device.address, device) == null

    fun recordBle(device: BtDeviceInfo) {
        found[device.address] = device
    }

    /** 新扫描开始时丢弃没有 PSM、只有 BLE 标记的旧记录，避免旧广播污染当前结果。 */
    fun clearStaleBle() {
        found.values.removeAll { it.securePsm == null && it.insecurePsm == null && it.ble }
    }

    /** 配对信息优先作为基础，发现结果补全名称、RSSI、PSM 和通道能力。 */
    fun merged(paired: List<BtDeviceInfo>): List<BtDeviceInfo> {
        val merged = LinkedHashMap<String, BtDeviceInfo>()
        paired.forEach { merged[it.address] = it }
        found.values.forEach { discovered ->
            val old = merged[discovered.address]
            merged[discovered.address] = if (old != null) {
                old.copy(
                    rssi = discovered.rssi ?: old.rssi,
                    name = discovered.name ?: old.name,
                    securePsm = discovered.securePsm ?: old.securePsm,
                    insecurePsm = discovered.insecurePsm ?: old.insecurePsm,
                    ble = discovered.ble || old.ble,
                    supportsL2cap = discovered.supportsL2cap || old.supportsL2cap,
                    supportsGatt = discovered.supportsGatt || old.supportsGatt,
                    supportsRfcomm = discovered.supportsRfcomm || old.supportsRfcomm,
                )
            } else {
                discovered
            }
        }
        return merged.values.sortedWith(
            compareByDescending<BtDeviceInfo> { it.bonded }.thenBy { it.name ?: it.address },
        )
    }
}

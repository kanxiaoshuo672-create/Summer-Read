package com.dsh.srbt

import com.dsh.srbt.model.BtDeviceDirectory
import com.dsh.srbt.model.BtDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 发现结果合并与扫描清理保持旧的设备展示行为。 */
class DeviceDirectoryTest {
    @Test
    fun repeatedClassicBroadcastIsIgnoredButBleRefreshesFields() {
        val directory = BtDeviceDirectory()
        val classic = BtDeviceInfo("AA", "Watch", bonded = true, rssi = -80)
        assertTrue(directory.recordClassic(classic))
        assertFalse(directory.recordClassic(classic.copy(rssi = -50)))

        directory.recordBle(
            BtDeviceInfo("AA", "Watch", bonded = true, rssi = -45, securePsm = 0x100, ble = true, supportsGatt = true),
        )
        val merged = directory.merged(emptyList()).single()
        assertEquals(-45, merged.rssi)
        assertEquals(0x100, merged.securePsm)
        assertTrue(merged.supportsGatt)
    }

    @Test
    fun scanResetDropsStaleBleButKeepsPairedDevices() {
        val directory = BtDeviceDirectory()
        directory.recordBle(BtDeviceInfo("BB", "Stale", bonded = false, ble = true))
        directory.recordBle(
            BtDeviceInfo("CC", "Fresh", bonded = false, securePsm = 0x101, ble = true),
        )
        directory.clearStaleBle()
        val merged = directory.merged(listOf(BtDeviceInfo("AA", "Paired", bonded = true)))
        assertEquals(setOf("AA", "CC"), merged.map { it.address }.toSet())
    }
}

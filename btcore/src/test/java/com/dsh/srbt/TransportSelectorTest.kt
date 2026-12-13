package com.dsh.srbt

import com.dsh.srbt.link.LinkChannel
import com.dsh.srbt.link.TransportSelector
import com.dsh.srbt.model.BtDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 拨号通道选择是纯逻辑：顺序、能力位、PSM 与配对状态都必须和 9.2 的行为一致。
 */
class TransportSelectorTest {
    private fun device(
        securePsm: Int? = 131,
        insecurePsm: Int? = 132,
        supportsL2cap: Boolean = true,
        supportsGatt: Boolean = true,
        supportsRfcomm: Boolean = true,
        bonded: Boolean = true,
        ble: Boolean = true,
    ) = BtDeviceInfo(
        address = "00:11:22:33:44:55",
        name = "Watch",
        bonded = bonded,
        securePsm = securePsm,
        insecurePsm = insecurePsm,
        ble = ble,
        supportsL2cap = supportsL2cap,
        supportsGatt = supportsGatt,
        supportsRfcomm = supportsRfcomm,
    )

    @Test
    fun fullDeviceKeepsLegacyLadderOrder() {
        val channels = TransportSelector.select(device(), bleReady = true)

        assertEquals(
            listOf(
                LinkChannel.BLE_L2CAP_SECURE,
                LinkChannel.BLE_L2CAP_INSECURE,
                LinkChannel.BLE_GATT,
                LinkChannel.RFCOMM_SECURE,
                LinkChannel.RFCOMM_SPP,
                LinkChannel.RFCOMM_INSECURE,
            ),
            channels,
        )
    }

    @Test
    fun bleNotReadySkipsBleButKeepsBondedRfcomm() {
        val channels = TransportSelector.select(device(ble = false), bleReady = false)

        assertEquals(
            listOf(
                LinkChannel.RFCOMM_SECURE,
                LinkChannel.RFCOMM_SPP,
                LinkChannel.RFCOMM_INSECURE,
            ),
            channels,
        )
    }

    @Test
    fun unbondedDeviceHasNoClassicChannels() {
        val channels = TransportSelector.select(device(bonded = false), bleReady = true)

        assertEquals(
            listOf(
                LinkChannel.BLE_L2CAP_SECURE,
                LinkChannel.BLE_L2CAP_INSECURE,
                LinkChannel.BLE_GATT,
            ),
            channels,
        )
    }

    @Test
    fun missingPsmSkipsThatL2capVariant() {
        val secureOnly = TransportSelector.select(
            device(securePsm = 131, insecurePsm = 0, supportsGatt = false, bonded = false),
            bleReady = true,
        )
        assertEquals(listOf(LinkChannel.BLE_L2CAP_SECURE), secureOnly)

        val insecureOnly = TransportSelector.select(
            device(securePsm = null, insecurePsm = 132, supportsGatt = false, bonded = false),
            bleReady = true,
        )
        assertEquals(listOf(LinkChannel.BLE_L2CAP_INSECURE), insecureOnly)
    }

    @Test
    fun capabilitiesGateGattAndL2cap() {
        val gattOnly = TransportSelector.select(
            device(securePsm = 0, insecurePsm = 0, supportsL2cap = false, supportsGatt = true, bonded = false),
            bleReady = true,
        )
        assertEquals(listOf(LinkChannel.BLE_GATT), gattOnly)

        val rfcommOnly = TransportSelector.select(
            device(supportsL2cap = false, supportsGatt = false, supportsRfcomm = true),
            bleReady = true,
        )
        assertTrue(rfcommOnly.contains(LinkChannel.RFCOMM_SPP))
        assertEquals(3, rfcommOnly.size)
    }

    @Test
    fun deviceWithoutAnyChannelProducesEmptyQueue() {
        val channels = TransportSelector.select(
            device(securePsm = 0, insecurePsm = 0, supportsL2cap = false, supportsGatt = false, bonded = false),
            bleReady = true,
        )
        assertTrue(channels.isEmpty())
    }
}

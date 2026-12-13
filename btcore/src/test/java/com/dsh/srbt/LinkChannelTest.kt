package com.dsh.srbt

import com.dsh.srbt.link.AdvertCodec
import com.dsh.srbt.link.GattPacket
import com.dsh.srbt.link.LinkCaps
import com.dsh.srbt.link.LinkChannel
import com.dsh.srbt.model.BtDeviceInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class LinkChannelTest {
    @Test
    fun advertRoundTripsVersionTwo() {
        val data = AdvertCodec.encode(securePsm = 131, insecurePsm = 132, caps = LinkCaps.L2CAP or LinkCaps.GATT or LinkCaps.RFCOMM)
        val advert = AdvertCodec.decode(data)
        assertEquals(131, advert?.securePsm)
        assertEquals(132, advert?.insecurePsm)
        assertTrue(advert!!.supportsL2cap)
        assertTrue(advert.supportsGatt)
        assertTrue(advert.supportsRfcomm)
    }

    @Test
    fun advertVersionOneMeansL2capOnly() {
        val legacy = byteArrayOf(1, 0x83.toByte(), 0x00, 0x84.toByte(), 0x00)
        val advert = AdvertCodec.decode(legacy)
        assertEquals(131, advert?.securePsm)
        assertEquals(132, advert?.insecurePsm)
        assertTrue(advert!!.supportsL2cap)
        assertFalse(advert.supportsGatt)
        assertFalse(advert.supportsRfcomm)
    }

    @Test
    fun advertRejectsUnknownVersionAndEmptyCapabilities() {
        assertNull(AdvertCodec.decode(byteArrayOf(9, 1, 0, 0, 0)))
        assertNull(AdvertCodec.decode(ByteArray(4)))
        val noChannels = AdvertCodec.encode(0, 0, 0)
        assertNull(AdvertCodec.decode(noChannels))
    }

    @Test
    fun gattPacketsRoundTripAndDetectCorruption() {
        val payload = ByteArray(300) { it.toByte() }
        val packet = GattPacket.encode(seq = 7, payload = payload, offset = 10, length = 200)
        val decoded = GattPacket.decode(packet)
        assertEquals(7, decoded?.seq)
        assertArrayEquals(payload.copyOfRange(10, 210), decoded?.body)

        packet[20] = (packet[20].toInt() xor 0xff).toByte()
        assertNull(GattPacket.decode(packet))
        assertNull(GattPacket.decode(ByteArray(4)))
    }

    @Test
    fun channelsAllUniqueAndRankedBleFirst() {
        val channels = LinkChannel.values()
        assertEquals(channels.size, channels.map { it.short }.toSet().size)
        assertEquals(channels.size, channels.map { it.rank }.toSet().size)
        assertTrue(channels.first().ble)
        assertTrue(channels.last().classic)
        // The ladder dials in rank order, so BLE must be tried before classic RFCOMM.
        assertTrue(LinkChannel.BLE_GATT.rank < LinkChannel.RFCOMM_SECURE.rank)
    }

    @Test
    fun deviceInfoReportsAdvertisedChannels() {
        val ble = BtDeviceInfo(
            address = "AA",
            name = "watch",
            bonded = true,
            ble = true,
            supportsL2cap = true,
            supportsGatt = true,
        )
        assertEquals("BLE+GATT+RFCOMM", ble.channelHint)
        assertTrue(ble.supportsL2cap)
        assertFalse(ble.supportsRfcomm)
    }

    @Test
    fun gattPacketSequenceIsIndependentOfPayloadLength() {
        val random = Random(42)
        var seq = 0
        repeat(50) {
            val payload = ByteArray(random.nextInt(240) + 1).also(random::nextBytes)
            val decoded = GattPacket.decode(GattPacket.encode(seq, payload, 0, payload.size))
            assertEquals(seq, decoded?.seq)
            assertArrayEquals(payload, decoded?.body)
            seq++
        }
    }
}

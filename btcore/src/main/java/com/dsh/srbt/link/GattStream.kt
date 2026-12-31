package com.dsh.srbt.link

import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
            if (done.get()) return false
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
            fail("GATT 数据校验失败（CRC/格式错误）")
            return
        }
        if (decoded.seq != expected) {
            fail("GATT 丢包或序号错误（期望 ${expected}，收到 ${decoded.seq}）")
            return
        }
        expected = if (decoded.seq == Int.MAX_VALUE) 0 else decoded.seq + 1
        if (!queue.offer(decoded.body, 5, TimeUnit.SECONDS)) {
            fail("GATT 接收缓冲已满")
        }
    }

    internal fun fail(reason: String) {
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

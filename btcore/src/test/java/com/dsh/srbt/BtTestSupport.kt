package com.dsh.srbt

import com.dsh.srbt.link.LinkStream
import com.dsh.srbt.security.HandshakeIdentity
import com.dsh.srbt.security.PeerAuth
import com.dsh.srbt.security.PeerStore
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.security.KeyPair
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** 内存中的设备信任存储，供认证与握手测试共享。 */
internal class MemoryPeerStore : PeerStore {
    var value: String? = null

    override fun read(): String? = value
    override fun write(value: String) {
        this.value = value
    }
}

/** 握手身份 fixture；密钥默认一次生成，需要固定身份时由调用方传入 KeyPair。 */
internal class TestIdentity(
    override val deviceId: String,
    override val displayName: String = "Test Phone",
    override val model: String = "Test Model",
    val keyPair: KeyPair = PeerAuth.generateKeyPair(),
) : HandshakeIdentity {
    override val publicKey: String = PeerAuth.encodePublicKey(keyPair.public)

    override fun sign(data: ByteArray): String = PeerAuth.sign(keyPair.private, data)
}

/** 双向管道端点，只模拟字节流，不涉及 Android 蓝牙栈。 */
internal class PipedLinkEndpoint : LinkStream {
    val inbox = PipedInputStream(1 shl 16)
    private val outbox = PipedOutputStream()

    override val input: InputStream get() = inbox
    override val output: OutputStream get() = outbox
    override val remoteAddress: String = "00:11:22:33:44:55"

    override fun close() {
        runCatching { outbox.close() }
        runCatching { inbox.close() }
    }

    fun wireTo(other: PipedLinkEndpoint) {
        outbox.connect(other.inbox)
    }
}

internal fun pipedEndpoints(): Pair<PipedLinkEndpoint, PipedLinkEndpoint> {
    val left = PipedLinkEndpoint()
    val right = PipedLinkEndpoint()
    left.wireTo(right)
    right.wireTo(left)
    return left to right
}

internal fun handshakePool(): ExecutorService = Executors.newFixedThreadPool(2)

internal fun <T> await(future: Future<T>): T = try {
    future.get(15, TimeUnit.SECONDS)
} catch (error: ExecutionException) {
    throw AssertionError("handshake threw instead of returning a result", error.cause)
}

internal fun awaitFailure(future: Future<*>): Throwable {
    try {
        future.get(15, TimeUnit.SECONDS)
    } catch (error: ExecutionException) {
        return error.cause ?: error
    }
    throw AssertionError("expected the handshake to fail")
}

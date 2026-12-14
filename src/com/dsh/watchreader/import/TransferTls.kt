package com.dsh.watchreader.imports

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * 为局域网传书服务生成一次性、设备本机的自签 TLS 证书。
 *
 * 证书和私钥只存在于本次服务进程内，不写盘、不跨会话复用：即使设备被拿来
 * 做长时间监听，旧的会话密钥和证书也不会被下一个传书会话继承。浏览器会把它
 * 标成自签证书（首次需要手动确认），但 TLS 能阻止同网段被动抓包直接拿到
 * 令牌、书籍和阅读数据，也能让中间人无法在没有告警的情况下替换页面。
 *
 * 不依赖 Android 或 BouncyCastle；手写最小的 X.509 DER 编码，Host JVM 与
 * Android 走同一条路径。EC P-256 + SHA-256 足够小且生成快。
 */
internal object TransferTls {
    private const val KEY_ALIAS = "summer-read-transfer"
    private val STORE_PASSWORD = charArrayOf('s', 'r', 't', 'l', 's', '0', '1')

    @JvmStatic
    fun newContext(hostAddress: String?): SSLContext {
        val random = SecureRandom()
        val keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), random)
        }.generateKeyPair()
        val certDer = selfSignedCertificate(keys.public.encoded, keys.private, hostAddress, random)
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate

        val store = KeyStore.getInstance("PKCS12")
        store.load(null, STORE_PASSWORD)
        store.setKeyEntry(KEY_ALIAS, keys.private, STORE_PASSWORD, arrayOf(certificate))
        val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        factory.init(store, STORE_PASSWORD)
        val context = SSLContext.getInstance("TLS")
        context.init(factory.keyManagers, null, random)
        return context
    }

    private fun selfSignedCertificate(
        publicKeyDer: ByteArray,
        privateKey: java.security.PrivateKey,
        hostAddress: String?,
        random: SecureRandom,
    ): ByteArray {
        val algorithm = sequence(oid(1, 2, 840, 10045, 4, 3, 2))
        val issuer = name("SummerRead")
        val now = System.currentTimeMillis()
        val validity = sequence(utcTime(now - HOUR_MS), utcTime(now + YEAR_MS))
        val serial = BigInteger(64, random).let { if (it.signum() <= 0) BigInteger.ONE else it }
        val tbs = sequence(
            // version [0] EXPLICIT INTEGER 2
            tagged(0xA0, integer(BigInteger.valueOf(2))),
            integer(serial),
            algorithm,
            issuer,
            validity,
            issuer,
            publicKeyDer,
            extensions(hostAddress),
        )
        val signature = Signature.getInstance("SHA256withECDSA").apply {
            initSign(privateKey)
            update(tbs)
        }.sign()
        return sequence(tbs, algorithm, bitString(signature))
    }

    private fun name(commonName: String): ByteArray =
        sequence(set(sequence(oid(2, 5, 4, 3), utf8(commonName))))

    private fun extensions(hostAddress: String?): ByteArray {
        val names = ArrayList<ByteArray>()
        names.add(tagged(0x82, "localhost".toByteArray(Charsets.US_ASCII)))
        if (hostAddress != null) {
            runCatching { InetAddress.getByName(hostAddress).address }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?.let { names.add(tagged(0x87, it)) }
        }
        // 127.0.0.1 让本机验证和测试也能匹配；不存在时也不影响自签警告流程。
        names.add(tagged(0x87, byteArrayOf(127, 0, 0, 1)))
        val subjectAltName = sequence(*names.toTypedArray())
        val san = extension(oid(2, 5, 29, 17), critical = false, value = subjectAltName)
        // BasicConstraints: CA=false，避免浏览器把这张叶子证书当作签发者证书。
        val basic = extension(oid(2, 5, 29, 19), critical = true, value = sequence())
        // KeyUsage: digitalSignature(0) 对应第一字节最高位。
        val keyUsage = extension(
            oid(2, 5, 29, 15),
            critical = true,
            value = tagged(0x03, byteArrayOf(7, 0x80.toByte())),
        )
        // ExtendedKeyUsage: serverAuth，现代浏览器要求服务端证书明确可做 TLS 服务端。
        val extended = extension(
            oid(2, 5, 29, 37),
            critical = false,
            value = sequence(oid(1, 3, 6, 1, 5, 5, 7, 3, 1)),
        )
        return tagged(0xA3, sequence(san, basic, keyUsage, extended))
    }

    private fun extension(oidBytes: ByteArray, critical: Boolean, value: ByteArray): ByteArray =
        if (critical) {
            sequence(oidBytes, tagged(0x01, byteArrayOf(0xFF.toByte())), octetString(value))
        } else {
            sequence(oidBytes, octetString(value))
        }

    private fun oid(vararg arcs: Int): ByteArray {
        val content = ByteArrayOutputStream()
        content.write(arcs[0] * 40 + arcs[1])
        for (index in 2 until arcs.size) {
            var value = arcs[index]
            val stack = ArrayDeque<Int>()
            stack.addFirst(value and 0x7F)
            value = value ushr 7
            while (value > 0) {
                stack.addFirst((value and 0x7F) or 0x80)
                value = value ushr 7
            }
            while (stack.isNotEmpty()) content.write(stack.removeFirst())
        }
        return tagged(0x06, content.toByteArray())
    }

    private fun integer(value: BigInteger): ByteArray = tagged(0x02, value.toByteArray())

    private fun octetString(value: ByteArray): ByteArray = tagged(0x04, value)

    private fun utf8(value: String): ByteArray = tagged(0x0C, value.toByteArray(Charsets.UTF_8))

    private fun bitString(value: ByteArray): ByteArray = tagged(0x03, byteArrayOf(0) + value)

    private fun utcTime(millis: Long): ByteArray {
        val format = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return tagged(0x17, format.format(Date(millis)).toByteArray(Charsets.US_ASCII))
    }

    private fun sequence(vararg parts: ByteArray): ByteArray = tagged(0x30, concat(parts))

    private fun set(vararg parts: ByteArray): ByteArray = tagged(0x31, concat(parts))

    private fun concat(parts: Array<out ByteArray>): ByteArray {
        val size = parts.sumOf { it.size }
        val output = ByteArray(size)
        var offset = 0
        for (part in parts) {
            System.arraycopy(part, 0, output, offset, part.size)
            offset += part.size
        }
        return output
    }

    private fun tagged(tag: Int, content: ByteArray): ByteArray {
        val output = ByteArrayOutputStream(1 + 5 + content.size)
        output.write(tag)
        var length = content.size
        if (length < 128) {
            output.write(length)
        } else {
            val bytes = ArrayList<Int>(4)
            while (length > 0) {
                bytes.add(0, length and 0xFF)
                length = length ushr 8
            }
            output.write(0x80 or bytes.size)
            for (byte in bytes) output.write(byte)
        }
        output.write(content)
        return output.toByteArray()
    }

    private const val HOUR_MS = 60L * 60L * 1000L
    private const val YEAR_MS = 365L * 24L * 60L * 60L * 1000L
}

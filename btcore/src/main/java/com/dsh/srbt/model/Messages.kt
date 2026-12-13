package com.dsh.srbt.model

import com.dsh.srbt.link.BtProtocolException
import com.dsh.srbt.security.PeerAuth
import java.nio.ByteBuffer
import java.util.UUID
import org.json.JSONException
import org.json.JSONObject

object MessageType {
    const val HELLO = 1
    const val HELLO_ACK = 2
    const val PING = 3
    const val PONG = 4
    const val TEXT = 5
    const val BUSY = 6
    const val ERROR = 7

    const val OFFER = 10
    const val ACCEPT = 11
    const val REJECT = 12
    const val CHUNK = 20
    const val ACK = 21
    const val DONE = 22
    const val VERIFIED = 23
    const val CANCEL = 24
    const val PAUSE = 25

    // Application-layer secure session handshake. Old peers reject these as unknown
    // frame types only if they are sent before negotiation; this build sends them only
    // after both sides prove identity support.
    const val SECURE_KEY = 30
    const val SECURE_FINISH = 31
}

data class Hello(
    val protocol: Int,
    val deviceId: String,
    val name: String,
    val model: String,
    val app: String,
    val role: String,
    /** 长期身份公钥；旧版对端不会发送，解析端按 legacy 处理。 */
    val identityKey: String? = null,
    val authNonce: String? = null,
    val authSig: String? = null,
)

data class TextMessage(val id: String, val text: String, val sentAt: Long)

data class FileOffer(
    val taskId: String,
    val fileName: String,
    val size: Long,
    val sha256: String,
    val chunkSize: Int,
    val mime: String,
)

data class FileAccept(
    val taskId: String,
    val offset: Long,
    val chunkSize: Int,
    val window: Int,
)

data class AckMessage(
    val taskId: String,
    val seq: Int,
    val offset: Long,
    val window: Int,
)

data class VerifiedMessage(
    val taskId: String,
    val ok: Boolean,
    val savedName: String?,
    val sha256: String?,
    val reason: String?,
)

data class ChunkPayload(
    val taskId: String,
    val seq: Int,
    val offset: Long,
    val data: ByteArray,
)

data class SecureKeyMessage(
    val publicKey: String,
    val random: String,
    val signature: String,
)

data class SecureFinishMessage(val mac: String)

/** JSON and binary payload codecs. Every parser validates ranges before the caller acts. */
object Messages {
    fun encodeHello(hello: Hello): ByteArray = JSONObject()
        .put("protocol", hello.protocol)
        .put("deviceId", hello.deviceId)
        .put("name", hello.name.take(96))
        .put("model", hello.model.take(96))
        .put("app", hello.app.take(64))
        .put("role", hello.role)
        .apply {
            hello.identityKey?.let { put("identityKey", it) }
            hello.authNonce?.let { put("authNonce", it) }
            hello.authSig?.let { put("authSig", it) }
        }
        .toString().toByteArray(Charsets.UTF_8)

    fun parseHello(payload: ByteArray): Hello {
        val json = json(payload)
        val protocol = json.optInt("protocol", -1)
        val deviceId = string(json, "deviceId")
        if (deviceId.length !in 4..128) throw BtProtocolException("bad device id")
        val role = string(json, "role")
        if (role != BtConstants.ROLE_DIALER && role != BtConstants.ROLE_RESPONDER) {
            throw BtProtocolException("bad role")
        }
        val identityKey = nullableString(json, "identityKey")?.takeIf {
            it.length <= PeerAuth.MAX_PUBLIC_KEY_CHARS
        }
        val authNonce = nullableString(json, "authNonce")?.takeIf(PeerAuth::validNonce)
        val authSig = nullableString(json, "authSig")?.takeIf {
            it.length <= PeerAuth.MAX_SIGNATURE_CHARS
        }
        return Hello(
            protocol = protocol,
            deviceId = deviceId,
            name = string(json, "name").take(96),
            model = string(json, "model").take(96),
            app = string(json, "app").take(64),
            role = role,
            identityKey = identityKey,
            authNonce = authNonce,
            authSig = authSig,
        )
    }

    fun encodeText(message: TextMessage): ByteArray = JSONObject()
        .put("id", message.id)
        .put("text", message.text)
        .put("sentAt", message.sentAt)
        .toString().toByteArray(Charsets.UTF_8)

    fun parseText(payload: ByteArray): TextMessage {
        val json = json(payload)
        val text = string(json, "text")
        if (text.toByteArray(Charsets.UTF_8).size > BtConstants.MAX_TEXT_BYTES) {
            throw BtProtocolException("text too large")
        }
        return TextMessage(string(json, "id"), text, json.optLong("sentAt", 0L))
    }

    fun encodeOffer(offer: FileOffer): ByteArray = JSONObject()
        .put("taskId", offer.taskId)
        .put("fileName", offer.fileName.take(255))
        .put("size", offer.size)
        .put("sha256", offer.sha256)
        .put("chunkSize", offer.chunkSize)
        .put("mime", offer.mime.take(96))
        .toString().toByteArray(Charsets.UTF_8)

    fun parseOffer(payload: ByteArray): FileOffer {
        val json = json(payload)
        val offer = FileOffer(
            taskId = uuidString(json, "taskId"),
            fileName = string(json, "fileName").take(255),
            size = json.optLong("size", -1L),
            sha256 = string(json, "sha256").lowercase(),
            chunkSize = json.optInt("chunkSize", BtConstants.CHUNK_SIZE),
            mime = json.optString("mime", "application/octet-stream").take(96),
        )
        if (offer.fileName.isBlank()) throw BtProtocolException("empty file name")
        if (offer.size < 0 || offer.size > BtConstants.MAX_FILE_BYTES) {
            throw BtProtocolException("file size out of range")
        }
        if (!offer.sha256.matches(Regex("[0-9a-f]{64}"))) throw BtProtocolException("bad sha256")
        if (offer.chunkSize !in BtConstants.MIN_CHUNK_SIZE..BtConstants.MAX_CHUNK_SIZE) {
            throw BtProtocolException("bad chunk size")
        }
        return offer
    }

    fun encodeAccept(accept: FileAccept): ByteArray = JSONObject()
        .put("taskId", accept.taskId)
        .put("offset", accept.offset)
        .put("chunkSize", accept.chunkSize)
        .put("window", accept.window)
        .toString().toByteArray(Charsets.UTF_8)

    fun parseAccept(payload: ByteArray): FileAccept {
        val json = json(payload)
        return FileAccept(
            taskId = uuidString(json, "taskId"),
            offset = json.optLong("offset", -1L),
            chunkSize = json.optInt("chunkSize", BtConstants.CHUNK_SIZE),
            window = json.optInt("window", BtConstants.WINDOW_CHUNKS),
        ).also {
            if (it.offset < 0) throw BtProtocolException("bad resume offset")
            if (it.chunkSize !in BtConstants.MIN_CHUNK_SIZE..BtConstants.MAX_CHUNK_SIZE) {
                throw BtProtocolException("bad accept chunk size")
            }
            if (it.window !in 1..64) throw BtProtocolException("bad window")
        }
    }

    fun encodeAck(ack: AckMessage): ByteArray = JSONObject()
        .put("taskId", ack.taskId)
        .put("seq", ack.seq)
        .put("offset", ack.offset)
        .put("window", ack.window)
        .toString().toByteArray(Charsets.UTF_8)

    fun parseAck(payload: ByteArray): AckMessage {
        val json = json(payload)
        return AckMessage(
            taskId = uuidString(json, "taskId"),
            seq = json.optInt("seq", -1),
            offset = json.optLong("offset", -1L),
            window = json.optInt("window", BtConstants.WINDOW_CHUNKS),
        ).also {
            if (it.seq < 0 || it.offset < 0) throw BtProtocolException("bad ack")
            if (it.window !in 0..64) throw BtProtocolException("bad window")
        }
    }

    fun encodeChunk(taskId: String, seq: Int, offset: Long, data: ByteArray): ByteArray {
        val uuid = UUID.fromString(taskId)
        return ByteBuffer.allocate(32 + data.size)
            .putLong(uuid.mostSignificantBits)
            .putLong(uuid.leastSignificantBits)
            .putInt(seq)
            .putLong(offset)
            .putInt(data.size)
            .put(data)
            .array()
    }

    fun parseChunk(payload: ByteArray): ChunkPayload {
        if (payload.size < 32) throw BtProtocolException("short chunk")
        val buffer = ByteBuffer.wrap(payload)
        val uuid = UUID(buffer.long, buffer.long)
        val seq = buffer.int
        val offset = buffer.long
        val length = buffer.int
        if (length < 0 || length > BtConstants.MAX_FRAME_BYTES || payload.size != 32 + length) {
            throw BtProtocolException("bad chunk length")
        }
        if (seq < 0 || offset < 0 || offset > BtConstants.MAX_FILE_BYTES) {
            throw BtProtocolException("bad chunk offset")
        }
        val data = ByteArray(length)
        buffer.get(data)
        return ChunkPayload(uuid.toString(), seq, offset, data)
    }

    fun encodeDone(taskId: String, sha256: String): ByteArray =
        JSONObject().put("taskId", taskId).put("sha256", sha256).toString().toByteArray(Charsets.UTF_8)

    fun parseDone(payload: ByteArray): Pair<String, String> {
        val json = json(payload)
        return uuidString(json, "taskId") to string(json, "sha256").lowercase()
    }

    fun encodeVerified(verified: VerifiedMessage): ByteArray {
        val json = JSONObject()
            .put("taskId", verified.taskId)
            .put("ok", verified.ok)
        verified.savedName?.let { json.put("savedName", it) }
        verified.sha256?.let { json.put("sha256", it) }
        verified.reason?.let { json.put("reason", it) }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    fun parseVerified(payload: ByteArray): VerifiedMessage {
        val json = json(payload)
        return VerifiedMessage(
            taskId = uuidString(json, "taskId"),
            ok = json.optBoolean("ok", false),
            savedName = nullableString(json, "savedName"),
            sha256 = nullableString(json, "sha256"),
            reason = nullableString(json, "reason"),
        )
    }

    fun encodeSecureKey(message: SecureKeyMessage): ByteArray = JSONObject()
        .put("key", message.publicKey)
        .put("random", message.random)
        .put("sig", message.signature)
        .toString().toByteArray(Charsets.UTF_8)

    fun parseSecureKey(payload: ByteArray): SecureKeyMessage {
        val json = json(payload)
        return SecureKeyMessage(
            publicKey = string(json, "key").takeIf { it.length <= PeerAuth.MAX_PUBLIC_KEY_CHARS }
                ?: throw BtProtocolException("bad secure key"),
            random = string(json, "random").takeIf(PeerAuth::validNonce)
                ?: throw BtProtocolException("bad secure random"),
            signature = string(json, "sig").takeIf { it.length <= PeerAuth.MAX_SIGNATURE_CHARS }
                ?: throw BtProtocolException("bad secure signature"),
        )
    }

    fun encodeSecureFinish(message: SecureFinishMessage): ByteArray =
        JSONObject().put("mac", message.mac.take(128)).toString().toByteArray(Charsets.UTF_8)

    fun parseSecureFinish(payload: ByteArray): SecureFinishMessage {
        val json = json(payload)
        val mac = string(json, "mac")
        if (mac.length !in 20..128) throw BtProtocolException("bad secure finish")
        return SecureFinishMessage(mac)
    }

    fun encodeReject(taskId: String, reason: String): ByteArray =
        JSONObject().put("taskId", taskId).put("reason", reason.take(160))
            .toString().toByteArray(Charsets.UTF_8)

    fun parseReject(payload: ByteArray): Pair<String, String> {
        val json = json(payload)
        return uuidString(json, "taskId") to json.optString("reason", "接收方拒绝")
    }

    fun encodeCancel(taskId: String, reason: String): ByteArray =
        JSONObject().put("taskId", taskId).put("reason", reason.take(160))
            .toString().toByteArray(Charsets.UTF_8)

    fun parseCancel(payload: ByteArray): Pair<String, String> {
        val json = json(payload)
        return uuidString(json, "taskId") to json.optString("reason", "已取消")
    }

    fun encodeBusy(reason: String): ByteArray =
        JSONObject().put("reason", reason.take(160)).toString().toByteArray(Charsets.UTF_8)

    fun parseReason(payload: ByteArray): String = runCatching {
        json(payload).optString("reason", "")
    }.getOrDefault("")

    fun parseError(payload: ByteArray): String = runCatching {
        val json = json(payload)
        val code = json.optString("code", "")
        val message = json.optString("message", "")
        if (message.isBlank()) "错误 $code" else message
    }.getOrDefault("未知错误")

    fun encodeError(code: String, message: String): ByteArray =
        JSONObject().put("code", code.take(40)).put("message", message.take(200))
            .toString().toByteArray(Charsets.UTF_8)

    private fun json(payload: ByteArray): JSONObject {
        if (payload.size > BtConstants.MAX_FRAME_BYTES) throw BtProtocolException("payload too large")
        return try {
            JSONObject(String(payload, Charsets.UTF_8))
        } catch (_: JSONException) {
            throw BtProtocolException("bad json payload")
        }
    }

    private fun nullableString(json: JSONObject, name: String): String? =
        if (!json.has(name) || json.isNull(name)) null
        else json.optString(name, "").takeIf { it.isNotEmpty() }

    private fun string(json: JSONObject, name: String): String {
        val value = json.optString(name, "")
        if (value.isEmpty()) throw BtProtocolException("missing $name")
        return value
    }

    private fun uuidString(json: JSONObject, name: String): String {
        val value = string(json, name)
        return try {
            UUID.fromString(value).toString()
        } catch (_: IllegalArgumentException) {
            throw BtProtocolException("bad task id")
        }
    }
}

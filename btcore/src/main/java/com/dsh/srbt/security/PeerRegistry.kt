package com.dsh.srbt.security

import org.json.JSONObject

/** 对端身份的可信状态；只有 TRUSTED 才能进入自动接收。 */
internal enum class PeerTrust {
    NEW,
    UNVERIFIED,
    TRUSTED,
    REVOKED,
    IDENTITY_CHANGED,
}

/** 便于 JVM 测试的持久化抽象；生产实现是 SharedPreferences。 */
internal interface PeerStore {
    fun read(): String?
    fun write(value: String)
}

internal class SharedPreferencesPeerStore(
    private val prefs: android.content.SharedPreferences,
) : PeerStore {
    override fun read(): String? = prefs.getString(KEY, null)
    override fun write(value: String) {
        prefs.edit().putString(KEY, value).apply()
    }

    private companion object {
        const val KEY = "peers.v1"
    }
}

/**
 * 可信设备注册表。
 *
 * - 首次见到的设备记录其长期公钥，但标记为未确认；只有用户接受文件/显式确认后
 *   才 trust。
 * - 同一 deviceId 换公钥视为身份变化，直接拒绝，不静默覆盖。
 * - revoke 后保留吊销墓碑，后续握手拒绝。
 * - deviceId 只是索引，公钥才是身份凭证。
 */
internal class PeerRegistry(private val store: PeerStore) {
    private data class Record(
        val deviceId: String,
        val publicKey: String,
        var name: String,
        var trusted: Boolean,
        var revoked: Boolean,
        var updatedAt: Long,
    )

    private val lock = Any()

    fun evaluate(deviceId: String, publicKey: String, name: String, now: Long = System.currentTimeMillis()): PeerTrust =
        synchronized(lock) {
            val peers = load()
            val current = peers[deviceId]
            if (current == null) {
                if (peers.size >= MAX_PEERS) {
                    // 已撤销的墓碑和被用户确认过的设备不能淘汰；优先清掉最久没出现的
                    // 未确认设备，避免附近设备刷满注册表后让新的合法配对永远失败。
                    val expired = peers.values
                        .filter { !it.trusted && !it.revoked }
                        .minByOrNull { it.updatedAt }
                        ?: return@synchronized PeerTrust.IDENTITY_CHANGED
                    peers.remove(expired.deviceId)
                }
                peers[deviceId] = Record(
                    deviceId = deviceId,
                    publicKey = publicKey,
                    name = name.take(96),
                    trusted = false,
                    revoked = false,
                    updatedAt = now,
                )
                save(peers)
                return@synchronized PeerTrust.NEW
            }
            if (current.revoked) return@synchronized PeerTrust.REVOKED
            if (current.publicKey != publicKey) return@synchronized PeerTrust.IDENTITY_CHANGED
            current.name = name.take(96)
            current.updatedAt = now
            save(peers)
            if (current.trusted) PeerTrust.TRUSTED else PeerTrust.UNVERIFIED
        }

    fun trust(deviceId: String, now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val peers = load()
        val record = peers[deviceId] ?: return@synchronized false
        if (record.revoked) return@synchronized false
        record.trusted = true
        record.updatedAt = now
        save(peers)
        true
    }

    fun revoke(deviceId: String, now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val peers = load()
        val record = peers[deviceId] ?: return@synchronized false
        record.trusted = false
        record.revoked = true
        record.updatedAt = now
        save(peers)
        true
    }

    fun isTrusted(deviceId: String): Boolean = synchronized(lock) {
        load()[deviceId]?.let { !it.revoked && it.trusted } == true
    }

    fun isRevoked(deviceId: String): Boolean = synchronized(lock) {
        load()[deviceId]?.revoked == true
    }

    fun recordName(deviceId: String): String? = synchronized(lock) {
        load()[deviceId]?.name
    }

    private fun load(): MutableMap<String, Record> {
        val result = LinkedHashMap<String, Record>()
        val raw = store.read() ?: return result
        try {
            val root = JSONObject(raw)
            val peers = root.optJSONObject("peers") ?: return result
            val keys = peers.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                if (id.length !in 4..128) continue
                val item = peers.optJSONObject(id) ?: continue
                val publicKey = item.optString("publicKey", "")
                if (!validPublicKey(publicKey)) continue
                result[id] = Record(
                    deviceId = id,
                    publicKey = publicKey,
                    name = item.optString("name", "").take(96),
                    trusted = item.optBoolean("trusted", false),
                    revoked = item.optBoolean("revoked", false),
                    updatedAt = item.optLong("updatedAt", 0L),
                )
            }
        } catch (_: Exception) {
            // 损坏的注册表不能把陌生设备提升为可信；按空表处理，设备回到 NEW/未确认。
        }
        return result
    }

    private fun save(peers: Map<String, Record>) {
        val root = JSONObject()
        val values = JSONObject()
        for (record in peers.values.sortedBy { it.deviceId }) {
            values.put(record.deviceId, JSONObject()
                .put("publicKey", record.publicKey)
                .put("name", record.name)
                .put("trusted", record.trusted)
                .put("revoked", record.revoked)
                .put("updatedAt", record.updatedAt))
        }
        root.put("version", 1).put("peers", values)
        store.write(root.toString())
    }

    private fun validPublicKey(value: String): Boolean =
        value.isNotBlank() && value.length <= PeerAuth.MAX_PUBLIC_KEY_CHARS

    private companion object {
        const val MAX_PEERS = 256
    }
}

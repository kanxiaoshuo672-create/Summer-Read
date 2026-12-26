package com.dsh.watchreader.data.preferences

import android.content.SharedPreferences
import java.security.MessageDigest

/**
 * 旧版按书名统计到 bookId 的幂等迁移。
 *
 * 每条旧键都有独立 ledger，ledger 与目标统计在同一事务写入；只有全部新数据
 * 写入并验证后，才单独写入迁移完成标记。旧键始终保留，迁移失败可无限次安全
 * 重跑。本类只负责迁移，不参与日常写入或查询。
 */
internal class ReadingStatisticsMigration(
    private val access: PreferenceAccess,
    private val identities: BookIdentityStore,
) {
    /**
     * 旧版按书名统计迁移到 bookId。每条旧键都有独立 ledger，ledger 与目标统计
     * 在同一事务写入；只有全部新数据写入并验证后，才单独写入迁移完成标记。
     * 旧键始终保留，迁移失败可无限次安全重跑。
     */
    fun migrateLegacy(knownBooks: Set<String> = emptySet()): Boolean {
        val targetIds = HashMap<String, String>()
        val entries = access.read { prefs -> collectLegacyEntries(prefs, knownBooks, targetIds) }
        if (entries.isEmpty()) return true
        // 先确保展示标题存在；这不是统计身份，失败不阻断后续统计迁移。
        for ((name, id) in targetIds) {
            if (identities.titleOf(id).isNullOrBlank()) {
                identities.setTitle(id, if (id.startsWith(LEGACY_PREFIX)) "历史汇总：$name" else name)
            }
        }
        val marker = access.read { prefs ->
            prefs.getBoolean(ReadingPreferenceKeys.STATS_IDENTITY_MIGRATION, false)
        }
        val hasUnapplied = access.read { prefs ->
            entries.any { !prefs.getBoolean(ReadingPreferenceKeys.LEGACY_MIGRATED_PREFIX + it.legacyKey, false) }
        }
        if (!hasUnapplied) {
            if (marker) return true
            if (!verifyMigration(entries)) return false
            return access.transaction { _, editor ->
                editor.putBoolean(ReadingPreferenceKeys.STATS_IDENTITY_MIGRATION, true)
            }
        }
        var pending = false
        val committed = access.transaction { prefs, editor ->
            val targetBooks = LinkedHashMap<String, Long>()
            val targetDaySeconds = LinkedHashMap<Pair<String, String>, Long>()
            val targetDayProgress = LinkedHashMap<Pair<String, String>, Long>()
            val targetLastPercent = LinkedHashMap<String, Int>()
            for (entry in entries) {
                val ledger = ReadingPreferenceKeys.LEGACY_MIGRATED_PREFIX + entry.legacyKey
                if (prefs.getBoolean(ledger, false)) continue
                pending = true
                when (entry.kind) {
                    LegacyKind.BOOK_SECONDS -> {
                        targetBooks[entry.targetId] = (targetBooks[entry.targetId] ?: 0L) + entry.value
                    }
                    LegacyKind.DAY_SECONDS -> {
                        val key = entry.date to entry.targetId
                        targetDaySeconds[key] = (targetDaySeconds[key] ?: 0L) + entry.value
                    }
                    LegacyKind.DAY_PROGRESS -> {
                        val key = entry.date to entry.targetId
                        targetDayProgress[key] = (targetDayProgress[key] ?: 0L) + entry.value
                    }
                    LegacyKind.LAST_PERCENT -> {
                        val current = targetLastPercent[entry.targetId]
                        if (current == null || entry.value > current) targetLastPercent[entry.targetId] = entry.value
                    }
                }
                editor.putBoolean(ledger, true)
            }
            for ((id, add) in targetBooks) {
                val key = ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + id
                val current = prefs.getInt(key, 0).coerceAtLeast(0)
                editor.putInt(key, safeAdd(current, add))
            }
            for ((key, add) in targetDaySeconds) {
                val statKey = ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX + key.first + "|" + key.second
                editor.putInt(statKey, safeAdd(prefs.getInt(statKey, 0).coerceAtLeast(0), add))
            }
            for ((key, add) in targetDayProgress) {
                val statKey = ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX + key.first + "|" + key.second
                editor.putInt(statKey, safeAdd(prefs.getInt(statKey, 0).coerceAtLeast(0), add))
            }
            for ((id, percent) in targetLastPercent) {
                val statKey = ReadingPreferenceKeys.BOOK_ID_LAST_PERCENT_PREFIX + id
                if (!prefs.contains(statKey)) editor.putInt(statKey, percent)
            }
        }
        if (!committed) return false
        if (!pending && marker) return true
        if (!verifyMigration(entries)) return false
        return access.transaction { _, editor ->
            editor.putBoolean(ReadingPreferenceKeys.STATS_IDENTITY_MIGRATION, true)
        }
    }

    private fun collectLegacyEntries(
        prefs: SharedPreferences,
        knownBooks: Set<String>,
        targetIds: MutableMap<String, String>,
    ): List<LegacyEntry> {
        val result = ArrayList<LegacyEntry>()
        for ((key, value) in prefs.all.entries.sortedBy { it.key }) {
            if (value !is Int) continue
            when {
                key.startsWith(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX) && value >= 0 -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_SECONDS_PREFIX.length)
                    if (name.isNotEmpty()) {
                        result.add(
                            LegacyEntry(
                                LegacyKind.BOOK_SECONDS, key, name, "", value,
                                targetId(name, knownBooks, targetIds),
                            ),
                        )
                    }
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX) && value in 0..100 -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_LAST_PERCENT_PREFIX.length)
                    if (name.isNotEmpty()) {
                        result.add(
                            LegacyEntry(
                                LegacyKind.LAST_PERCENT, key, name, "", value,
                                targetId(name, knownBooks, targetIds),
                            ),
                        )
                    }
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX) && value >= 0 -> {
                    val entry = ReadingStatisticsParsing.parseDayBook(
                        key, ReadingPreferenceKeys.DAY_BOOK_SECONDS_PREFIX,
                    )
                    if (entry != null) {
                        result.add(
                            LegacyEntry(
                                LegacyKind.DAY_SECONDS, key, entry.second, entry.first, value,
                                targetId(entry.second, knownBooks, targetIds),
                            ),
                        )
                    }
                }
                key.startsWith(ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX) && value >= 0 -> {
                    val entry = ReadingStatisticsParsing.parseDayBook(
                        key, ReadingPreferenceKeys.DAY_BOOK_PROGRESS_PREFIX,
                    )
                    if (entry != null) {
                        result.add(
                            LegacyEntry(
                                LegacyKind.DAY_PROGRESS, key, entry.second, entry.first, value,
                                targetId(entry.second, knownBooks, targetIds),
                            ),
                        )
                    }
                }
            }
        }
        return result
    }

    private fun targetId(name: String, knownBooks: Set<String>, cache: MutableMap<String, String>): String =
        cache.getOrPut(name) {
            identities.idOf(name)?.let { return@getOrPut it }
            if (name in knownBooks) {
                identities.idFor(name) ?: legacyId(name)
            } else {
                legacyId(name)
            }
        }

    private fun verifyMigration(entries: List<LegacyEntry>): Boolean {
        val books = HashMap<String, Long>()
        val days = HashMap<Pair<String, String>, Long>()
        val progress = HashMap<Pair<String, String>, Long>()
        for (entry in entries) {
            when (entry.kind) {
                LegacyKind.BOOK_SECONDS -> books[entry.targetId] = (books[entry.targetId] ?: 0L) + entry.value
                LegacyKind.DAY_SECONDS ->
                    days[entry.date to entry.targetId] = (days[entry.date to entry.targetId] ?: 0L) + entry.value
                LegacyKind.DAY_PROGRESS ->
                    progress[entry.date to entry.targetId] = (progress[entry.date to entry.targetId] ?: 0L) + entry.value
                LegacyKind.LAST_PERCENT -> Unit
            }
        }
        return access.read { prefs ->
            books.all { (id, expected) ->
                prefs.getInt(ReadingPreferenceKeys.BOOK_ID_SECONDS_PREFIX + id, 0) >= expected
            } &&
                days.all { (key, expected) ->
                    prefs.getInt(ReadingPreferenceKeys.BOOK_ID_DAY_SECONDS_PREFIX + key.first + "|" + key.second, 0) >= expected
                } &&
                progress.all { (key, expected) ->
                    prefs.getInt(ReadingPreferenceKeys.BOOK_ID_DAY_PROGRESS_PREFIX + key.first + "|" + key.second, 0) >= expected
                }
        }
    }

    private fun safeAdd(current: Int, add: Long): Int =
        (current.toLong() + add).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    private fun legacyId(name: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(name.toByteArray(Charsets.UTF_8))
        return LEGACY_PREFIX + digest.take(16).joinToString("") { "%02x".format(it) }
    }

    private enum class LegacyKind { BOOK_SECONDS, DAY_SECONDS, DAY_PROGRESS, LAST_PERCENT }

    private data class LegacyEntry(
        val kind: LegacyKind,
        val legacyKey: String,
        val name: String,
        val date: String,
        val value: Int,
        val targetId: String,
    )

    private companion object {
        const val LEGACY_PREFIX = "legacy:"
    }
}

package com.dsh.watchreader.data.preferences

import java.util.UUID

/** 当前书籍文件与用于重命名识别的轻量指纹；指纹不参与统计累计。 */
internal data class BookIdentityScan(
    val name: String,
    val fingerprint: String,
)

/**
 * 稳定的书籍身份登记表。
 *
 * 统计只能使用 bookId；书名（文件名）只是一层可更新的展示与查找别名。
 * bookId 一旦分配就永久保留：改名时通过内容指纹复用原 id，删除书籍只移除
 * 当前别名，不删除统计及历史标题。
 */
internal class BookIdentityStore(
    private val access: PreferenceAccess,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    fun idOf(name: String): String? = access.read { prefs ->
        prefs.getString(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + name, null)
            ?.takeIf(::validId)
    }

    /** 生成一个尚未落盘的候选 id；调用方可在自己的事务里原子地绑定它。 */
    fun freshId(): String? = newId().takeIf(::validId)

    /** 取不到可用 id 时返回 null，调用方必须保留待结算数据并稍后重试。 */
    fun idFor(name: String): String? {
        if (name.isBlank() || name.length > LimitsBookName) return null
        idOf(name)?.let { return it }
        val generated = newId().takeIf(::validId) ?: return null
        val (resolved, committed) = access.transactionResult { prefs, editor ->
            val existing = prefs.getString(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + name, null)
            if (existing != null && validId(existing)) {
                existing
            } else {
                editor.putString(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + name, generated)
                editor.putString(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + generated, name)
                generated
            }
        }
        if (committed) return resolved
        return access.read { prefs ->
            prefs.getString(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + name, null)
                ?.takeIf(::validId)
        }
    }

    /**
     * 恢复/导入时把书籍名称绑定到指定 id。若本地已有别名，则保留本地绑定并返回它，
     * 调用方用返回值写统计，避免把同一本书分成两份。
     */
    fun bind(name: String, preferredId: String): String? {
        if (name.isBlank() || name.length > LimitsBookName || !validId(preferredId)) return null
        val (resolved, committed) = access.transactionResult { prefs, editor ->
            val existing = prefs.getString(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + name, null)
            if (existing != null && validId(existing)) {
                existing
            } else {
                editor.putString(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + name, preferredId)
                if (!prefs.contains(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + preferredId)) {
                    editor.putString(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + preferredId, name)
                }
                preferredId
            }
        }
        if (committed) return resolved
        return idOf(name)
    }

    /**
     * 打开书籍时按当前文件指纹解析身份：已有别名优先，其次复用唯一匹配的
     * 无别名历史身份，最后才创建新身份。不清理其他书籍的别名。
     */
    fun ensure(name: String, fingerprint: String): String? {
        if (!validName(name)) return null
        idOf(name)?.let { existing ->
            val stored = access.read { prefs ->
                prefs.getString(ReadingPreferenceKeys.BOOK_ID_FINGERPRINT_PREFIX + existing, null)
            }
            if (stored == fingerprint) return existing
            access.transaction { _, editor ->
                editor.putString(ReadingPreferenceKeys.BOOK_ID_FINGERPRINT_PREFIX + existing, fingerprint)
            }
            return existing
        }
        val (resolved, committed) = access.transactionResult { prefs, editor ->
            val existing = prefs.getString(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + name, null)
            if (existing != null && validId(existing)) {
                editor.putString(ReadingPreferenceKeys.BOOK_ID_FINGERPRINT_PREFIX + existing, fingerprint)
                return@transactionResult existing
            }
            val bound = HashSet<String>()
            for ((key, value) in prefs.all) {
                if (key.startsWith(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX) && value is String && validId(value)) {
                    bound.add(value)
                }
            }
            val candidates = ArrayList<String>()
            for ((key, value) in prefs.all) {
                if (!key.startsWith(ReadingPreferenceKeys.BOOK_ID_FINGERPRINT_PREFIX) || value != fingerprint) continue
                val id = key.substring(ReadingPreferenceKeys.BOOK_ID_FINGERPRINT_PREFIX.length)
                if (validId(id) && id !in bound) candidates.add(id)
            }
            val id = if (candidates.size == 1) candidates.first() else newId().takeIf(::validId)
                ?: return@transactionResult null
            editor.putString(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + name, id)
            editor.putString(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + id, name)
            editor.putString(ReadingPreferenceKeys.BOOK_ID_FINGERPRINT_PREFIX + id, fingerprint)
            id
        }
        if (committed && resolved != null) return resolved
        return idOf(name)
    }

    /** 删除书架条目时解除当前文件名别名；统计、标题与指纹继续保留。 */
    fun unlink(name: String): Boolean = access.transaction { _, editor ->
        editor.remove(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + name)
    }

    fun titleOf(id: String): String? = access.read { prefs ->
        prefs.getString(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + id, null)
    }

    /** 只更新展示标题，不改变身份和任何统计记录。 */
    fun setTitle(id: String, title: String): Boolean {
        if (!validId(id) || title.isBlank() || title.length > LimitsBookName) return false
        return access.transaction { _, editor ->
            editor.putString(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + id, title)
        }
    }

    fun titles(): Map<String, String> = access.read { prefs ->
        val result = LinkedHashMap<String, String>()
        for ((key, value) in prefs.all.entries.sortedBy { it.key }) {
            if (!key.startsWith(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX)) continue
            val id = key.substring(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX.length)
            if (validId(id) && value is String && value.isNotBlank()) result[id] = value
        }
        result
    }

    fun bindings(): Map<String, String> = access.read { prefs ->
        val result = LinkedHashMap<String, String>()
        for ((key, value) in prefs.all.entries.sortedBy { it.key }) {
            if (!key.startsWith(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX)) continue
            val name = key.substring(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX.length)
            if (name.isNotEmpty() && value is String && validId(value)) result[name] = value
        }
        result
    }

    /**
     * 用当前文件列表刷新别名。缺少的旧文件名会从别名表移除（历史统计仍保留），
     * 新文件名若与某个已移除身份的指纹唯一匹配，则视为改名并复用原 bookId。
     */
    fun sync(scans: List<BookIdentityScan>): Boolean = access.transaction { prefs, editor ->
        val currentNames = scans.asSequence().map { it.name }.filter(::validName).toHashSet()
        val nameToId = LinkedHashMap<String, String>()
        val idToFingerprint = HashMap<String, String>()
        for ((key, value) in prefs.all) {
            when {
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX) -> {
                    val name = key.substring(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX.length)
                    if (name.isNotEmpty() && value is String && validId(value)) nameToId[name] = value
                }
                key.startsWith(ReadingPreferenceKeys.BOOK_ID_FINGERPRINT_PREFIX) -> {
                    val id = key.substring(ReadingPreferenceKeys.BOOK_ID_FINGERPRINT_PREFIX.length)
                    if (validId(id) && value is String) idToFingerprint[id] = value
                }
            }
        }
        for (name in nameToId.keys.filter { it !in currentNames }) {
            editor.remove(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + name)
            nameToId.remove(name)
        }
        val currentIds = nameToId.values.toHashSet()
        val orphanIdsByFingerprint = idToFingerprint.entries
            .filter { it.key !in currentIds }
            .groupBy({ it.value }, { it.key })
        val used = currentIds.toMutableSet()
        for (scan in scans.sortedBy { it.name }) {
            if (!validName(scan.name)) continue
            val existing = nameToId[scan.name]
            if (existing != null) {
                editor.putString(ReadingPreferenceKeys.BOOK_ID_FINGERPRINT_PREFIX + existing, scan.fingerprint)
                if (!prefs.contains(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + existing)) {
                    editor.putString(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + existing, scan.name)
                }
                continue
            }
            val candidates = orphanIdsByFingerprint[scan.fingerprint]?.filter { it !in used }.orEmpty()
            val id = if (candidates.size == 1) candidates.first() else newId().takeIf(::validId) ?: return@transaction
            editor.putString(ReadingPreferenceKeys.BOOK_ID_BY_NAME_PREFIX + scan.name, id)
            editor.putString(ReadingPreferenceKeys.BOOK_ID_TITLE_PREFIX + id, scan.name)
            editor.putString(ReadingPreferenceKeys.BOOK_ID_FINGERPRINT_PREFIX + id, scan.fingerprint)
            used.add(id)
        }
    }

    private fun validId(value: String): Boolean = value.isNotBlank() && value.length <= MaxIdLength

    private fun validName(value: String): Boolean = value.isNotBlank() && value.length <= LimitsBookName

    private companion object {
        const val LimitsBookName = 512
        const val MaxIdLength = 128
    }
}

package com.dsh.watchreader.data.preferences

import android.content.SharedPreferences

/**
 * Host-JVM SharedPreferences 替身：保留 Android 的“Editor 收集后一次提交”语义，
 * 可注入提交失败，用于验证事务边界和回滚。
 */
internal class FakeSharedPreferences(
    initial: Map<String, Any?> = emptyMap(),
) : SharedPreferences {
    val values = LinkedHashMap<String, Any?>(initial)
    var commits = 0
        private set
    var applies = 0
        private set
    var failNextCommit = false
    var failCommitAt: Int? = null
    var throwNextCommit = false
    var failAllCommits = false

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(values)
    override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? {
        @Suppress("UNCHECKED_CAST")
        val value = values[key] as? Set<String> ?: return defValues
        return LinkedHashSet(value)
    }

    override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
    override fun contains(key: String): Boolean = values.containsKey(key)
    override fun edit(): SharedPreferences.Editor = FakeEditor()

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit

    private inner class FakeEditor : SharedPreferences.Editor {
        private val removals = LinkedHashSet<String>()
        private val puts = LinkedHashMap<String, Any?>()
        private var clear = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { puts[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor =
            apply { puts[key] = values?.toSet() }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply { puts[key] = value }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply { puts[key] = value }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply { puts[key] = value }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply { puts[key] = value }
        override fun remove(key: String): SharedPreferences.Editor = apply { removals.add(key) }
        override fun clear(): SharedPreferences.Editor = apply { clear = true }

        override fun commit(): Boolean {
            commits++
            if (throwNextCommit) {
                throwNextCommit = false
                throw IllegalStateException("injected commit failure")
            }
            if (failAllCommits || failNextCommit || failCommitAt == commits) {
                failNextCommit = false
                return false
            }
            if (clear) values.clear()
            for (key in removals) values.remove(key)
            for ((key, value) in puts) {
                if (value == null) values.remove(key) else values[key] = value
            }
            return true
        }

        override fun apply() {
            applies++
            commit()
        }
    }
}

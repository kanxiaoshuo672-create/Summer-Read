package com.dsh.watchreader.data.preferences

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap

/**
 * 对单个 SharedPreferences 文件的唯一低层访问点。
 *
 * 所有读改写共享同一个 monitor，避免多个 Store 在校验/写入之间交错；需要
 * 多键原子的调用必须走 [transaction]，不能把多次 apply 当成一个事务。
 */
internal class PreferenceAccess(val preferences: SharedPreferences) {
    private val lock = Any()

    fun <T> read(block: (SharedPreferences) -> T): T = synchronized(lock) { block(preferences) }

    /** 读取快照；返回不可变副本，调用方可以在锁外慢慢序列化。 */
    fun snapshot(): Map<String, Any?> = synchronized(lock) { HashMap(preferences.all) }

    /**
     * 在同一个 Editor 中执行写入并 commit，返回是否确认落盘。
     * 失败时调用方必须保留待重试数据，不能假设已经写入。
     */
    fun transaction(block: (SharedPreferences, SharedPreferences.Editor) -> Unit): Boolean = synchronized(lock) {
        val editor = preferences.edit()
        block(preferences, editor)
        editor.commit()
    }

    /** 与 [transaction] 相同的事务边界，同时返回块内计算的结果与提交是否成功。 */
    fun <T> transactionResult(block: (SharedPreferences, SharedPreferences.Editor) -> T): Pair<T, Boolean> =
        synchronized(lock) {
            val editor = preferences.edit()
            val result = block(preferences, editor)
            result to editor.commit()
        }

    fun apply(block: (SharedPreferences.Editor) -> Unit) = synchronized(lock) {
        val editor = preferences.edit()
        block(editor)
        editor.apply()
    }
}

/** 按文件名缓存访问器，保证同一进程内同一个文件只有一把事务锁。 */
internal object PreferenceFiles {
    private val reader = ConcurrentHashMap<String, PreferenceAccess>()

    fun reader(context: Context): PreferenceAccess = access(context, "reader")

    fun access(context: Context, name: String): PreferenceAccess = reader.computeIfAbsent(name) {
        PreferenceAccess(context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE))
    }

    /** 测试或兼容入口：复用同一个文件时仍需传入相同实例。 */
    fun of(preferences: SharedPreferences): PreferenceAccess = PreferenceAccess(preferences)
}

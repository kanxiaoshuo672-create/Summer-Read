package com.dsh.watchreader.data

import android.content.Context
import com.dsh.watchreader.data.preferences.PreferenceAccess
import com.dsh.watchreader.data.preferences.PreferenceFiles
import org.json.JSONArray
import org.json.JSONException

/** 书架视图偏好（搜索词、自定义顺序）；与阅读数据分开存储。 */
internal class ShelfPreferences(private val access: PreferenceAccess) {
    constructor(context: Context) : this(PreferenceFiles.access(context, "library_view_options"))

    var query: String
        get() = access.read { it.getString("library_view_search_query", "").orEmpty() }
        set(value) = access.apply { it.putString("library_view_search_query", value) }

    var order: List<String>
        get() = access.read { prefs ->
            try {
                val saved = JSONArray(prefs.getString("library_view_custom_order", "[]"))
                (0 until saved.length()).mapNotNull { saved.opt(it) as? String }.distinct()
            } catch (_: JSONException) {
                emptyList()
            }
        }
        set(value) {
            setOrder(value)
        }

    /** 备份恢复需要确认落盘，不能只 apply 后假设成功。 */
    fun setOrder(value: List<String>): Boolean = access.transaction { _, editor ->
        editor.putString("library_view_custom_order", JSONArray(value).toString())
    }
}

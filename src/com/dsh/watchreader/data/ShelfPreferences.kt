package com.dsh.watchreader.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONException

internal class ShelfPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("library_view_options", Context.MODE_PRIVATE)

    var query: String
        get() = prefs.getString("library_view_search_query", "").orEmpty()
        set(value) = prefs.edit().putString("library_view_search_query", value).apply()

    var order: List<String>
        get() = try {
            val saved = JSONArray(prefs.getString("library_view_custom_order", "[]"))
            (0 until saved.length()).mapNotNull { saved.opt(it) as? String }.distinct()
        } catch (_: JSONException) {
            emptyList()
        }
        set(value) = prefs.edit().putString("library_view_custom_order", JSONArray(value).toString()).apply()
}

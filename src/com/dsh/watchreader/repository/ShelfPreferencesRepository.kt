package com.dsh.watchreader.repository

import com.dsh.watchreader.data.ShelfPreferences

/** 书架视图偏好仓储：查询词和持久化书架顺序。 */
internal class ShelfPreferencesRepository(
    private val shelf: ShelfPreferences,
) : ShelfPreferencesStore {
    override var shelfQuery: String
        get() = shelf.query
        set(value) { shelf.query = value }
    override var shelfOrder: List<String>
        get() = shelf.order
        set(value) { shelf.order = value }
}

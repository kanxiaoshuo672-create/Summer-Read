package com.dsh.watchreader.repository

import com.dsh.watchreader.data.preferences.ReadingCollection
import com.dsh.watchreader.data.preferences.ReadingCollectionsStore

/** 合集仓储：把批量提交结果原样交给调用方，不把部分成功包装成全部成功。 */
internal class ReadingCollectionRepository(
    private val store: ReadingCollectionsStore,
) : ReadingCollectionSource {
    override fun collections(): List<ReadingCollection> = store.list()
    override fun collectionOf(book: String): ReadingCollection? = store.collectionOf(book)
    override fun assign(book: String, collection: String?): Boolean = store.assign(book, collection)
    override fun removeFromCollections(books: Collection<String>): Boolean = store.removeFromCollections(books)
    override fun autoIgnored(): Set<String> = store.autoIgnored()
    override fun setAutoIgnored(book: String, ignored: Boolean) = store.setAutoIgnored(book, ignored)
    override fun setAutoIgnored(books: Collection<String>, ignored: Boolean): Boolean =
        store.setAutoIgnored(books, ignored)
    override fun snapshot(): ShelfCollectionsSnapshot = store.snapshot().let {
        ShelfCollectionsSnapshot(it.collections, it.autoIgnored)
    }
}

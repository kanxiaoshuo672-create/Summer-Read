package com.dsh.watchreader.data.preferences

/** 字数缓存（文件身份 + 字数），旧版文件名为 wordcount，格式保持不变。 */
internal class WordCountDataStore(private val access: PreferenceAccess) {
    fun read(book: String): String? = access.read { it.getString(book, null) }

    /** 一次读锁取出书架上所有已存在的字数记录，避免逐本重复加锁。 */
    fun readAll(books: Collection<String>): Map<String, String> = access.read { prefs ->
        val result = HashMap<String, String>(books.size)
        for (book in books) {
            prefs.getString(book, null)?.let { result[book] = it }
        }
        result
    }

    fun write(book: String, value: String) = access.apply { it.putString(book, value) }

    fun remove(book: String) = access.apply { it.remove(book) }

    companion object {
        const val FILE_NAME = "wordcount"
    }
}

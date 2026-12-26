package com.dsh.watchreader.repository

import com.dsh.watchreader.Book
import com.dsh.watchreader.reading.BookLease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/**
 * 一次性书籍读取：所有权交给 [BookLease]，读取结束（含取消/异常）后释放并等待
 * close 完成，调用方不能再自行 close。
 *
 * 这是搜索、字数统计、标题读取等“打开-读完-关闭”路径的协程入口，文件读取必须
 * 在 IO 调度器执行。不要为了省一个协程边界把它改回同步调用。
 */
internal suspend fun <T> withOneShotBook(book: Book, block: suspend (Book) -> T): T =
    BookLease(book).use(block)

/**
 * 一次性读取的同步回调版本：读取在 IO 调度器执行，外层取消会中断阻塞中的
 * 文件/解析操作，BookLease 仍负责等待 close 完成。
 */
internal suspend fun <T> withOneShotBookInterruptible(book: Book, block: (Book) -> T): T =
    BookLease(book).use { leased ->
        withContext(Dispatchers.IO) { runInterruptible { block(leased) } }
    }

/**
 * 同步兼容入口，仅供尚未迁移的 JVM 调用方。
 *
 * 内部使用 `runBlocking`，可能阻塞当前线程，**禁止在主线程调用**；Android 页面
 * 与 ViewModel 必须使用各仓储的 `*Suspend` 协程接口并切到 `Dispatchers.IO`。
 * 新代码不应增加对它的调用。
 */
internal fun <T> withOneShotBookBlocking(book: Book, block: (Book) -> T): T =
    runBlocking { withOneShotBookInterruptible(book, block) }

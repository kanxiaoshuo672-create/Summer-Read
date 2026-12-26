package com.dsh.watchreader.contracts

import java.io.File

/**
 * 书籍文件命名空间的稳定访问协议。
 *
 * 生产实现是 data.BookFiles，所有操作统一委托给 BookFileCoordinator 的进程级锁，
 * 因此 SAF 导入、局域网接收、蓝牙接收、备份恢复与删除不会各自持有一把独立锁。
 *
 * 该接口只描述“能对书库做什么”，不暴露 Context、SharedPreferences 或 UI 类型；
 * Backup 与 Repository 只依赖这里，不再引用 data 层的具体实现。
 */
internal interface BookFileAccess {
    fun bookDirectory(): File
    fun bookFiles(): List<File>
    fun bookFile(name: String): File?

    /**
     * 返回书籍在书库中的目标路径，即使文件当前不存在。
     *
     * 删除与恢复需要知道“原本应该在哪里”，才能在文件已经删除后继续完成元数据
     * 清理或幂等重试；默认实现只覆盖文件存在的场景，生产实现必须校验文件名。
     */
    fun bookPath(name: String): File? = bookFile(name)

    /** 原子发布；overwrite=false 时同名返回 [BookPublishResult.Conflict]。 */
    fun publish(temp: File, target: File, overwrite: Boolean): BookPublishResult

    /** 同名时按 keepBoth 自动追加 -1..-99 后缀，绝不覆盖。 */
    fun publishUnique(temp: File, directory: File, preferred: File, keepBoth: Boolean): BookPublishResult

    fun delete(target: File): Boolean
    fun exists(target: File): Boolean
    fun size(target: File): Long
}

internal enum class BookPublishResult { Saved, Conflict, NoName, Failed }

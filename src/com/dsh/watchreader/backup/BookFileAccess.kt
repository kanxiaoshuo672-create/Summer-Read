package com.dsh.watchreader.backup

import java.io.File

/** 备份层只依赖书籍目录的三个操作，生产实现是 BookFiles，测试可注入临时目录。 */
internal interface BookFileAccess {
    fun bookDirectory(): File
    fun bookFile(name: String): File?
    fun bookFiles(): List<File>
}

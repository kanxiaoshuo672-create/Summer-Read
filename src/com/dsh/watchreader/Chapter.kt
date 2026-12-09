package com.dsh.watchreader

/** 一章：标题 + 若干块。chars 用于章内定位，weight 用于整书进度估算。 */
open class Chapter {
    @JvmField var title: String? = ""
    @JvmField val blocks = ArrayList<Block>()
    @JvmField var chars: Int = 0
    @JvmField var weight: Int = 0
}

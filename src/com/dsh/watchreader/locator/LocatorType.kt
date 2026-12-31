package com.dsh.watchreader.locator

/**
 * 可持久化的定位类型。
 *
 * [wireName] 会写入偏好文件与备份，必须保持稳定；显示文案不能当作存储值。
 */
enum class LocatorType(val wireName: String) {
    EPUB_CFI("epub_cfi"),
    TXT_OFFSET("txt_offset");

    companion object {
        private val byWireName = entries.associateBy { it.wireName }

        /** 未知类型返回 null，由调用方回退到原有坐标，不猜测近似算法。 */
        fun fromWireName(value: String?): LocatorType? = value?.let(byWireName::get)
    }
}

package com.dsh.watchreader.backup

/**
 * 新旧备份格式的兼容边界。
 *
 * 旧版阅读数据 JSON（format 1/2）仍由 ReadingBackupValidator 原样解析；新版
 * ZIP 使用独立版本号，未来版本明确拒绝，不能把未知格式当成空数据恢复。
 */
internal object BackupCompatibility {
    const val LEGACY_V1 = 1
    const val LEGACY_V2 = 2

    fun supportsFullVersion(version: Int): Boolean = version == FullBackupFormat.VERSION

    fun legacyLabel(format: Int): String = when (format) {
        LEGACY_V1 -> "旧版 v1（仅阅读时长）"
        LEGACY_V2 -> "旧版 v2（时长与阅读进度）"
        else -> "未知旧版格式"
    }

    fun legacyWarning(format: Int): String = when (format) {
        LEGACY_V1 -> "旧版 v1 只恢复阅读时长，本机阅读进度不会改动"
        LEGACY_V2 -> "旧版 v2 会同时恢复阅读时长与阅读进度，与旧版行为一致"
        else -> "未知旧版格式可能无法完整恢复"
    }
}

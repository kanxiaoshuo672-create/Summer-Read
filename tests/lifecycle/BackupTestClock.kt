package com.dsh.watchreader.backup

/** 备份格式测试的固定时间；避免跨午夜或真实时钟漂移造成断言不稳定。 */
internal object BackupTestClock {
    const val NOW: Long = 1_797_422_400_000L // 2026-12-16 12:00:00 UTC
    const val TODAY: String = "2026-12-16"
}

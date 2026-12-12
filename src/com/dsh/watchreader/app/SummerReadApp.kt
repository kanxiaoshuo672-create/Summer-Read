package com.dsh.watchreader.app

import android.app.Application

/**
 * 进程级组合根持有者。
 *
 * Activity 与前台传书 Service 必须看到同一份 BookFiles / 备份实现 / 恢复状态，
 * 因此由 Application 懒加载唯一 [AppCompositionRoot]，而不是各自 new 一套。
 */
internal class SummerReadApp : Application() {
    internal val graph: AppCompositionRoot by lazy { AppCompositionRoot(this) }
}

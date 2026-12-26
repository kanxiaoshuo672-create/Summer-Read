package com.dsh.watchreader

/**
 * 主题色板与描边透明度的纯数据源。
 *
 * 这里刻意不引用任何 Android 类型：Host JVM 测试可以直接校验五套主题的
 * 卡片/背景反差与文字对比度，不必加载含 Typeface 的 [Ui] 类。
 */
internal object ThemePalette {
    /**
     * 0 极光黑（M3E 深紫）1 深灰（M3E 蓝）2 米黄（M3E 暖橙）3 白底（M3E 紫）
     * 4 青瓷；角色顺序见 Ui.C_* 常量。
     */
    @JvmStatic
    fun theme(t: Int): IntArray = when (t) {
        1 -> intArrayOf(
            0xFF080A0F.toInt(), 0xFFCECCC5.toInt(), 0xFFACADB5.toInt(), 0xFF1F242C.toInt(), 0xFF8FB0E6.toInt(),
            0xFF003063.toInt(), 0xFF224675.toInt(), 0xFFD6E3FF.toInt(), 0xFFBEC4DA.toInt(), 0xFF363C50.toInt(),
            0xFFDBE2F9.toInt(), 0xFF8FD5C9.toInt(), 0xFF1F4B45.toInt(), 0xFFB0F0E4.toInt(), 0xFF1B1F27.toInt(),
            0xFF2C333D.toInt(), 0xFF878C96.toInt(), 0xFFFFB4AB.toInt(), 0xFF690005.toInt(), 0x99000000.toInt(),
        )
        2 -> intArrayOf(
            0xFFEFE4D4.toInt(), 0xFF211A14.toInt(), 0xFF5C4A3E.toInt(), 0xFFFFFFFF.toInt(), 0xFF8A4F00.toInt(),
            0xFFFFFFFF.toInt(), 0xFFFFDDBB.toInt(), 0xFF2C1600.toInt(), 0xFF735A3F.toInt(), 0xFFF6DFC4.toInt(),
            0xFF291806.toInt(), 0xFF006B60.toInt(), 0xFF9EF2E4.toInt(), 0xFF00201C.toInt(), 0xFFFFFDF9.toInt(),
            0xFFFFF8EC.toInt(), 0xFF897468.toInt(), 0xFFBA1A1A.toInt(), 0xFFFFFFFF.toInt(), 0x99000000.toInt(),
        )
        3 -> intArrayOf(
            0xFFE7E0EE.toInt(), 0xFF1D1B20.toInt(), 0xFF49454F.toInt(), 0xFFFFFFFF.toInt(), 0xFF6750A4.toInt(),
            0xFFFFFFFF.toInt(), 0xFFEADDFF.toInt(), 0xFF21005D.toInt(), 0xFF625B71.toInt(), 0xFFE8DEF8.toInt(),
            0xFF1D192B.toInt(), 0xFF7D5260.toInt(), 0xFFFFD8E4.toInt(), 0xFF31111D.toInt(), 0xFFFDFBFF.toInt(),
            0xFFFBF7FF.toInt(), 0xFF79747E.toInt(), 0xFFB3261E.toInt(), 0xFFFFFFFF.toInt(), 0x99000000.toInt(),
        )
        // 青瓷：极浅青灰底、白卡、青绿主色。
        4 -> intArrayOf(
            0xFFE0EBE5.toInt(), 0xFF171D1B.toInt(), 0xFF3F4946.toInt(), 0xFFFFFFFF.toInt(), 0xFF006B60.toInt(),
            0xFFFFFFFF.toInt(), 0xFF9CF0E2.toInt(), 0xFF00201C.toInt(), 0xFF4A635F.toInt(), 0xFFD0E8E3.toInt(),
            0xFF10201D.toInt(), 0xFF3D6373.toInt(), 0xFFC0E8F5.toInt(), 0xFF001F28.toInt(), 0xFFFCFEFD.toInt(),
            0xFFF8FDFA.toInt(), 0xFF6F7975.toInt(), 0xFFBA1A1A.toInt(), 0xFFFFFFFF.toInt(), 0x99000000.toInt(),
        )
        else -> intArrayOf(
            0xFF05050A.toInt(), 0xFFD2CCC3.toInt(), 0xFFB0AAB7.toInt(), 0xFF23212C.toInt(), 0xFFB8A6E4.toInt(),
            0xFF2F165F.toInt(), 0xFF4A3385.toInt(), 0xFFE8DDFF.toInt(), 0xFFC5BBD6.toInt(), 0xFF463F55.toInt(),
            0xFFE6DDF5.toInt(), 0xFFEAB4C5.toInt(), 0xFF5E3744.toInt(), 0xFFFFD9E2.toInt(), 0xFF1D1C25.toInt(),
            0xFF33303F.toInt(), 0xFF8E8A99.toInt(), 0xFFFFB4AB.toInt(), 0xFF690005.toInt(), 0x99000000.toInt(),
        )
    }

    // 描边与次要文字的统一透明度台阶；Ui 暴露同名令牌，绘制层不直接写魔数。
    const val OUTLINE_FAINT = 48
    const val OUTLINE_DIVIDER = 64
    const val OUTLINE_STRONG = 112
    const val OUTLINE_CARD = 36
    /** 浅色主题上仍能保持 WCAG AA 的次要文字透明度。 */
    const val TEXT_SECONDARY_ALPHA = 220
}

package com.dsh.watchreader.ui.reader;

/**
 * 自动滚屏的节拍计算：纯算术，不引用 Android 类，可在 host JVM 直接测试。
 *
 * 目标是最少一次绘制也要真的挪动一点像素：速度越慢，tick 越稀；速度很快时
 * 也不超过每帧一次（约 30fps），避免在手表上无谓地点亮 CPU。
 */
final class ReaderPacing {
    /** 最快约 30fps：再快也看不出差别，只会多画。 */
    static final long MIN_TICK_MS = 33L;

    /** 最慢 10fps：再稀就会明显一顿一顿。 */
    static final long MAX_TICK_MS = 100L;

    /** 每个 tick 至少移动这么多像素，否则这一帧不值得重绘。 */
    static final float MIN_STEP_PX = 1.2f;

    private ReaderPacing() {
    }

    static long tickDelayMs(float speedPx) {
        if (!(speedPx > 0f)) return MAX_TICK_MS;
        long needed = Math.round(MIN_STEP_PX * 1000f / speedPx);
        return Math.max(MIN_TICK_MS, Math.min(MAX_TICK_MS, needed));
    }
}

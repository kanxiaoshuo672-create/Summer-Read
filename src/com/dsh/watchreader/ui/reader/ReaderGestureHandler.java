package com.dsh.watchreader.ui.reader;

import com.dsh.watchreader.Block;

/**
 * 阅读页手势语义判定。
 *
 * 原始 MotionEvent 的追踪仍在 ReaderInputController；这里只把“按在胶囊上 /
 * 点中上一章卡片 / 点中下一章卡片 / 上下半屏翻页 / 越界切章”翻译成动作，
 * 由 ReaderView 执行实际效果。纯函数，不依赖 Android View。
 */
final class ReaderGestureHandler {
    enum NavTarget { NONE, PREV, NEXT }

    enum TapAction { RETRY, IGNORE, PREV_CHAPTER, NEXT_CHAPTER, PAGE_FORWARD, PAGE_BACK }

    enum PillAction { NONE, START_AUTO, STOP_AUTO }

    enum OverscrollAction { PREV_CHAPTER, NEXT_CHAPTER }

    private ReaderGestureHandler() {
    }

    /** 胶囊按下的动作由按下时的 auto 状态决定，而不是抬起时的状态。 */
    static PillAction pill(boolean pillDown, boolean inPillAtUp, boolean autoAtDown) {
        if (!pillDown && !inPillAtUp) return PillAction.NONE;
        return autoAtDown ? PillAction.STOP_AUTO : PillAction.START_AUTO;
    }

    /**
     * 上一章/下一章卡片本身不翻页，必须点卡片。
     *
     * 「全书完」不是卡片：末页点击它必须能触发翻页/合集续读，否则只点屏幕的用户
     * 永远走不到 3 秒倒计时，只能去点底部的「下一本」按钮。
     */
    static boolean blocksPageTap(int blockType) {
        return blockType == Block.NAV_PREV || blockType == Block.NAV_NEXT;
    }

    static TapAction tap(
            boolean layoutFailed,
            boolean layoutReady,
            NavTarget nav,
            boolean tapToPage,
            boolean blockedNavOrEnd,
            boolean forward) {
        if (layoutFailed) return TapAction.RETRY;
        if (!layoutReady) return TapAction.IGNORE;
        if (nav == NavTarget.PREV) return TapAction.PREV_CHAPTER;
        if (nav == NavTarget.NEXT) return TapAction.NEXT_CHAPTER;
        if (!tapToPage) return TapAction.IGNORE;
        if (blockedNavOrEnd) return TapAction.IGNORE;
        return forward ? TapAction.PAGE_FORWARD : TapAction.PAGE_BACK;
    }

    static OverscrollAction overscroll(float amount) {
        return amount < 0 ? OverscrollAction.PREV_CHAPTER : OverscrollAction.NEXT_CHAPTER;
    }
}

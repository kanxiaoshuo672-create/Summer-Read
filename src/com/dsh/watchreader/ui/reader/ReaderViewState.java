package com.dsh.watchreader.ui.reader;

/**
 * 阅读页的视口与排版生命周期状态。
 *
 * 这是 scrollY / maxScroll / layoutPending / layoutFailed / fade 的唯一所有者；
 * ReaderView 只负责读取状态并触发绘制，避免这些标志散落在 View 字段和回调里。
 */
final class ReaderViewState {
    private float scrollY;
    private int maxScroll;
    private boolean layoutPending;
    private boolean layoutFailed;
    private boolean fadeOnLayout;
    private float fadeAlpha = 1f;

    float scrollY() {
        return scrollY;
    }

    int maxScroll() {
        return maxScroll;
    }

    boolean layoutPending() {
        return layoutPending;
    }

    boolean layoutFailed() {
        return layoutFailed;
    }

    float fadeAlpha() {
        return fadeAlpha;
    }

    void setFadeAlpha(float value) {
        fadeAlpha = value;
    }

    void resetFade() {
        fadeAlpha = 1f;
    }

    /** 请求新章节排版：保留当前滚动位置，清掉旧高度与失败标记。 */
    void beginLayoutRequest() {
        layoutPending = true;
        layoutFailed = false;
        maxScroll = 0;
    }

    /** 生命周期取消排版时只清 pending，保留 failed 让用户仍能看到重试提示。 */
    void cancelLayoutRequest() {
        layoutPending = false;
    }

    void failLayout() {
        layoutPending = false;
        layoutFailed = true;
    }

    void applyLayout(int maxScroll, float targetScroll) {
        layoutPending = false;
        layoutFailed = false;
        this.maxScroll = Math.max(0, maxScroll);
        scrollY = clamp(targetScroll);
    }

    /** 跳章/书签定位时标记下一次排版完成后的淡入。 */
    void beginJump() {
        maxScroll = 0;
        fadeOnLayout = true;
    }

    /** 返回并清除“排版后淡入”标记，保证每次跳转只触发一次。 */
    boolean consumeFadeOnLayout() {
        boolean pending = fadeOnLayout;
        fadeOnLayout = false;
        return pending;
    }

    /** @return true 表示滚动位置真的变化，调用方可以据此决定是否 invalidate。 */
    boolean scrollTo(float value) {
        float next = clamp(value);
        if (next == scrollY) return false;
        scrollY = next;
        return true;
    }

    private float clamp(float value) {
        if (value < 0) return 0;
        if (value > maxScroll) return maxScroll;
        return value;
    }
}

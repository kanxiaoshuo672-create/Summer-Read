package com.dsh.watchreader.ui.reader;

import android.os.Handler;
import android.os.SystemClock;

/**
 * Drives automatic scrolling: tick cadence, travel accumulation and periodic progress saves.
 * The view keeps scroll state and rendering; this class only owns the animation clock.
 */
final class ReaderAutoScroll {
    interface Host {
        boolean isAuto();

        void setAuto(boolean active);

        boolean hasLayout();

        float speedPx();

        int totalHeight();

        int chapterIndex();

        int chapterCount();

        void openChapter(int index);

        void saveProgress();

        void invalidateReader();

        float scrollY();

        void setScrollY(float value);

        int maxScroll();

        void stopScrollAnimation();

        void onAutoStarted();

        void onReachedEnd();
    }

    /** 进度落盘间隔：滚动本身很连续，没必要每 5 秒重写一次整份 prefs。 */
    private static final long SAVE_INTERVAL_MS = 15_000L;

    private final Handler handler;
    private final Host host;
    private long lastTick;
    private long lastSave;
    private float travel;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!host.isAuto() || !host.hasLayout()) return;
            long now = SystemClock.uptimeMillis();
            float dt = Math.min(0.12f, (now - lastTick) / 1000f);
            lastTick = now;
            // Keep the last viewport visible for its reading time, even in a one-screen chapter.
            travel += host.speedPx() * dt;
            host.setScrollY(Math.min(host.maxScroll(), travel));
            if (travel >= host.totalHeight()) {
                if (host.chapterIndex() + 1 < host.chapterCount()) {
                    // The next chapter lays out asynchronously; applyLayout fades in and resumes ticking.
                    host.openChapter(host.chapterIndex() + 1);
                } else {
                    host.setAuto(false);
                    host.saveProgress();
                    host.onReachedEnd();
                }
                return;
            }
            long now2 = SystemClock.uptimeMillis();
            if (now2 - lastSave >= SAVE_INTERVAL_MS) {
                lastSave = now2;
                host.saveProgress();
            }
            host.invalidateReader();
            handler.postDelayed(this, ReaderPacing.tickDelayMs(host.speedPx()));
        }
    };

    ReaderAutoScroll(Handler handler, Host host) {
        this.handler = handler;
        this.host = host;
    }

    void start() {
        if (host.isAuto()) return;
        host.stopScrollAnimation();
        host.setAuto(true);
        host.onAutoStarted();
        schedule();
        host.invalidateReader();
    }

    void stop() {
        if (!host.isAuto()) return;
        host.setAuto(false);
        cancel();
        host.invalidateReader();
    }

    void schedule() {
        travel = host.scrollY();
        lastTick = SystemClock.uptimeMillis();
        handler.removeCallbacks(ticker);
        handler.post(ticker);
    }

    /** Drops pending ticks without touching the persisted auto state. */
    void cancel() {
        handler.removeCallbacks(ticker);
    }
}

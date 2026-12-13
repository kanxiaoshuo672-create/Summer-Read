package com.dsh.watchreader.ui.reader;

import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.widget.OverScroller;

/** Owns pointer tracking, drag/fling math, and input cleanup for the Canvas reader. */
final class ReaderInputController {
    private final ReaderView view;
    private final OverScroller scroller;
    private VelocityTracker tracker;
    private float lastY;
    private float totalDy;
    private float overscroll;
    private boolean moved;

    ReaderInputController(ReaderView view, OverScroller scroller) {
        this.view = view;
        this.scroller = scroller;
    }

    boolean dispatch(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                scroller.forceFinished(true);
                view.inputDown(event);
                lastY = event.getY();
                totalDy = 0;
                overscroll = 0;
                moved = false;
                if (tracker == null) tracker = VelocityTracker.obtain();
                tracker.clear();
                tracker.addMovement(event);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (tracker != null) tracker.addMovement(event);
                float dy = event.getY() - lastY;
                lastY = event.getY();
                totalDy += dy;
                if (!moved && Math.abs(totalDy) > view.dragSlop()) {
                    moved = true;
                    view.inputDragStarted();
                }
                if (moved && view.inputReady()) {
                    float next = view.inputScroll() - dy * view.inputTouchGain();
                    if (next < 0) {
                        overscroll = Math.min(0, overscroll) + next;
                        next = 0;
                    } else if (next > view.inputMaxScroll()) {
                        overscroll = Math.max(0, overscroll) + next - view.inputMaxScroll();
                        next = view.inputMaxScroll();
                    } else {
                        overscroll = 0;
                    }
                    view.inputSetScroll(next);
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (tracker != null) tracker.addMovement(event);
                float velocity = 0;
                if (tracker != null) {
                    tracker.computeCurrentVelocity(1000);
                    velocity = tracker.getYVelocity();
                }
                recycleTracker();
                if (!moved) {
                    // A tap or pill press already performs its own action (and save); no extra progress write.
                    view.inputTapOrHold(event);
                    return true;
                }
                if (!view.inputReady()) return true;
                else if (Math.abs(overscroll) > view.inputChapterSlop()) view.inputOverscroll(overscroll);
                else if (Math.abs(velocity) > 250 && view.inputMaxScroll() > 0) {
                    scroller.fling(0, (int) view.inputScroll(), 0, (int) -velocity, 0, 0, 0, view.inputMaxScroll());
                    view.postInvalidateOnAnimation();
                }
                view.inputFinished();
                return true;
            case MotionEvent.ACTION_CANCEL:
                recycleTracker();
                view.inputCancelled();
                return true;
            default:
                return true;
        }
    }

    void cancel() {
        recycleTracker();
        scroller.forceFinished(true);
    }

    private void recycleTracker() {
        if (tracker != null) {
            tracker.recycle();
            tracker = null;
        }
    }
}

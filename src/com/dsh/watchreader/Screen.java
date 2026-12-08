package com.dsh.watchreader;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/** 所有界面的基类：单一 View 自绘；M3E 入场使用轻微弹性缩放。 */
public abstract class Screen extends View {

    protected MainActivity act;

    private float enterScale = 1f;
    private boolean enterStarted;
    private ValueAnimator enterAnimator;

    public Screen(MainActivity a) {
        super(a);
        act = a;
        setFocusable(true);
        setFocusableInTouchMode(true);
        setClickable(true);
        setBackgroundColor(Ui.palette(a)[0]);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        requestFocus();
        startEnter();
    }

    /** M3E 的弹性入场：只做缩放，避免 saveLayer 在小屏上的额外开销。 */
    private void startEnter() {
        if (enterStarted) return;
        enterStarted = true;
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        if (Ui.isMiuix(act)) {
            enterScale = 1f;
            setAlpha(0f);
            animate().alpha(1f).setDuration(150).setInterpolator(new DecelerateInterpolator()).start();
            return;
        }
        enterScale = 0.96f;
        ValueAnimator anim = ValueAnimator.ofFloat(0.96f, 1f);
        enterAnimator = anim;
        anim.setDuration(260);
        anim.setInterpolator(new OvershootInterpolator(0.6f));
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                enterScale = (Float) a.getAnimatedValue();
                invalidate();
            }
        });
        anim.start();
    }

    @Override
    public void draw(Canvas c) {
        if (Math.abs(enterScale - 1f) > 0.001f) {
            c.save();
            c.scale(enterScale, enterScale, getWidth() / 2f, getHeight() / 2f);
            super.draw(c);
            c.restore();
        } else {
            super.draw(c);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (enterAnimator != null) enterAnimator.cancel();
        animate().cancel();
        enterScale = 1f;
        setAlpha(1f);
        super.onDetachedFromWindow();
    }

    @Override
    public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has) requestFocus();
    }

    /** 是否允许左右边缘滑动返回；阅读页覆写为 false。 */
    protected boolean swipeBackEnabled() { return true; }

    private float swipeDownX, swipeDownY;
    private boolean edge, swiping;

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (!swipeBackEnabled()) return super.dispatchTouchEvent(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                swipeDownX = e.getX();
                swipeDownY = e.getY();
                float w = getWidth();
                edge = swipeDownX < w * 0.09f || swipeDownX > w * 0.91f;
                swiping = false;
                // Do not swallow the down event: a plain tap that starts near the
                // rim must still reach the control underneath. Only a horizontal
                // drag in the edge band becomes a back gesture.
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                if (!edge) break;
                float dx = e.getX() - swipeDownX;
                float dy = e.getY() - swipeDownY;
                if (!swiping && Math.abs(dx) > Ui.dp(act, 30)
                        && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                    swiping = true;
                }
                if (swiping) return true;
                break;
            }
            case MotionEvent.ACTION_UP: {
                if (!edge) break;
                boolean back = swiping;
                edge = false;
                swiping = false;
                if (back) {
                    onBack();
                    return true;
                }
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                edge = false;
                swiping = false;
                break;
            }
        }
        return super.dispatchTouchEvent(e);
    }

    public boolean handleRotary(MotionEvent e) { return false; }

    public boolean handleKey(int code) { return false; }

    /** 返回 true 表示自己处理了返回键。 */
    public boolean onBack() { return false; }

    public void onShown() {}

    /** 宿主退到后台时调用，用于及时落盘。 */
    public void onPause() {}

    /** 宿主回到前台时调用。 */
    public void onResume() {}
}

package com.dsh.watchreader.ui.reader;

import android.view.View.MeasureSpec;
import com.dsh.watchreader.Block;
import com.dsh.watchreader.Book;
import com.dsh.watchreader.Screen;
import com.dsh.watchreader.ScreenHost;
import com.dsh.watchreader.Ui;
import com.dsh.watchreader.ui.Haptics;
import com.dsh.watchreader.ui.M3eControls;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.OverScroller;
import android.widget.Toast;

import com.dsh.watchreader.engine.ReaderChapterLayout;
import com.dsh.watchreader.viewmodel.ReadingViewModel;
import com.google.android.material.button.MaterialButton;

import java.util.List;

/** 阅读页：Android View 生命周期、事件入口与子系统协调。 */
public class ReaderView extends Screen {

    private final ScreenHost host;
    private final Book book;
    private final ReadingViewModel model;
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint[] heads = new TextPaint[7];
    private final Paint panelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int padX, padTop, padBottom, contentW, contentH;
    private ReaderChapterLayout chapterLayout;
    private int fontSize, linePct, theme, uiDpi, fontFace;
    private boolean cleanText;
    /** 当前缩放下 1dp 的像素数；绘制路径每帧都用，不能每次都查设置。 */
    private float unit = 1f;

    private final ReaderViewState state = new ReaderViewState();
    private final ReaderChromeRenderer chrome;
    private final OverScroller scroller;
    private final ReaderInputController inputController;
    private final ReaderCanvasRenderer renderer = new ReaderCanvasRenderer();
    private boolean autoAtDown;
    private boolean pillDown;
    private final Handler handler = new Handler();
    private Runnable longPress;

    // 自动滚动
    private boolean autoOnReturn;
    private final String nextBook;
    private final String nextTitle;
    private MaterialButton nextButton;
    private int nextCountdown = -1;
    private float crownRemainder;
    private float crownBoundaryRemainder;
    private long lastCrownSpeedAdjust;
    private long lastRotarySave;
    private boolean nextShown;
    private String nextLabelShown;
    private int nextLayoutW = -1;
    private int nextLayoutH = -1;
    private int nextLayoutPad = -1;
    private final ReaderAutoScroll autoScroll;

    private ValueAnimator fadeAnim;

    /** 表冠滚动时进度的最短落盘间隔；离开页面/切章仍会同步 commit。 */
    private static final long ROTARY_SAVE_MS = 300L;

    public ReaderView(ScreenHost host, Book b, ReadingViewModel model) {
        this(host, b, model, null, null, false);
    }

    public ReaderView(ScreenHost host, Book b, ReadingViewModel model, String nextBook, String nextTitle,
                      boolean autoStart) {
        super(host);
        this.host = host;
        book = b;
        this.model = model;
        this.nextBook = nextBook;
        this.nextTitle = nextTitle;
        chrome = new ReaderChromeRenderer(getContext());
        scroller = new OverScroller(getContext());
        inputController = new ReaderInputController(this, scroller);
        autoScroll = new ReaderAutoScroll(handler, autoScrollHost);
        small.setTypeface(Ui.LABEL_FACE);
        for (int i = 0; i < heads.length; i++) heads[i] = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        // 合集自动续读：先把自动滚动状态置上，applyLayout 会接着 scheduleAuto。
        if (autoStart) model.setAuto(true);
        nextButton = M3eControls.button(host, "下一本", view -> openNext(false));
        nextButton.setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.sp(getContext(), 12f));
        nextButton.setAllCaps(false);
        nextButton.setSingleLine(true);
        nextButton.setEllipsize(TextUtils.TruncateAt.END);
        nextButton.setGravity(android.view.Gravity.CENTER);
        nextButton.setMinHeight(0);
        nextButton.setMinWidth(0);
        nextButton.setInsetTop(0);
        nextButton.setInsetBottom(0);
        nextButton.setPadding(0, 0, 0, 0);
        nextButton.setVisibility(View.GONE);
        addView(nextButton, new FrameLayout.LayoutParams(0, 0));
        reloadPrefs();
        model.beginReading();
    }

    private void reloadPrefs() {
        fontSize = model.getPreferences().getFontSize();
        linePct = model.getPreferences().getLineSpacing();
        theme = model.getPreferences().getTheme();
        uiDpi = model.getPreferences().getDpi();
        fontFace = model.getPreferences().getFontFace();
        cleanText = model.getPreferences().getCleanText();
        unit = Ui.unit(getContext());
    }

    private void metrics(int w, int h) {
        ReaderGeometry.Metrics value = ReaderGeometry.metrics(w, h, unit);
        padX = value.padX;
        padTop = value.padTop;
        padBottom = value.padBottom;
        contentW = value.contentW;
        contentH = value.contentH;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w <= 0 || h <= 0) return;
        saveNow();
        metrics(w, h);
        chrome.buildArc(w, h, unit);
        requestChapter();
    }

    @Override
    public void onShown() {
        model.startSession();
        boolean changed = fontSize != model.getPreferences().getFontSize()
                || linePct != model.getPreferences().getLineSpacing()
                || theme != model.getPreferences().getTheme()
                || uiDpi != model.getPreferences().getDpi()
                || fontFace != model.getPreferences().getFontFace()
                || cleanText != model.getPreferences().getCleanText();
        if (changed) {
            saveNow();
            reloadPrefs();
            if (getWidth() > 0 && getHeight() > 0) {
                metrics(getWidth(), getHeight());
                chrome.buildArc(getWidth(), getHeight(), unit);
            }
        }
        host.applyBrightness();
        if (autoOnReturn) {
            autoOnReturn = false;
            startAuto();
        }
        if (changed || chapterLayout == null) requestChapter();
        invalidate();
    }

    @Override
    protected boolean swipeBackEnabled() { return false; }

    public int chapterIndex() { return model.getCurrent().getChapter(); }

    /** 同包 UI（搜索、菜单字数）通过该访问器复用阅读页的 BookLease。 */
    ReadingViewModel readingModel() { return model; }

    /** 阅读菜单用：跳到上一章/下一章并留在阅读页。 */
    public void menuPrevChapter() { prevChapter(); }

    public void menuNextChapter() { nextChapter(); }

    public int percentNow() { return percent(); }

    public int bookReadingSeconds() { return model.readingSeconds(); }

    public int bookmarkCount() { return model.bookmarkCount(); }

    public boolean bookmarkExists() { return model.bookmarkExists(charOffset()); }

    public boolean addBookmarkHere() {
        int offset = charOffset();
        return offset != Integer.MAX_VALUE && model.addBookmark(offset, bookmarkSnippet());
    }

    public boolean hasBookmarkOrigin() { return model.hasOrigin(); }

    public void returnToBookmarkOrigin() {
        if (!hasBookmarkOrigin()) return;
        int originOffset = model.restoreOrigin();
        stopAuto();
        autoOnReturn = false;
        jumpAfterLayout(originOffset);
    }

    public void openBookmark(int chapter, int offset) {
        model.visitBookmark(chapter, charOffset());
        stopAuto();
        autoOnReturn = false;
        jumpAfterLayout(offset);
    }

    public void openSearchResult(int ch, int offset, int length) {
        stopAuto();
        autoOnReturn = false;
        model.highlightSearch(ch, offset, length);
        openBookmark(ch, offset);
    }

    /** 当前位置往后取一小段正文，去掉换行，作为书签摘录。 */
    String bookmarkSnippet() {
        if (chapterLayout == null) return book.chapterTitle(chapterIndex());
        List<Block> blocks = chapterLayout.blocks;
        int off = charOffset();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < blocks.size(); i++) {
            Block b = blocks.get(i);
            if (b.type != Block.TEXT && b.type != Block.HEADING) continue;
            CharSequence text = b.text == null ? "" : b.text;
            int start = chapterLayout.blockOffset(i);
            if (off < start + text.length()) {
                int local = Math.max(0, Math.min(off - start, text.length()));
                sb.append(text, local, text.length());
                for (int j = i + 1; j < blocks.size() && sb.length() < 34; j++) {
                    Block nb = blocks.get(j);
                    if (nb.type == Block.TEXT || nb.type == Block.HEADING) {
                        if (nb.text != null) sb.append(' ').append(nb.text);
                    }
                }
                break;
            }
        }
        String s = sb.toString().replaceAll("[\\s\\u3000]+", " ").trim();
        if (s.isEmpty()) s = book.chapterTitle(chapterIndex());
        if (s.length() > 32) s = s.substring(0, 32) + "…";
        return s;
    }

    void setAutoOnReturn(boolean on) {
        autoOnReturn = on;
    }

    public void openChapter(int chapter) {
        goToChapter(chapter, 0);
    }

    private void goToChapter(int chapter, int offset) {
        saveNow();
        model.selectChapter(chapter);
        jumpAfterLayout(offset);
    }

    private void jumpAfterLayout(int offset) {
        model.deferJump(offset);
        chapterLayout = null;
        state.beginJump();
        requestChapter();
    }

    private void paints() {
        int[] c = Ui.palette(getContext());
        tp.setColor(c[1]);
        tp.setTextSize(Ui.sp(getContext(), fontSize));
        android.graphics.Typeface tf = Ui.readingFace(getContext());
        tp.setTypeface(tf);
        tp.setSubpixelText(true);
        small.setColor(c[2]);
        small.setTextSize(Ui.sp(getContext(), 10.5f));
        label.setColor(c[1]);
        label.setTextSize(Ui.sp(getContext(), 12.5f));
        for (int i = 1; i < heads.length; i++) {
            TextPaint p = heads[i];
            p.setColor(c[1]);
            p.setTextSize(Ui.sp(getContext(), fontSize * (i <= 2 ? 1.35f : i <= 4 ? 1.18f : 1.08f)));
            p.setTypeface(android.graphics.Typeface.create(tf, android.graphics.Typeface.BOLD));
            p.setSubpixelText(true);
        }
    }

    private void requestChapter() {
        if (!isAttachedToWindow() || host.getCurrentScreen() != this || contentW <= 0) return;
        state.beginLayoutRequest();
        chapterLayout = null;
        scroller.forceFinished(true);
        autoScroll.cancel();
        paints();
        model.requestLayout(contentW, contentH, unit, Ui.palette(getContext())[Ui.C_PRIMARY_CONTAINER],
                tp, heads, linePct, cleanText, this::applyLayout);
        invalidate();
    }

    private void applyLayout(ReaderChapterLayout layout) {
        if (!isAttachedToWindow() || host.getCurrentScreen() != this) return;
        if (layout == null) {
            state.failLayout();
            stopAuto();
            invalidate();
            return;
        }
        int max = layout.getMaxScroll();
        int offset = model.getCurrent().getOffset();
        // 读完保存的位置就是末章末尾（offset >= chapterChars），重新打开直接停在末尾，
        // 不再按末尾块顶边反推，避免又回到 99%。
        float target = offset == Integer.MAX_VALUE || offset >= layout.getChapterChars()
                ? max
                : offset <= 0 ? 0 : Math.max(0, Math.min(max, layout.topForOffset(offset)));
        chapterLayout = layout;
        state.applyLayout(max, target);
        model.onLayoutPositioned(progressOffset());
        if (state.consumeFadeOnLayout()) fadeIn();
        if (model.getCurrent().getAuto()) scheduleAuto();
        invalidate();
    }

    private int charOffset() {
        return chapterLayout == null ? model.getCurrent().getOffset() : chapterLayout.charOffsetAt(state.scrollY());
    }

    /**
     * 已经滚到本书末章的末尾：整本书的文字都在屏幕里出现过。
     *
     * 这时末页顶行的字符位置通常只到全书 97%–99%，再按顶行算进度就会
     * 出现「全书完仍是 99%」。末章滚到底视为读完，进度固定 100%。
     */
    private boolean atBookEnd() {
        return chapterLayout != null
                && chapterIndex() == book.chapterCount() - 1
                && state.scrollY() >= state.maxScroll();
    }

    /** 进度/续读用的位置：读到末章末尾时记成末章末尾，重新打开仍停在全书末尾。 */
    private int progressOffset() {
        if (chapterLayout != null && atBookEnd()) return chapterLayout.getChapterChars();
        return charOffset();
    }

    private int percent() {
        return model.percent(progressOffset(), atBookEnd());
    }

    /** 滚动等高频路径：异步 apply，主线程不等磁盘。 */
    private void save() {
        if (chapterLayout != null) model.save(progressOffset(), atBookEnd());
    }

    /** 生命周期/切章/退书：同步 commit，保证随后离开也不丢进度。 */
    private void saveNow() {
        if (chapterLayout != null) model.saveDurable(progressOffset(), atBookEnd());
    }

    private void fadeIn() {
        if (fadeAnim != null) fadeAnim.cancel();
        fadeAnim = ValueAnimator.ofFloat(0f, 1f);
        fadeAnim.setDuration(200);
        fadeAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator animation) {
                state.setFadeAlpha((Float) animation.getAnimatedValue());
                invalidate();
            }
        });
        fadeAnim.start();
    }

    private final ReaderAutoScroll.Host autoScrollHost = new ReaderAutoScroll.Host() {
        @Override public boolean isAuto() { return model.getCurrent().getAuto(); }
        @Override public void setAuto(boolean active) { model.setAuto(active); }
        @Override public boolean hasLayout() { return chapterLayout != null; }
        @Override public float speedPx() { return model.autoSpeed(); }
        @Override public int totalHeight() { return chapterLayout == null ? 0 : chapterLayout.totalHeight; }
        @Override public int chapterIndex() { return ReaderView.this.chapterIndex(); }
        @Override public int chapterCount() { return book.chapterCount(); }
        @Override public void openChapter(int index) { goToChapter(index, 0); }
        @Override public void saveProgress() { save(); }
        @Override public void invalidateReader() { invalidate(); }
        @Override public float scrollY() { return state.scrollY(); }
        @Override public void setScrollY(float value) { state.scrollTo(value); }
        @Override public int maxScroll() { return state.maxScroll(); }
        @Override public void stopScrollAnimation() { scroller.forceFinished(true); }
        @Override public void onAutoStarted() { crownRemainder = 0; crownBoundaryRemainder = 0; }
        @Override public void onReachedEnd() {
            if (nextBook != null) promptNext(true);
            else Toast.makeText(getContext(), "已经是合集最后一本了", Toast.LENGTH_SHORT).show();
        }
    };

    private void startAuto() { autoScroll.start(); }

    private void scheduleAuto() { autoScroll.schedule(); }

    private void stopAuto() {
        autoScroll.stop();
        model.flushAutoSpeed();
    }

    private void nextChapter() {
        if (chapterIndex() + 1 < book.chapterCount()) {
            goToChapter(chapterIndex() + 1, 0);
        } else if (nextBook != null) {
            promptNext(false);
        } else {
            Toast.makeText(getContext(), "已经到最后一章了", Toast.LENGTH_SHORT).show();
        }
    }

    /** 自动滚屏停在末章末尾时进入 3 秒倒计时；手动翻到末尾只亮按钮、不自动切。 */
    private void promptNext(boolean autoAdvance) {
        if (nextBook == null) return;
        cancelNextCountdown();
        Haptics.tick(getContext());
        if (autoAdvance) {
            nextCountdown = 3;
            handler.postDelayed(nextCountdownTick, 1000);
        }
        invalidate();
    }

    private void cancelNextCountdown() {
        handler.removeCallbacks(nextCountdownTick);
        nextCountdown = -1;
    }

    private void openNext(boolean auto) {
        String target = nextBook;
        if (target == null) return;
        cancelNextCountdown();
        stopAuto();
        Haptics.tick(getContext());
        host.openBookAt(target, -1, 0, auto);
    }

    private final Runnable nextCountdownTick = new Runnable() {
        @Override public void run() {
            if (nextBook == null) return;
            if (nextCountdown <= 1) {
                openNext(true);
                return;
            }
            nextCountdown--;
            invalidate();
            handler.postDelayed(this, 1000);
        }
    };

    private String nextLabel() {
        String suffix = nextTitle == null || nextTitle.isEmpty() ? "" : " · 《" + nextTitle + "》";
        if (nextCountdown > 0) return nextCountdown + " 秒后" + suffix;
        return "下一本" + suffix;
    }

    /**
     * 末章末尾显示 M3E 填充按钮；宽度按圆屏弦长收敛，位置在自动滚屏胶囊上方。
     *
     * 这里在 onDraw 里被调用，只有显示状态/文案/尺寸真的变化时才重新 measure+layout，
     * 滚动帧不再每帧给子 View 做一次布局。
     */
    private void updateNextButton() {
        boolean show = nextBook != null && chapterLayout != null && atBookEnd();
        String label = show ? nextLabel() : null;
        if (show == nextShown && sameLabel(label) && getWidth() == nextLayoutW
                && getHeight() == nextLayoutH && padBottom == nextLayoutPad) {
            return;
        }
        nextShown = show;
        nextLabelShown = label;
        nextLayoutW = getWidth();
        nextLayoutH = getHeight();
        nextLayoutPad = padBottom;
        if (!show) {
            if (nextButton.getVisibility() != View.GONE) nextButton.setVisibility(View.GONE);
            return;
        }
        if (!label.contentEquals(nextButton.getText())) nextButton.setText(label);
        if (nextButton.getVisibility() != View.VISIBLE) nextButton.setVisibility(View.VISIBLE);
        float d = unit;
        float height = 40 * d;
        float bottom = getHeight() - padBottom - 8 * d;
        float top = bottom - height;
        float inset = Ui.roundScreenInset(getWidth(), getHeight(), (top + bottom) / 2f, 10 * d);
        int left = Math.round(inset);
        int right = Math.round(getWidth() - inset);
        if (right <= left) return;
        nextButton.measure(
                View.MeasureSpec.makeMeasureSpec(right - left, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(Math.round(height), View.MeasureSpec.EXACTLY));
        nextButton.layout(left, Math.round(top), right, Math.round(bottom));
    }

    private boolean sameLabel(String label) {
        return label == null ? nextLabelShown == null : label.equals(nextLabelShown);
    }

    private void prevChapter() {
        if (chapterIndex() > 0) goToChapter(chapterIndex() - 1, Integer.MAX_VALUE);
        else Toast.makeText(getContext(), "已经是第一章了", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int[] colors = Ui.palette(getContext());
        canvas.drawColor(colors[0]);
        float d = unit;

        ReaderChapterLayout layout = chapterLayout;
        if (layout != null) {
            renderer.drawBody(this, canvas, colors, d, padX, padTop, padBottom, contentW, contentH,
                    state.scrollY(), state.maxScroll(), state.fadeAlpha(), layout, small, label, panelPaint);
        } else if (state.layoutPending() || state.layoutFailed()) {
            chrome.drawStatus(canvas, colors, getWidth(), getHeight(), state.layoutFailed(), small);
        }

        // 章节名最后画，长标题被省略后不会再被正文或顶部渐隐藏住。
        chrome.drawChapterTitle(canvas, colors, d, book.chapterTitle(chapterIndex()));
        chrome.drawSide(canvas, colors, d, getWidth(), getHeight(), percent(), small);
        chrome.drawPill(canvas, colors, d, model.getCurrent().getAuto(),
                model.autoSpeed(), getWidth(), getHeight(), padBottom, small, panelPaint);
        updateNextButton();
    }

    private void scrollTo(float y) {
        if (state.scrollTo(y)) invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) { return inputController.dispatch(e); }

    Context readerContext() { return getContext(); }

    float dragSlop() { return Ui.dp(getContext(), ReaderGeometry.dragSlopDp(pillDown)); }
    boolean inputReady() { return chapterLayout != null; }
    float inputScroll() { return state.scrollY(); }
    int inputMaxScroll() { return state.maxScroll(); }
    float inputTouchGain() { return model.getPreferences().getTouchGain(); }
    float inputChapterSlop() { return Ui.dp(getContext(), 36); }
    void inputSetScroll(float value) {
        state.scrollTo(value);
        invalidate();
    }
    void inputDragStarted() {
        handler.removeCallbacks(longPress);
        cancelNextCountdown();
        if (model.getCurrent().getAuto()) stopAuto();
    }
    void inputDown(MotionEvent event) {
        cancelNextCountdown();
        autoAtDown = model.getCurrent().getAuto();
        pillDown = inPill(event.getX(), event.getY());
        longPress = () -> {
            boolean was = model.getCurrent().getAuto();
            stopAuto();
            Haptics.tick(getContext());
            host.setScreen(new ReaderMenuView(host, ReaderView.this, book, was));
        };
        handler.postDelayed(longPress, Ui.READER_LONG_PRESS_MS);
    }
    void inputTapOrHold(MotionEvent event) {
        boolean pillAtDown = pillDown;
        boolean inPillAtUp = inPill(event.getX(), event.getY());
        boolean wasAuto = autoAtDown;
        autoAtDown = false;
        pillDown = false;
        handler.removeCallbacks(longPress);
        ReaderGestureHandler.PillAction pill = ReaderGestureHandler.pill(pillAtDown, inPillAtUp, wasAuto);
        if (pill != ReaderGestureHandler.PillAction.NONE) {
            if (pill == ReaderGestureHandler.PillAction.START_AUTO) startAuto();
            else stopAuto();
            Haptics.click(getContext());
        } else if (wasAuto) {
            if (model.getCurrent().getAuto()) stopAuto();
        } else {
            tap(event.getX(), event.getY());
        }
    }
    void inputOverscroll(float amount) {
        if (ReaderGestureHandler.overscroll(amount) == ReaderGestureHandler.OverscrollAction.PREV_CHAPTER) {
            prevChapter();
        } else {
            nextChapter();
        }
    }
    void inputFinished() {
        autoAtDown = false;
        pillDown = false;
        save();
    }
    void inputCancelled() {
        handler.removeCallbacks(longPress);
        if (autoAtDown && model.getCurrent().getAuto()) stopAuto();
        autoAtDown = false;
        pillDown = false;
    }

    /** 自动滚屏胶囊的点击判定，额外留 8dp 容差。 */
    private boolean inPill(float x, float y) {
        return chrome.inPill(x, y, Ui.dp(getContext(), 8));
    }

    private ReaderGestureHandler.NavTarget navTargetAt(float x, float y) {
        ReaderChapterLayout layout = chapterLayout;
        if (layout == null || x < padX || x > padX + contentW) return ReaderGestureHandler.NavTarget.NONE;
        float contentY = y - padTop + state.scrollY();
        int index = layout.findFirst(contentY);
        if (index < 0 || index >= layout.blocks.size()) return ReaderGestureHandler.NavTarget.NONE;
        Block block = layout.blocks.get(index);
        float blockTop = layout.top(index);
        if (contentY < blockTop || contentY > blockTop + block.height) return ReaderGestureHandler.NavTarget.NONE;
        if (block.type == Block.NAV_PREV) return ReaderGestureHandler.NavTarget.PREV;
        if (block.type == Block.NAV_NEXT) return ReaderGestureHandler.NavTarget.NEXT;
        return ReaderGestureHandler.NavTarget.NONE;
    }

    private boolean blockedNavOrEndAt(float y) {
        ReaderChapterLayout layout = chapterLayout;
        if (layout == null) return false;
        float contentY = y - padTop + state.scrollY();
        int index = layout.findFirst(contentY);
        if (index < 0 || index >= layout.blocks.size()) return false;
        int type = layout.blocks.get(index).type;
        return type == Block.NAV_PREV || type == Block.NAV_NEXT || type == Block.END;
    }

    private void tap(float x, float y) {
        ReaderGestureHandler.NavTarget nav = navTargetAt(x, y);
        ReaderGestureHandler.TapAction action = ReaderGestureHandler.tap(
                state.layoutFailed(), chapterLayout != null, nav,
                model.getPreferences().getTapToPage(), blockedNavOrEndAt(y),
                y > getHeight() / 2f);
        switch (action) {
            case RETRY:
                requestChapter();
                return;
            case PREV_CHAPTER:
                stopAuto();
                Haptics.click(getContext());
                prevChapter();
                return;
            case NEXT_CHAPTER:
                stopAuto();
                Haptics.click(getContext());
                nextChapter();
                return;
            case PAGE_FORWARD:
                pageStep(getHeight() - 1);
                return;
            case PAGE_BACK:
                pageStep(0);
                return;
            case IGNORE:
            default:
        }
    }

    private void pageStep(float y) {
        if (chapterLayout == null) return;
        stopAuto();
        scroller.forceFinished(true);
        boolean forward = y > getHeight() / 2f;
        float scrollY = state.scrollY();
        int maxScroll = state.maxScroll();
        int distance = chapterLayout.pageDistance(scrollY, forward);
        if (forward) {
            if (scrollY >= maxScroll) {
                nextChapter();
            } else {
                scroller.startScroll(0, (int) scrollY, 0, distance, 220);
                invalidate();
            }
        } else {
            if (scrollY <= 0) {
                prevChapter();
            } else {
                scroller.startScroll(0, (int) scrollY, 0, distance, 220);
                invalidate();
            }
        }
        Haptics.tick(getContext());
        save();
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            state.scrollTo(scroller.getCurrY());
            if (scroller.isFinished()) save();
            invalidate();
        }
        super.computeScroll();
    }

    @Override
    public boolean handleRotary(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_SCROLL) return false;
        float rawDelta = e.getAxisValue(MotionEvent.AXIS_SCROLL);
        if (rawDelta == 0f) rawDelta = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
        if (rawDelta == 0f || !Float.isFinite(rawDelta)) return false;
        float v = model.getPreferences().crownDelta(rawDelta);
        if (model.getCurrent().getAuto()) {
            if (crownRemainder * v < 0) crownRemainder = 0;
            crownRemainder += v * (model.getPreferences().getCrownSensitivity() / 100f);
            int steps = (int) (crownRemainder / 4f);
            if (steps != 0) {
                crownRemainder -= steps * 4f;
                long now = SystemClock.uptimeMillis();
                if (now - lastCrownSpeedAdjust >= 80L) {
                    lastCrownSpeedAdjust = now;
                    if (model.adjustRotarySpeed(Integer.signum(steps))) {
                        Haptics.tick(getContext());
                        invalidate();
                    }
                }
            }
            return true;
        }
        scroller.forceFinished(true);
        if (chapterLayout == null) return true;
        float step = Ui.dp(getContext(), model.getPreferences().crownScrollDp(rawDelta));
        boolean atEnd = v > 0 && state.scrollY() >= state.maxScroll();
        boolean atStart = v < 0 && state.scrollY() <= 0;
        if (atEnd || atStart) {
            crownBoundaryRemainder += Math.signum(v);
            if (Math.abs(crownBoundaryRemainder) >= 4f) {
                if (crownBoundaryRemainder > 0) nextChapter();
                else prevChapter();
                crownBoundaryRemainder = 0;
            }
        } else {
            crownBoundaryRemainder = 0;
            scrollTo(state.scrollY() + step);
        }
        // 表冠每格一次事件：进度按 300ms 节流，离开阅读页时仍会同步 commit。
        long nowSave = SystemClock.uptimeMillis();
        if (nowSave - lastRotarySave >= ROTARY_SAVE_MS) {
            lastRotarySave = nowSave;
            save();
        }
        return true;
    }

    @Override
    public boolean handleKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_NAVIGATE_NEXT:
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                pageStep(getHeight() - 1);
                return true;
            case KeyEvent.KEYCODE_NAVIGATE_PREVIOUS:
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                pageStep(0);
                return true;
        }
        return false;
    }

    void leaveToLibrary() {
        cancelNextCountdown();
        stopAuto();
        saveNow();
        model.endSession();
        model.leaveReading();
        host.showLibrary();
    }

    @Override
    public boolean onBack() {
        leaveToLibrary();
        return true;
    }

    private void cancelInput() {
        if (longPress != null) handler.removeCallbacks(longPress);
        inputController.cancel();
        scroller.forceFinished(true);
    }

    @Override
    public void onPause() {
        cancelNextCountdown();
        cancelInput();
        stopAuto();
        saveNow();
        model.endSession();
        model.cancelLayout();
        state.cancelLayoutRequest();
    }

    @Override
    public void onResume() {
        model.startSession();
        if (chapterLayout == null && !state.layoutPending() && !state.layoutFailed()) requestChapter();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelNextCountdown();
        cancelInput();
        stopAuto();
        saveNow();
        model.endSession();
        model.cancelLayout();
        state.cancelLayoutRequest();
        // 长按、自动滚屏等回调都挂在这个 Handler 上；脱离窗口后不能留下待执行任务。
        handler.removeCallbacksAndMessages(null);
        if (fadeAnim != null) fadeAnim.cancel();
        fadeAnim = null;
        state.resetFade();
        super.onDetachedFromWindow();
    }
}

package com.dsh.watchreader;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.SystemClock;
import android.text.TextPaint;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.widget.OverScroller;
import android.widget.Toast;

import com.dsh.watchreader.engine.ReaderChapterLayout;
import com.dsh.watchreader.viewmodel.ReadingViewModel;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 阅读页：块渲染 + 滚动 + 自动滚动（长按底部抽屉调速）+ 目录。 */
public class ReaderView extends Screen {


    private final Book book;
    private final ReadingViewModel model;
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint[] heads = new TextPaint[7];
    private final Paint panelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private int padX, padTop, padBottom, contentW, contentH;
    private ReaderChapterLayout chapterLayout;
    private int maxScroll;
    private float scrollY;
    private int fontSize, linePct, theme, uiDpi, fontFace;
    private boolean cleanText;
    private boolean layoutPending;
    private boolean layoutFailed;
    private boolean fadeOnLayout;

    private final OverScroller scroller;
    private final ReaderInputController inputController;
    private final ReaderCanvasRenderer renderer = new ReaderCanvasRenderer();
    private boolean moved;
    private boolean autoAtDown;
    private boolean pillDown;
    private final Handler handler = new Handler();
    private Runnable longPress;

    // 自动滚动
    private boolean autoOnReturn;
    private float crownRemainder;
    private float crownBoundaryRemainder;
    private long lastCrownSpeedAdjust;
    private final ReaderAutoScroll autoScroll;

    private final RectF rPill = new RectF();
    private final Path arcPath = new Path();
    private final RectF arcRect = new RectF();
    private final PathMeasure arcMeasure = new PathMeasure();
    private final TextPaint arcPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private float arcLen, arcRadius;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.US);

    private float fadeAlpha = 1f;
    private ValueAnimator fadeAnim;

    public ReaderView(MainActivity a, Book b, ReadingViewModel model) {
        super(a);
        book = b;
        this.model = model;
        scroller = new OverScroller(a);
        inputController = new ReaderInputController(this, scroller);
        autoScroll = new ReaderAutoScroll(handler, autoScrollHost);
        arcPaint.setTypeface(Ui.TITLE_FACE);
        small.setTypeface(Ui.LABEL_FACE);
        for (int i = 0; i < heads.length; i++) heads[i] = new TextPaint(Paint.ANTI_ALIAS_FLAG);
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
    }

    private void buildArc(int w, int h) {
        float d = Ui.unit(act);
        arcRadius = Math.min(w, h) / 2f - 2 * d;
        float cx = w / 2f, cy = h / 2f;
        arcRect.set(cx - arcRadius, cy - arcRadius, cx + arcRadius, cy + arcRadius);
        arcPath.reset();
        arcPath.addArc(arcRect, 195f, 150f);
        arcMeasure.setPath(arcPath, false);
        arcLen = arcMeasure.getLength();
    }

    private void metrics(int w, int h) {
        float d = Ui.unit(act);
        padX = (int) (30 * d);
        padTop = (int) (44 * d);
        // Footer reserves the button height, its upper touch slop and the round bezel inset.
        padBottom = (int) Math.ceil((24 + 8 + 16) * d);
        contentW = Math.max(40, w - 2 * padX);
        contentH = Math.max(40, h - padTop - padBottom);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w <= 0 || h <= 0) return;
        saveNow();
        metrics(w, h);
        buildArc(w, h);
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
                buildArc(getWidth(), getHeight());
            }
        }
        act.applyBrightness();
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

    /** 阅读菜单用：跳到上一章/下一章并留在阅读页。 */
    void menuPrevChapter() { prevChapter(); }

    void menuNextChapter() { nextChapter(); }

    int percentNow() { return percent(); }

    int bookReadingSeconds() { return model.readingSeconds(); }

    int bookmarkCount() { return model.bookmarkCount(); }

    boolean bookmarkExists() { return model.bookmarkExists(charOffset()); }

    boolean addBookmarkHere() {
        int offset = charOffset();
        return offset != Integer.MAX_VALUE && model.addBookmark(offset, bookmarkSnippet());
    }

    boolean hasBookmarkOrigin() { return model.hasOrigin(); }

    void returnToBookmarkOrigin() {
        if (!hasBookmarkOrigin()) return;
        int originOffset = model.restoreOrigin();
        stopAuto();
        autoOnReturn = false;
        jumpAfterLayout(originOffset);
    }

    void openBookmark(int chapter, int offset) {
        model.visitBookmark(chapter, charOffset());
        stopAuto();
        autoOnReturn = false;
        jumpAfterLayout(offset);
    }

    void openSearchResult(int ch, int offset, int length) {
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
        maxScroll = 0;
        fadeOnLayout = true;
        requestChapter();
    }

    private void paints() {
        int[] c = Ui.palette(act);
        tp.setColor(c[1]);
        tp.setTextSize(Ui.sp(act, fontSize));
        Typeface tf = Ui.readingFace(act);
        tp.setTypeface(tf);
        tp.setSubpixelText(true);
        small.setColor(c[2]);
        small.setTextSize(Ui.sp(act, 10.5f));
        label.setColor(c[1]);
        label.setTextSize(Ui.sp(act, 12.5f));
        for (int i = 1; i < heads.length; i++) {
            TextPaint p = heads[i];
            p.setColor(c[1]);
            p.setTextSize(Ui.sp(act, fontSize * (i <= 2 ? 1.35f : i <= 4 ? 1.18f : 1.08f)));
            p.setTypeface(Typeface.create(tf, Typeface.BOLD));
            p.setSubpixelText(true);
        }
    }

    private void requestChapter() {
        if (!isAttachedToWindow() || act.screen != this || contentW <= 0) return;
        layoutPending = true;
        layoutFailed = false;
        chapterLayout = null;
        maxScroll = 0;
        scroller.forceFinished(true);
        autoScroll.cancel();
        paints();
        model.requestLayout(contentW, contentH, Ui.unit(act), Ui.palette(act)[Ui.C_PRIMARY_CONTAINER],
                tp, heads, linePct, cleanText, this::applyLayout);
        invalidate();
    }

    private void applyLayout(ReaderChapterLayout layout) {
        if (!isAttachedToWindow() || act.screen != this) return;
        layoutPending = false;
        layoutFailed = layout == null;
        if (layoutFailed) {
            stopAuto();
            invalidate();
            return;
        }
        chapterLayout = layout;
        maxScroll = layout.getMaxScroll();
        int offset = model.getCurrent().getOffset();
        if (offset == Integer.MAX_VALUE) scrollY = maxScroll;
        else scrollY = offset <= 0 ? 0 : Math.max(0, Math.min(maxScroll, layout.topForOffset(offset)));
        model.onLayoutPositioned(charOffset());
        if (fadeOnLayout) fadeIn();
        fadeOnLayout = false;
        if (model.getCurrent().getAuto()) scheduleAuto();
        invalidate();
    }

    private int charOffset() {
        return chapterLayout == null ? model.getCurrent().getOffset() : chapterLayout.charOffsetAt(scrollY);
    }

    private int percent() {
        return model.percent(charOffset());
    }

    /** 滚动等高频路径：异步 apply，主线程不等磁盘。 */
    private void save() {
        if (chapterLayout != null) model.save(charOffset());
    }

    /** 生命周期/切章/退书：同步 commit，保证随后离开也不丢进度。 */
    private void saveNow() {
        if (chapterLayout != null) model.saveDurable(charOffset());
    }

    private void fadeIn() {
        if (fadeAnim != null) fadeAnim.cancel();
        fadeAnim = ValueAnimator.ofFloat(0f, 1f);
        fadeAnim.setDuration(200);
        fadeAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                fadeAlpha = (Float) a.getAnimatedValue();
                invalidate();
            }
        });
        fadeAnim.start();
    }

    private final ReaderAutoScroll.Host autoScrollHost = new ReaderAutoScroll.Host() {
        @Override public boolean isAuto() { return model.getCurrent().getAuto(); }
        @Override public void setAuto(boolean active) { model.setAuto(active); }
        @Override public boolean hasLayout() { return chapterLayout != null; }
        @Override public float speedPx() { return model.getPreferences().getAutoSpeed(); }
        @Override public int totalHeight() { return chapterLayout == null ? 0 : chapterLayout.totalHeight; }
        @Override public int chapterIndex() { return ReaderView.this.chapterIndex(); }
        @Override public int chapterCount() { return book.chapterCount(); }
        @Override public void openChapter(int index) { goToChapter(index, 0); }
        @Override public void saveProgress() { save(); }
        @Override public void invalidateReader() { invalidate(); }
        @Override public float scrollY() { return scrollY; }
        @Override public void setScrollY(float value) { scrollY = value; }
        @Override public int maxScroll() { return maxScroll; }
        @Override public void stopScrollAnimation() { scroller.forceFinished(true); }
        @Override public void onAutoStarted() { crownRemainder = 0; crownBoundaryRemainder = 0; }
        @Override public void onReachedEnd() { Toast.makeText(act, "已经到最后一章了", Toast.LENGTH_SHORT).show(); }
    };

    private void startAuto() { autoScroll.start(); }

    private void scheduleAuto() { autoScroll.schedule(); }

    private void stopAuto() { autoScroll.stop(); }

    private void nextChapter() {
        if (chapterIndex() + 1 < book.chapterCount()) goToChapter(chapterIndex() + 1, 0);
        else Toast.makeText(act, "已经是最后一章了", Toast.LENGTH_SHORT).show();
    }

    private void prevChapter() {
        if (chapterIndex() > 0) goToChapter(chapterIndex() - 1, Integer.MAX_VALUE);
        else Toast.makeText(act, "已经是第一章了", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[0]);
        float d = Ui.unit(act);

        ReaderChapterLayout layout = chapterLayout;
        if (layout != null) {
            renderer.drawBody(this, c, t, d, padX, padTop, padBottom, contentW, contentH,
                    scrollY, maxScroll, fadeAlpha, layout, small, label, panelPaint);
        } else if (layoutPending || layoutFailed) {
            small.setTextAlign(Paint.Align.CENTER);
            small.setTextSize(Ui.sp(act, 13f));
            small.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
            c.drawText(layoutFailed ? "排版失败，点按重试" : "正在排版…", getWidth() / 2f, getHeight() / 2f, small);
            small.setTextAlign(Paint.Align.LEFT);
        }

        // 章节名最后画，长标题被省略后不会再被正文或顶部渐隐藏住。
        drawChapterTitle(c, t, d);

        // 左右贴边弧形状态
        drawSide(c, t, d);
        drawPill(c, t, d);
    }

    /** 沿圆屏上缘弧线绘制章节名，宽度按弧长收敛，避免长标题溢出弧线。 */
    private void drawChapterTitle(Canvas c, int[] t, float d) {
        String head = book.chapterTitle(chapterIndex());
        arcPaint.setTextSize(Ui.sp(act, 12f));
        arcPaint.setColor(Ui.withAlpha(t[Ui.C_ON_SURFACE_VARIANT], 210));
        try { arcPaint.setLetterSpacing(0.08f); } catch (Exception ignored) { }
        float maxWidth = Math.max(1f, arcLen * 0.92f);
        String shown = Ui.ellipsis(arcPaint, head, maxWidth);
        float tw = arcPaint.measureText(shown);
        c.drawTextOnPath(shown, arcPath, Math.max(0f, (arcLen - tw) / 2f), 16 * d, arcPaint);
    }

    private void drawSide(Canvas c, int[] t, float d) {
        float cx = getWidth() / 2f, cy = getHeight() / 2f;
        float r = Math.min(getWidth(), getHeight()) / 2f - 7 * d;
        small.setTextSize(Ui.sp(act, 9.5f));
        Paint.FontMetrics fm = small.getFontMetrics();
        float center = ((fm.descent - fm.ascent) / 2f) - fm.descent;
        float step = (10.5f * d * 1.05f) / r;

        String pct = percent() + "%";
        small.setTextAlign(Paint.Align.CENTER);
        small.setColor(Ui.withAlpha(t[Ui.C_ON_SURFACE_VARIANT], 205));
        int bn = pct.length();
        for (int i = 0; i < bn; i++) {
            double angle = Math.PI - ((i - (bn - 1) / 2.0) * step);
            float x = (float) (cx + r * Math.cos(angle));
            float y = (float) (cy + r * Math.sin(angle));
            c.save();
            c.translate(x, y);
            c.rotate((float) Math.toDegrees(angle) - 90f);
            c.drawText(pct, i, i + 1, 0f, center, small);
            c.restore();
        }

        String time = clock.format(new Date());
        small.setColor(Ui.withAlpha(t[Ui.C_ON_SURFACE_VARIANT], 195));
        int tn = time.length();
        for (int i = 0; i < tn; i++) {
            double angle = (i - (tn - 1) / 2.0) * step;
            float x = (float) (cx + r * Math.cos(angle));
            float y = (float) (cy + r * Math.sin(angle));
            c.save();
            c.translate(x, y);
            c.rotate((float) Math.toDegrees(angle) + 90f);
            float dy = time.charAt(i) == ':' ? -0.5f * d : 0f;
            c.drawText(time, i, i + 1, 0f, center + dy, small);
            c.restore();
        }
        small.setTextAlign(Paint.Align.LEFT);
    }

    private void drawPill(Canvas c, int[] t, float d) {
        float radius = Math.min(getWidth(), getHeight()) / 2f;
        boolean auto = model.getCurrent().getAuto();
        float hh = (auto ? 24 : 20) * d;
        float cy = getHeight() - padBottom + (auto ? 8 : 10) * d + hh / 2f;
        float dy = Math.abs(cy - getHeight() / 2f) + hh / 2f;
        float chord = 2f * (float) Math.sqrt(Math.max(0, radius * radius - dy * dy));
        float maxText = Math.max(1, chord - 22 * d);
        String s;
        if (auto) {
            s = "❚❚ 自动滚屏 · " + model.getPreferences().getAutoSpeed() + " px/s";
            small.setTextSize(9.5f * d);
            if (small.measureText(s) > maxText) s = "❚❚ " + model.getPreferences().getAutoSpeed() + " px/s";
        } else {
            s = "▶ 自动滚屏";
            small.setTextSize(9f * d);
        }
        // 宽度不够时只省略文案，不缩小字号，避免文字被挤扁。
        if (small.measureText(s) > maxText) s = Ui.ellipsis(small, s, maxText);
        float tw = small.measureText(s);
        float ww = Math.min(tw + (auto ? 18 : 16) * d, Math.max(1, chord - 4 * d));
        rPill.set(getWidth() / 2f - ww / 2f, cy - hh / 2f, getWidth() / 2f + ww / 2f, cy + hh / 2f);
        if (auto) {
            panelPaint.setColor(t[Ui.C_PRIMARY]);
            small.setColor(t[Ui.C_ON_PRIMARY]);
        } else {
            panelPaint.setColor(Ui.withAlpha(t[Ui.C_SURFACE_HIGH], 170));
            small.setColor(Ui.withAlpha(t[Ui.C_ON_SURFACE_VARIANT], 215));
        }
        c.drawRoundRect(rPill, Ui.buttonRadius(act, hh), Ui.buttonRadius(act, hh), panelPaint);
        c.drawText(s, getWidth() / 2f - tw / 2f, cy + small.getTextSize() * 0.35f, small);
        small.setTextSize(Ui.sp(act, 10.5f));
    }

    private String ellipsis(String s, float width, TextPaint p) {
        return Ui.ellipsis(p, s, width);
    }

    private void scrollTo(float y) {
        if (y < 0) y = 0;
        if (y > maxScroll) y = maxScroll;
        if (y != scrollY) {
            scrollY = y;
            invalidate();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) { return inputController.dispatch(e); }

    MainActivity readerActivity() { return act; }

    float dragSlop() { return Ui.dp(act, pillDown ? 18 : 8); }
    boolean inputReady() { return chapterLayout != null; }
    float inputScroll() { return scrollY; }
    int inputMaxScroll() { return maxScroll; }
    float inputTouchGain() { return model.getPreferences().getTouchGain(); }
    float inputChapterSlop() { return Ui.dp(act, 36); }
    void inputSetScroll(float value) { scrollY = value; invalidate(); }
    void inputDragStarted() {
        moved = true;
        handler.removeCallbacks(longPress);
        if (model.getCurrent().getAuto()) stopAuto();
    }
    void inputDown(MotionEvent event) {
        autoAtDown = model.getCurrent().getAuto();
        pillDown = inPill(event.getX(), event.getY());
        moved = false;
        longPress = () -> {
            boolean was = model.getCurrent().getAuto();
            stopAuto();
            Haptics.tick(act);
            act.setScreen(new ReaderMenuView(act, ReaderView.this, book, was));
        };
        handler.postDelayed(longPress, Ui.READER_LONG_PRESS_MS);
    }
    void inputTapOrHold(MotionEvent event) {
        boolean onPill = pillDown || inPill(event.getX(), event.getY());
        boolean wasAuto = autoAtDown;
        autoAtDown = false;
        pillDown = false;
        handler.removeCallbacks(longPress);
        if (onPill) {
            if (wasAuto) stopAuto(); else startAuto();
            Haptics.click(act);
        } else if (wasAuto) {
            if (model.getCurrent().getAuto()) stopAuto();
        } else tap(event.getX(), event.getY());
    }
    void inputOverscroll(float amount) {
        if (amount < 0) prevChapter(); else nextChapter();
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
        float hit = Ui.dp(act, 8);
        return x > rPill.left - hit && x < rPill.right + hit
                && y > rPill.top - hit && y < rPill.bottom + hit;
    }

    private void tap(float x, float y) {
        if (layoutFailed) {
            requestChapter();
            return;
        }
        if (chapterLayout == null) return;
        // 先检查是否点击了页面开头的“上一章”或末尾的“下一章”按钮卡片
        ReaderChapterLayout layout = chapterLayout;
        if (layout != null) {
            List<Block> blocks = layout.blocks;
            float contentY = y - padTop + scrollY;
            if (x >= padX && x <= padX + contentW) {
                int idx = layout.findFirst(contentY);
                if (idx >= 0 && idx < blocks.size()) {
                    Block b = blocks.get(idx);
                    float by = layout.top(idx);
                    if (contentY >= by && contentY <= by + b.height) {
                        if (b.type == Block.NAV_PREV) {
                            stopAuto();
                            Haptics.click(act);
                            prevChapter();
                            return;
                        } else if (b.type == Block.NAV_NEXT) {
                            stopAuto();
                            Haptics.click(act);
                            nextChapter();
                            return;
                        }
                    }
                }
            }
        }
        if (!model.getPreferences().getTapToPage()) return;
        if (layout != null) {
            List<Block> blocks = layout.blocks;
            float contentY = y - padTop + scrollY;
            int idx = layout.findFirst(contentY);
            if (idx >= 0 && idx < blocks.size()) {
                Block b = blocks.get(idx);
                if (b.type == Block.NAV_PREV || b.type == Block.NAV_NEXT || b.type == Block.END) {
                    // 点击首尾导航卡片区域避免触发翻页，已由独立导航点击处理
                    return;
                }
            }
        }
        pageStep(y);
    }

    private void pageStep(float y) {
        if (chapterLayout == null) return;
        stopAuto();
        scroller.forceFinished(true);
        boolean forward = y > getHeight() / 2f;
        int distance = chapterLayout == null ? 0 : chapterLayout.pageDistance(scrollY, forward);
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
        Haptics.tick(act);
        save();
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollY = scroller.getCurrY();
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
                        Haptics.tick(act);
                        invalidate();
                    }
                }
            }
            return true;
        }
        scroller.forceFinished(true);
        if (chapterLayout == null) return true;
        float step = Ui.dp(act, model.getPreferences().crownScrollDp(rawDelta));
        boolean atEnd = v > 0 && scrollY >= maxScroll;
        boolean atStart = v < 0 && scrollY <= 0;
        if (atEnd || atStart) {
            crownBoundaryRemainder += Math.signum(v);
            if (Math.abs(crownBoundaryRemainder) >= 4f) {
                if (crownBoundaryRemainder > 0) nextChapter();
                else prevChapter();
                crownBoundaryRemainder = 0;
            }
        } else {
            crownBoundaryRemainder = 0;
            scrollTo(scrollY + step);
        }
        save();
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
        stopAuto();
        saveNow();
        model.endSession();
        model.leaveReading();
        act.showLibrary();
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
        cancelInput();
        stopAuto();
        saveNow();
        model.endSession();
        model.cancelLayout();
        layoutPending = false;
    }

    @Override
    public void onResume() {
        model.startSession();
        if (chapterLayout == null && !layoutPending && !layoutFailed) requestChapter();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelInput();
        stopAuto();
        saveNow();
        model.endSession();
        model.cancelLayout();
        layoutPending = false;
        // 长按、自动滚屏等回调都挂在这个 Handler 上；脱离窗口后不能留下待执行任务。
        handler.removeCallbacksAndMessages(null);
        if (fadeAnim != null) fadeAnim.cancel();
        fadeAnim = null;
        fadeAlpha = 1f;
        super.onDetachedFromWindow();
    }
}

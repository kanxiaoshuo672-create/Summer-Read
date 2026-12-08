package com.dsh.watchreader;

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.SystemClock;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.LeadingMarginSpan;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.WindowManager;
import android.widget.OverScroller;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 阅读页：块渲染 + 滚动 + 自动滚动（长按底部抽屉调速）+ 目录。 */
public class ReaderView extends Screen {


    private final Book book;
    private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint[] heads = new TextPaint[7];
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint panelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint imgBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgeFadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF blockRect = new RectF();
    private final Path imageClipPath = new Path();

    private int padX, padTop, padBottom, contentW, contentH;
    private int chapterIndex;
    private Chapter chapter;
    private List<Block> blocks;
    private int[] tops = new int[0];
    private int[] charOffsets = new int[0];
    private int totalHeight, maxScroll;
    private float scrollY;
    private int fontSize, linePct, theme, style, uiDpi, fontFace;
    private boolean cleanText;
    private boolean restored;
    private int pendingChapter = -1;
    private int pendingOffset;
    private int searchChapter = -1, searchOffset, searchLength;

    private final OverScroller scroller;
    private VelocityTracker tracker;
    private float lastY, totalDy, overscroll;
    private boolean moved;
    private boolean autoAtDown;
    private boolean pillDown;
    private final Handler handler = new Handler();
    private Runnable longPress;

    // 自动滚动
    private boolean auto;
    private boolean autoOnReturn;
    private long lastTick;
    private float autoTravel;
    private float crownRemainder;
    private float crownBoundaryRemainder;
    private long lastCrownSpeedAdjust;
    private long lastSave;
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!auto) return;
            long now = SystemClock.uptimeMillis();
            float dt = Math.min(0.12f, (now - lastTick) / 1000f);
            lastTick = now;
            // Keep the last viewport visible for its reading time, even in a one-screen chapter.
            autoTravel += speedPx() * dt;
            scrollY = Math.min(maxScroll, autoTravel);
            if (autoTravel >= totalHeight) {
                if (chapterIndex + 1 < book.chapterCount()) {
                    chapterIndex++;
                    buildChapter();
                    scrollY = 0;
                    autoTravel = 0;
                    fadeIn();
                    save();
                    handler.postDelayed(this, 30);
                } else {
                    auto = false;
                    save();
                    Toast.makeText(act, "已经到最后一章了", Toast.LENGTH_SHORT).show();
                    invalidate();
                }
                return;
            }
            long now2 = SystemClock.uptimeMillis();
            if (now2 - lastSave > 5000) {
                lastSave = now2;
                save();
            }
            invalidate();
            handler.postDelayed(this, 30);
        }
    };

    private long sessionStart;
    private long sessionStartWall;

    private final RectF rPill = new RectF();
    private final Path arcPath = new Path();
    private final RectF arcRect = new RectF();
    private final PathMeasure arcMeasure = new PathMeasure();
    private final TextPaint arcPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private float arcLen, arcRadius;
    private final SimpleDateFormat clock = new SimpleDateFormat("HH:mm", Locale.US);

    private float fadeAlpha = 1f;
    private ValueAnimator fadeAnim;

    public ReaderView(MainActivity a, Book b) {
        super(a);
        book = b;
        scroller = new OverScroller(a);
        arcPaint.setTypeface(Ui.TITLE_FACE);
        small.setTypeface(Ui.LABEL_FACE);
        for (int i = 0; i < heads.length; i++) heads[i] = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        reloadPrefs();
        Prefs.setLastBook(a, b.file().getName());
        Prefs.setReadingActive(a, true);
    }

    private void reloadPrefs() {
        fontSize = Prefs.fontSize(act);
        linePct = Prefs.lineSpacing(act);
        theme = Prefs.theme(act);
        style = Prefs.style(act);
        uiDpi = Prefs.dpi(act);
        fontFace = Prefs.fontFace(act);
        cleanText = Prefs.cleanText(act);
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
        metrics(w, h);
        buildArc(w, h);
        if (!restored) {
            restored = true;
            chapterIndex = Math.max(0, Math.min(Prefs.chapter(act, book.file().getName()),
                    book.chapterCount() - 1));
            buildChapter();
            jumpToOffset(Prefs.offset(act, book.file().getName()));
        } else {
            buildChapter();
        }
        applyPendingBookmark();
    }

    private void applyPendingBookmark() {
        if (pendingChapter < 0 || contentW <= 0) return;
        int ch = pendingChapter;
        int off = pendingOffset;
        pendingChapter = -1;
        openBookmark(ch, off);
    }

    /** 从全局书签打开书时，在首次布局完成后跳到指定位置。 */
    void setInitialBookmark(int chapter, int offset) {
        pendingChapter = Math.max(0, chapter);
        pendingOffset = Math.max(0, offset);
    }

    @Override
    public void onShown() {
        startSession();
        int f = Prefs.fontSize(act);
        int l = Prefs.lineSpacing(act);
        int t = Prefs.theme(act);
        int st = Prefs.style(act);
        int dpi = Prefs.dpi(act);
        int ff = Prefs.fontFace(act);
        boolean clean = Prefs.cleanText(act);
        applyBrightness();
        boolean changed = f != fontSize || l != linePct || t != theme || st != style
                || dpi != uiDpi || ff != fontFace || clean != cleanText;
        if (changed && contentW > 0) {
            int off = charOffset();
            fontSize = f;
            linePct = l;
            theme = t;
            style = st;
            uiDpi = dpi;
            fontFace = ff;
            cleanText = clean;
            metrics(getWidth(), getHeight());
            buildChapter();
            jumpToOffset(off);
        } else {
            fontSize = f;
            linePct = l;
            theme = t;
            style = st;
            uiDpi = dpi;
        }
        applyPendingBookmark();
        if (autoOnReturn) {
            autoOnReturn = false;
            startAuto();
        }
        invalidate();
    }

    @Override
    protected boolean swipeBackEnabled() { return false; }

    int chapterIndex() { return chapterIndex; }

    /** 阅读菜单用：跳到上一章/下一章并留在阅读页。 */
    void menuPrevChapter() { prevChapter(); }

    void menuNextChapter() { nextChapter(); }

    int percentNow() { return percent(); }

    int bookReadingSeconds() {
        int sec = Prefs.bookSeconds(act, book.file().getName());
        if (sessionStart > 0) {
            sec += (int) ((SystemClock.uptimeMillis() - sessionStart) / 1000);
        }
        return sec;
    }

    // ---- 书签 ----

    int bookmarkChapter() { return chapterIndex; }

    int bookmarkOffset() { return charOffset(); }

    int bookmarkPercent() { return percent(); }

    String bookmarkChapterTitle() { return book.chapterTitle(chapterIndex); }

    boolean bookmarkExists() {
        return Bookmarks.hasNear(act, book.file().getName(), chapterIndex, charOffset());
    }

    boolean addBookmarkHere() {
        Bookmark b = new Bookmark(chapterIndex, charOffset(), percent(), bookmarkChapterTitle(),
                bookmarkSnippet(), System.currentTimeMillis());
        return Bookmarks.add(act, book.file().getName(), b);
    }

    private int bookmarkOriginChapter = -1;
    private int bookmarkOriginOffset;

    boolean hasBookmarkOrigin() { return bookmarkOriginChapter >= 0; }

    void returnToBookmarkOrigin() {
        if (!hasBookmarkOrigin()) return;
        int originChapter = bookmarkOriginChapter;
        int originOffset = bookmarkOriginOffset;
        stopAuto();
        autoOnReturn = false;
        chapterIndex = originChapter;
        buildChapter();
        jumpToOffset(originOffset);
        bookmarkOriginChapter = -1;
        fadeIn();
        save();
        invalidate();
    }

    void openBookmark(int chapter, int offset) {
        // Keep the first origin when visiting several bookmarks in succession.
        if (!hasBookmarkOrigin()) {
            bookmarkOriginChapter = chapterIndex;
            bookmarkOriginOffset = charOffset();
        }
        stopAuto();
        autoOnReturn = false;
        chapterIndex = Math.max(0, Math.min(chapter, book.chapterCount() - 1));
        buildChapter();
        scrollY = 0;
        jumpToOffset(Math.max(0, offset));
        fadeIn();
        save();
        invalidate();
    }

    void openSearchResult(int ch, int offset, int length) {
        stopAuto();
        autoOnReturn = false;
        searchChapter = ch;
        searchOffset = offset;
        searchLength = length;
        openBookmark(ch, offset);
    }

    /** 当前位置往后取一小段正文，去掉换行，作为书签摘录。 */
    String bookmarkSnippet() {
        if (blocks == null || blocks.isEmpty()) return book.chapterTitle(chapterIndex);
        int off = charOffset();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < blocks.size(); i++) {
            Block b = blocks.get(i);
            if (b.type != Block.TEXT && b.type != Block.HEADING) continue;
            String text = b.text == null ? "" : b.text.toString();
            int start = i < charOffsets.length ? charOffsets[i] : 0;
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
        if (s.isEmpty()) s = book.chapterTitle(chapterIndex);
        if (s.length() > 32) s = s.substring(0, 32) + "…";
        return s;
    }

    private void startSession() {
        if (sessionStart == 0) {
            sessionStart = SystemClock.uptimeMillis();
            sessionStartWall = System.currentTimeMillis();
        }
    }

    private void endSession() {
        if (sessionStart > 0) {
            int sec = (int) ((SystemClock.uptimeMillis() - sessionStart) / 1000);
            Prefs.addReading(act, book.file().getName(), sec, sessionStartWall);
            sessionStart = 0;
            sessionStartWall = 0;
        }
    }

    void setAutoOnReturn(boolean on) {
        autoOnReturn = on;
    }

    void openChapter(int ch) {
        chapterIndex = Math.max(0, Math.min(ch, book.chapterCount() - 1));
        buildChapter();
        scrollY = 0;
        fadeIn();
        save();
        invalidate();
    }

    private void applyBrightness() {
        try {
            WindowManager.LayoutParams lp = act.getWindow().getAttributes();
            int b = Prefs.brightness(act);
            lp.screenBrightness = b < 0 ? -1f : Math.max(0.1f, b / 100f);
            act.getWindow().setAttributes(lp);
        } catch (Exception ignored) {
        }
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

    private void buildChapter() {
        if (contentW <= 0) return;
        paints();
        try {
            chapter = book.chapter(chapterIndex);
        } catch (Exception e) {
            chapter = new Chapter();
            chapter.title = book.chapterTitle(chapterIndex);
        }
        blocks = chapter.blocks;
        ArrayList<Block> displayBlocks = new ArrayList<Block>();
        if (chapterIndex > 0) {
            String prevTitle = book.chapterTitle(chapterIndex - 1);
            displayBlocks.add(Block.navPrev("‹ 上一章 · " + prevTitle));
        }
        displayBlocks.addAll(blocks);
        if (chapterIndex + 1 < book.chapterCount()) {
            String nextTitle = book.chapterTitle(chapterIndex + 1);
            displayBlocks.add(Block.navNext("下一章 · " + nextTitle + " ›"));
        } else {
            displayBlocks.add(Block.end());
        }
        blocks = displayBlocks;

        int n = blocks.size();
        tops = new int[n + 1];
        charOffsets = new int[n + 1];
        float gap = Ui.dp(act, 7);
        int y = 0, chars = 0;
        for (int i = 0; i < n; i++) {
            Block b = blocks.get(i);
            tops[i] = y;
            charOffsets[i] = chars;
            switch (b.type) {
                case Block.TEXT:
                case Block.HEADING:
                    y += Math.max(0, Math.round(cssLength(b.marginTop, tp.getTextSize(), contentW, 0)));
                    tops[i] = y;
                    b.layout = build(b, chars);
                    b.height = b.layout.getHeight();
                    if (b.type == Block.HEADING) {
                        y += Ui.dpi(act, 6);
                        tops[i] = y;
                        b.height += Ui.dpi(act, 4);
                    }
                    chars += b.text.length();
                    break;
                case Block.IMAGE:
                    if (b.bitmap == null && b.image != null) b.bitmap = book.image(b.image, contentW);
                    if (b.bitmap != null && b.bitmap.getWidth() > 0) {
                        int h = (int) (b.bitmap.getHeight() * (contentW / (float) b.bitmap.getWidth()));
                        b.height = Math.min(h, contentH * 2);
                    } else {
                        b.height = Ui.dpi(act, 36);
                    }
                    break;
                case Block.NAV_PREV:
                case Block.NAV_NEXT:
                    b.height = (int) (44 * Ui.unit(act));
                    break;
                case Block.END:
                    b.height = (int) (36 * Ui.unit(act));
                    break;
                default:
                    b.height = Ui.dpi(act, 10);
                    break;
            }
            y += b.height + (int) gap;
            if (b.type == Block.TEXT || b.type == Block.HEADING)
                y += Math.max(0, Math.round(cssLength(b.marginBottom, tp.getTextSize(), contentW, 0)));
        }
        tops[n] = y;
        charOffsets[n] = chars;
        totalHeight = y;
        maxScroll = Math.max(0, totalHeight - contentH);
        if (scrollY > maxScroll) scrollY = maxScroll;
        if (scrollY < 0) scrollY = 0;
    }

    /** CSS lengths are resolved against the reader font and clamped for watch screens. */
    private float cssLength(String value, float em, int width, float fallback) {
        if (value == null) return fallback;
        String v = value.trim().toLowerCase(Locale.US);
        try {
            float multiplier = Ui.unit(act);
            if (v.endsWith("rem")) { multiplier = tp.getTextSize(); v = v.substring(0, v.length() - 3); }
            else if (v.endsWith("em")) { multiplier = em; v = v.substring(0, v.length() - 2); }
            else if (v.endsWith("px")) v = v.substring(0, v.length() - 2);
            else if (v.endsWith("pt")) { multiplier *= 4f / 3f; v = v.substring(0, v.length() - 2); }
            else if (v.endsWith("%")) { multiplier = width / 100f; v = v.substring(0, v.length() - 1); }
            float result = Float.parseFloat(v) * multiplier;
            return Float.isFinite(result) ? Math.max(-width * .25f, Math.min(width * .35f, result)) : fallback;
        } catch (Exception ignored) { return fallback; }
    }

    private StaticLayout build(Block b, int blockOffset) {
        TextPaint paint = b.type == Block.HEADING ? heads[Math.max(1, Math.min(6, b.level))] : tp;
        int left = Math.max(0, Math.round(cssLength(b.marginLeft, paint.getTextSize(), contentW, 0)));
        int right = Math.max(0, Math.round(cssLength(b.marginRight, paint.getTextSize(), contentW, 0)));
        int width = Math.max(20, contentW - left - right);
        b.drawLeft = Math.max(0, Math.round(cssLength(b.marginLeft, tp.getTextSize(), contentW, 0)));
        SpannableStringBuilder text = new SpannableStringBuilder(b.text);
        if (chapterIndex == searchChapter && searchLength > 0) {
            int start = Math.max(0, searchOffset - blockOffset);
            int end = Math.min(text.length(), searchOffset + searchLength - blockOffset);
            if (start < end) text.setSpan(new android.text.style.BackgroundColorSpan(
                    Ui.palette(act)[Ui.C_PRIMARY_CONTAINER]), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (text.length() > 0) {
            float defaultIndent = b.type == Block.TEXT && cleanText
                    && text.charAt(0) != ' ' && text.charAt(0) != '\u3000' ? paint.getTextSize() * 2 : 0;
            int indent = Math.round(cssLength(b.textIndent, paint.getTextSize(), width, defaultIndent));
            if (indent != 0) text.setSpan(new LeadingMarginSpan.Standard(indent, 0),
                    0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        CharSequence styled = ChineseTypography.apply(text, paint, Math.max(1, width
                - Math.max(0, Math.round(cssLength(b.textIndent, paint.getTextSize(), width, 0)))));
        StaticLayout.Builder builder = StaticLayout.Builder.obtain(styled, 0, styled.length(), paint, width)
                .setLineSpacing(0f, Math.max(1.1f, linePct / 100f))
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .setIncludePad(false);
        String alignment = b.alignment;
        if (b.center || "center".equals(alignment)) builder.setAlignment(Layout.Alignment.ALIGN_CENTER);
        else if ("right".equals(alignment) || "end".equals(alignment)) builder.setAlignment(Layout.Alignment.ALIGN_OPPOSITE);
        else builder.setAlignment(Layout.Alignment.ALIGN_NORMAL);
        if (!b.center && b.type == Block.TEXT && (alignment == null || "justify".equals(alignment)))
            builder.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD);
        return builder.build();
    }

    private int findFirst(float y) {
        int lo = 0, hi = tops.length - 2, ans = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (tops[mid] <= y) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return Math.min(ans, tops.length - 2);
    }

    private int charOffset() {
        if (blocks == null || blocks.isEmpty()) return 0;
        int i = findFirst(scrollY);
        Block b = blocks.get(i);
        int off = charOffsets[i];
        if ((b.type == Block.TEXT || b.type == Block.HEADING) && b.layout != null) {
            int local = Math.max(0, (int) (scrollY - tops[i]));
            off += b.layout.getLineStart(b.layout.getLineForVertical(local));
        }
        return off;
    }

    private void jumpToOffset(int off) {
        if (blocks == null || blocks.isEmpty()) {
            scrollY = 0;
            return;
        }
        if (off <= 0) {
            scrollY = 0;
            scroller.forceFinished(true);
            invalidate();
            return;
        }
        int n = blocks.size();
        int idx = 0;
        for (int i = 0; i < n; i++) {
            if (charOffsets[i] <= off) idx = i;
            else break;
        }
        Block b = blocks.get(idx);
        float y = tops[idx];
        if ((b.type == Block.TEXT || b.type == Block.HEADING) && b.layout != null) {
            int local = Math.max(0, Math.min(off - charOffsets[idx], b.text.length()));
            y += b.layout.getLineTop(b.layout.getLineForOffset(local));
        }
        scrollY = Math.max(0, Math.min(maxScroll, y));
        scroller.forceFinished(true);
        invalidate();
    }

    private int percent() {
        return book.percent(chapterIndex, charOffset(), chapter == null ? 0 : chapter.chars);
    }

    private void save() {
        if (!restored) return;
        String k = book.file().getName();
        Prefs.setPos(act, k, chapterIndex, charOffset(), percent());
        Prefs.setLastChapterTitle(act, k, book.chapterTitle(chapterIndex));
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

    private float speedPx() {
        return Prefs.autoSpeed(act);
    }

    private void startAuto() {
        if (auto) return;
        scroller.forceFinished(true);
        auto = true;
        autoTravel = scrollY;
        crownRemainder = 0;
        crownBoundaryRemainder = 0;
        lastTick = SystemClock.uptimeMillis();
        handler.post(ticker);
        invalidate();
    }

    private void stopAuto() {
        if (!auto) return;
        auto = false;
        handler.removeCallbacks(ticker);
        invalidate();
    }

    private void nextChapter() {
        if (chapterIndex + 1 < book.chapterCount()) {
            chapterIndex++;
            buildChapter();
            scrollY = 0;
            fadeIn();
            save();
            invalidate();
        } else {
            Toast.makeText(act, "已经是最后一章了", Toast.LENGTH_SHORT).show();
        }
    }

    private void prevChapter() {
        if (chapterIndex > 0) {
            chapterIndex--;
            buildChapter();
            scrollY = maxScroll;
            fadeIn();
            save();
            invalidate();
        } else {
            Toast.makeText(act, "已经是第一章了", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[0]);
        float d = Ui.unit(act);

        // 章节名：沿圆屏上缘弧线绘制（弱化饱和度，减少正文阅读干扰）
        String head = book.chapterTitle(chapterIndex);
        if (head.length() > 20) head = head.substring(0, 19) + "…";
        arcPaint.setTextSize(Ui.sp(act, 12f));
        arcPaint.setColor(Ui.withAlpha(t[Ui.C_ON_SURFACE_VARIANT], 210));
        try { arcPaint.setLetterSpacing(0.08f); } catch (Exception ignored) { }
        float tw = arcPaint.measureText(head);
        c.drawTextOnPath(head, arcPath, Math.max(0f, (arcLen - tw) / 2f), 16 * d, arcPaint);

        if (blocks != null && !blocks.isEmpty()) {
            int layer = fadeAlpha < 0.999f
                    ? c.saveLayerAlpha(0, 0, getWidth(), getHeight(), (int) (fadeAlpha * 255)) : -1;
            c.save();
            c.clipRect(padX, padTop, padX + contentW, padTop + contentH);
            int first = findFirst(scrollY);
            for (int i = first; i < blocks.size(); i++) {
                float y = padTop + tops[i] - scrollY;
                if (y > padTop + contentH) break;
                Block b = blocks.get(i);
                if (b.type == Block.TEXT || b.type == Block.HEADING) {
                    if (b.layout != null) {
                        c.save();
                        c.translate(padX + b.drawLeft, y);
                        b.layout.draw(c);
                        c.restore();
                    }
                } else if (b.type == Block.IMAGE) {
                    blockRect.set(padX, y, padX + contentW, y + b.height);
                    float imgRadius = 12 * d;
                    if (b.bitmap != null) {
                        c.save();
                        imageClipPath.reset();
                        imageClipPath.addRoundRect(blockRect, imgRadius, imgRadius, Path.Direction.CW);
                        c.clipPath(imageClipPath);
                        c.drawBitmap(b.bitmap, null, blockRect, null);
                        c.restore();
                    } else {
                        imgBg.setColor(t[Ui.C_SURFACE_HIGH]);
                        c.drawRoundRect(blockRect, imgRadius, imgRadius, imgBg);
                    }
                } else if (b.type == Block.HR) {
                    Ui.drawDivider(act, c, padX, y + b.height / 2f, padX + contentW,
                            Ui.withAlpha(t[Ui.C_OUTLINE], 90));
                } else if (b.type == Block.NAV_PREV || b.type == Block.NAV_NEXT) {
                    blockRect.set(padX, y, padX + contentW, y + b.height);
                    boolean isNext = b.type == Block.NAV_NEXT;
                    panelPaint.setColor(isNext ? t[Ui.C_PRIMARY_CONTAINER] : t[Ui.C_SURFACE_LOW]);
                    float rRadius = Ui.buttonRadius(act, b.height);
                    c.drawRoundRect(blockRect, rRadius, rRadius, panelPaint);
                    label.setTextSize(Ui.sp(act, 12.5f));
                    label.setTypeface(Ui.LABEL_FACE);
                    label.setColor(isNext ? t[Ui.C_ON_PRIMARY_CONTAINER] : t[Ui.C_ON_SURFACE]);
                    String text = b.text != null ? b.text.toString() : "";
                    String shown = Ui.ellipsis(label, text, blockRect.width() - 20 * d);
                    float tx = blockRect.centerX() - label.measureText(shown) / 2f;
                    float ty = blockRect.centerY() + label.getTextSize() * 0.35f;
                    c.drawText(shown, tx, ty, label);
                } else if (b.type == Block.END) {
                    small.setTextSize(Ui.sp(act, 11f));
                    small.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
                    small.setTypeface(Ui.BODY_FACE);
                    String text = b.text != null ? b.text.toString() : "— 全书完 —";
                    float tx = (getWidth() - small.measureText(text)) / 2f;
                    float ty = y + b.height / 2f + small.getTextSize() * 0.35f;
                    c.drawText(text, tx, ty, small);
                }
            }
            drawContentEdgeFade(c, t[0], d);
            c.restore();
            if (layer >= 0) c.restoreToCount(layer);

        }

        // 左右贴边弧形状态
        drawSide(c, t, d);
        drawPill(c, t, d);
    }

    /** 极窄上下边缘渐隐，减轻滚动时首尾行被硬裁剪的生硬感。 */
    private void drawContentEdgeFade(Canvas c, int bg, float d) {
        float fadeH = Math.min(9 * d, contentH * 0.12f);
        if (fadeH <= 1f) return;
        int clear = bg & 0x00FFFFFF;
        if (scrollY > 1f) {
            float topAlpha = Math.min(1f, scrollY / (12 * d));
            int topColor = Ui.withAlpha(bg, Math.round(255 * topAlpha));
            edgeFadePaint.setShader(new LinearGradient(0, padTop, 0, padTop + fadeH,
                    topColor, clear, Shader.TileMode.CLAMP));
            c.drawRect(padX, padTop, padX + contentW, padTop + fadeH, edgeFadePaint);
        }
        if (maxScroll > 1 && scrollY < maxScroll - 1f) {
            float bottomAlpha = Math.min(1f, (maxScroll - scrollY) / (12 * d));
            int bottomColor = Ui.withAlpha(bg, Math.round(255 * bottomAlpha));
            float bottom = padTop + contentH;
            edgeFadePaint.setShader(new LinearGradient(0, bottom - fadeH, 0, bottom,
                    clear, bottomColor, Shader.TileMode.CLAMP));
            c.drawRect(padX, bottom - fadeH, padX + contentW, bottom, edgeFadePaint);
        }
        edgeFadePaint.setShader(null);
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
        if (!auto) {
            // 非自动滚屏时弱化为轻量紧凑胶囊，减少底部视觉占位
            String s = "▶ 自动滚屏";
            float hh = 20 * d;
            float cy = getHeight() - padBottom + 10 * d + hh / 2f;
            small.setTextSize(9f * d);
            float tw = small.measureText(s);
            float ww = tw + 16 * d;
            rPill.set(getWidth() / 2f - ww / 2f, cy - hh / 2f, getWidth() / 2f + ww / 2f, cy + hh / 2f);
            panelPaint.setColor(Ui.withAlpha(t[Ui.C_SURFACE_HIGH], 170));
            small.setColor(Ui.withAlpha(t[Ui.C_ON_SURFACE_VARIANT], 215));
            c.drawRoundRect(rPill, Ui.buttonRadius(act, hh), Ui.buttonRadius(act, hh), panelPaint);
            c.drawText(s, getWidth() / 2f - tw / 2f, cy + small.getTextSize() * 0.35f, small);
            small.setTextSize(Ui.sp(act, 10.5f));
            return;
        }
        String s = "❚❚ 自动滚屏 · " + Prefs.autoSpeed(act) + " px/s";
        float hh = 24 * d;
        float cy = getHeight() - padBottom + 8 * d + hh / 2f;
        float radius = Math.min(getWidth(), getHeight()) / 2f;
        float dy = Math.abs(cy - getHeight() / 2f) + hh / 2f;
        float chord = 2f * (float) Math.sqrt(Math.max(0, radius * radius - dy * dy));
        float maxText = Math.max(1, chord - 22 * d);
        small.setTextSize(9.5f * d);
        if (small.measureText(s) > maxText) s = "❚❚ " + Prefs.autoSpeed(act) + " px/s";
        float tw = small.measureText(s);
        if (tw > maxText) {
            small.setTextSize(small.getTextSize() * maxText / tw);
            tw = small.measureText(s);
        }
        float ww = tw + 18 * d;
        rPill.set(getWidth() / 2f - ww / 2f, cy - hh / 2f, getWidth() / 2f + ww / 2f, cy + hh / 2f);
        panelPaint.setColor(t[Ui.C_PRIMARY]);
        small.setColor(t[Ui.C_ON_PRIMARY]);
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
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                scroller.forceFinished(true);
                // 不在按下时立刻停自动滚屏，否则点按胶囊会「停一下又立刻开」，
                // 看起来就像按钮不切换；改为抬手时按落点决定。
                autoAtDown = auto;
                pillDown = inPill(e.getX(), e.getY());
                lastY = e.getY();
                totalDy = 0;
                overscroll = 0;
                moved = false;
                if (tracker == null) tracker = VelocityTracker.obtain();
                tracker.clear();
                tracker.addMovement(e);
                longPress = new Runnable() {
                    @Override
                    public void run() {
                        boolean was = auto;
                        stopAuto();
                        Haptics.tick(act);
                        act.setScreen(new ReaderMenuView(act, ReaderView.this, book, was));
                    }
                };
                handler.postDelayed(longPress, Ui.READER_LONG_PRESS_MS);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (tracker != null) tracker.addMovement(e);
                float dy = e.getY() - lastY;
                lastY = e.getY();
                totalDy += dy;
                float slop = Ui.dp(act, pillDown ? 18 : 8);
                if (!moved && Math.abs(totalDy) > slop) {
                    moved = true;
                    handler.removeCallbacks(longPress);
                    if (auto) stopAuto();
                }
                if (moved) {
                    float ny = scrollY - dy * Prefs.touchGain(act);
                    if (ny < 0) {
                        overscroll = Math.min(0, overscroll) + ny;
                        ny = 0;
                    } else if (ny > maxScroll) {
                        overscroll = Math.max(0, overscroll) + ny - maxScroll;
                        ny = maxScroll;
                    } else {
                        overscroll = 0;
                    }
                    scrollY = ny;
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                handler.removeCallbacks(longPress);
                if (!moved) {
                    boolean onPill = pillDown || inPill(e.getX(), e.getY());
                    boolean wasAuto = autoAtDown;
                    autoAtDown = false;
                    pillDown = false;
                    recycleTracker();
                    if (onPill) {
                        if (wasAuto) stopAuto();
                        else startAuto();
                        Haptics.click(act);
                        return true;
                    }
                    if (wasAuto) {
                        // 自动滚屏中单击正文只暂停，不再顺便翻页
                        if (auto) stopAuto();
                        return true;
                    }
                    tap(e.getX(), e.getY());
                    return true;
                }
                autoAtDown = false;
                pillDown = false;
                float vy = 0;
                if (tracker != null) {
                    tracker.addMovement(e);
                    tracker.computeCurrentVelocity(1000);
                    vy = tracker.getYVelocity();
                    recycleTracker();
                }
                if (Math.abs(overscroll) > Ui.dp(act, 36)) {
                    if (overscroll < 0) prevChapter();
                    else nextChapter();
                } else if (Math.abs(vy) > 250 && maxScroll > 0) {
                    scroller.fling(0, (int) scrollY, 0, (int) -vy, 0, 0, 0, maxScroll);
                    invalidate();
                }
                save();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(longPress);
                if (autoAtDown && auto) stopAuto();
                autoAtDown = false;
                pillDown = false;
                recycleTracker();
                return true;
        }
        return true;
    }

    /** 自动滚屏胶囊的点击判定，额外留 8dp 容差。 */
    private boolean inPill(float x, float y) {
        float hit = Ui.dp(act, 8);
        return x > rPill.left - hit && x < rPill.right + hit
                && y > rPill.top - hit && y < rPill.bottom + hit;
    }

    private void recycleTracker() {
        if (tracker != null) {
            tracker.recycle();
            tracker = null;
        }
    }

    private void tap(float x, float y) {
        // 先检查是否点击了页面开头的“上一章”或末尾的“下一章”按钮卡片
        if (blocks != null && !blocks.isEmpty()) {
            float contentY = y - padTop + scrollY;
            if (x >= padX && x <= padX + contentW) {
                int idx = findFirst(contentY);
                if (idx >= 0 && idx < blocks.size()) {
                    Block b = blocks.get(idx);
                    float by = tops[idx];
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
        if (!Prefs.tapToPage(act)) return;
        if (blocks != null && !blocks.isEmpty()) {
            float contentY = y - padTop + scrollY;
            int idx = findFirst(contentY);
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
        stopAuto();
        scroller.forceFinished(true);
        int step = (int) (contentH * 0.85f);
        if (y > getHeight() / 2f) {
            if (scrollY >= maxScroll) {
                nextChapter();
            } else {
                scroller.startScroll(0, (int) scrollY, 0, Math.min(step, maxScroll - (int) scrollY), 220);
                invalidate();
            }
        } else {
            if (scrollY <= 0) {
                prevChapter();
            } else {
                scroller.startScroll(0, (int) scrollY, 0, -Math.min(step, (int) scrollY), 220);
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
        float v = Prefs.crownDelta(act, rawDelta);
        if (auto) {
            if (crownRemainder * v < 0) crownRemainder = 0;
            crownRemainder += v * (Prefs.crownSensitivity(act) / 100f);
            int steps = (int) (crownRemainder / 4f);
            if (steps != 0) {
                crownRemainder -= steps * 4f;
                long now = SystemClock.uptimeMillis();
                if (now - lastCrownSpeedAdjust >= 80L) {
                    lastCrownSpeedAdjust = now;
                    int before = Prefs.autoSpeed(act);
                    int after = Math.max(Prefs.AUTO_SPEED_MIN,
                            Math.min(Prefs.AUTO_SPEED_MAX, before + Integer.signum(steps) * 5));
                    if (after != before) {
                        Prefs.setAutoSpeed(act, after);
                        Haptics.tick(act);
                        invalidate();
                    }
                }
            }
            return true;
        }
        scroller.forceFinished(true);
        float step = Ui.dp(act, Prefs.crownScrollDp(act, rawDelta));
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
        save();
        endSession();
        Prefs.setReadingActive(act, false);
        act.showLibrary();
    }

    @Override
    public boolean onBack() {
        leaveToLibrary();
        return true;
    }

    private void cancelInput() {
        if (longPress != null) handler.removeCallbacks(longPress);
        recycleTracker();
        scroller.forceFinished(true);
    }

    @Override
    public void onPause() {
        cancelInput();
        stopAuto();
        save();
        endSession();
    }

    @Override
    public void onResume() {
        startSession();
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelInput();
        stopAuto();
        save();
        endSession();
        super.onDetachedFromWindow();
    }
}

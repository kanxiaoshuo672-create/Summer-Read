package com.dsh.watchreader;

import android.graphics.Canvas;
import github.summer_moon.dsh.R;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * 长按阅读页打开的整页菜单。
 *
 * M3E：章节概览 + 并排快捷入口 + 控制行，强调视觉层级。
 * MIUIX：分区紧凑列表，操作文字使用蓝色强调。
 */
public class ReaderMenuView extends Screen {

    private static final int SPEED = 2;
    private static final int[] FONTS = {12, 14, 16, 18, 20};
    private static final int CROWN = 10;
    private static final int ORIGIN = 11;
    private static final int FONT_SIZE = 12;
    private static final int SEARCH = 13;
    private static final int[] TITLES = {
            R.string.toc, R.string.auto_scroll, R.string.speed, R.string.read_progress,
            R.string.settings, R.string.bookmarks, R.string.previous_chapter, R.string.next_chapter,
            R.string.return_library, R.string.return_reader, R.string.crown_sensitivity,
            R.string.return_bookmark_origin, R.string.font_size, R.string.book_search
    };
    private static final int[] MIUIX_ORDER = {ORIGIN, 9, 6, 7, 0, 5, SEARCH, 1, SPEED, 4, FONT_SIZE, CROWN, 8};

    private final ReaderView reader;
    private final Book book;
    private boolean autoOn;
    private final int bookmarkCount;

    private final TextPaint head = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint row = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint val = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tiny = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accent = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chip = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF[] rects = new RectF[TITLES.length];
    private final RectF hero = new RectF();
    private final RectF speedMinus = new RectF();
    private final RectF speedPlus = new RectF();
    private final RectF crownMinus = new RectF();
    private final RectF crownPlus = new RectF();
    private final RectF fontMinus = new RectF();
    private final RectF fontPlus = new RectF();
    private final float[] sectionY = new float[4];

    private float headerTop, contentH, pad;
    private int scroll;
    private float downX, downY;
    private int downScroll;
    private boolean verticalDrag;
    private int downItem = -1;
    private int downDirection;
    private boolean dragged;

    public ReaderMenuView(MainActivity a, ReaderView reader, Book book, boolean initialAuto) {
        super(a);
        this.reader = reader;
        this.book = book;
        this.autoOn = initialAuto;
        bookmarkCount = Bookmarks.count(a, book.file().getName());
        for (int i = 0; i < rects.length; i++) rects[i] = new RectF();
        head.setTextSize(Ui.headlineSize(a));
        head.setTypeface(Ui.TITLE_FACE);
        row.setTextSize(Ui.sp(a, 14));
        row.setTypeface(Ui.LABEL_FACE);
        val.setTextSize(Ui.sp(a, 11));
        val.setTypeface(Ui.BODY_FACE);
        tiny.setTextSize(Ui.sp(a, 9.5f));
        tiny.setTypeface(Ui.BODY_FACE);
    }

    private void layout() {
        if (getWidth() <= 0 || getHeight() <= 0) return;
        float d = Ui.unit(act);
        pad = (Ui.isMiuix(act) ? 24 : 16) * d;
        headerTop = 42 * d;
        if (Ui.isMiuix(act)) layoutMiuix(d);
        else layoutM3(d);
        int max = maxScroll();
        scroll = Math.max(0, Math.min(max, scroll));
    }

    private void layoutM3(float d) {
        float w = getWidth();
        float gap = 8 * d;
        float left = pad;
        float right = w - pad;
        hero.set(left, 48 * d, right, 48 * d + 72 * d);
        float y = hero.bottom + 7 * d;
        if (reader.hasBookmarkOrigin()) y = addRow(ORIGIN, left, right, y, 44 * d, gap);

        // 1. 上方放置主要快捷功能：继续阅读、上一章、下一章、目录、书签
        rects[9].set(left, y, right, y + 46 * d); // 继续阅读 / 返回阅读
        y += 46 * d + gap;

        float half = (right - left - gap) / 2f;
        rects[6].set(left, y, left + half, y + 44 * d); // 上一章
        rects[7].set(left + half + gap, y, right, y + 44 * d); // 下一章
        y += 44 * d + gap;

        float tileW = (right - left - gap) / 2f;
        float tileH = 54 * d;
        rects[0].set(left, y, left + tileW, y + tileH); // 目录
        rects[5].set(left + tileW + gap, y, right, y + tileH); // 书签
        y += tileH + 8 * d;
        y = addRow(SEARCH, left, right, y, 44 * d, 10 * d);

        // 2. 中间位置放置自动滚动与速度调节
        rects[1].set(left, y, right, y + 48 * d); // 自动滚动开关
        y += 48 * d + 7 * d;
        y = addRow(SPEED, left, right, y, 52 * d, 10 * d); // 自动滚动速度

        // 3. 往下放字号调节、设置、灵敏度、返回书架
        y = addRow(FONT_SIZE, left, right, y, 52 * d, 7 * d); // 字号调节
        rects[4].set(left, y, right, y + 44 * d); // 设置
        y += 44 * d + 7 * d;
        y = addRow(CROWN, left, right, y, 52 * d, 7 * d); // 表冠灵敏度
        layoutSteppers(d, 30 * d);

        rects[8].set(left, y, right, y + 42 * d); // 返回书架
        contentH = y + 42 * d + Math.max(24 * d, getHeight() * .14f);
    }

    private void layoutMiuix(float d) {
        float left = 24 * d;
        float right = getWidth() - left;
        float y = 53 * d;
        float rh = 44 * d;
        float gap = 5 * d;
        sectionY[0] = y; // 章节与阅读
        y += 16 * d;
        if (reader.hasBookmarkOrigin()) y = addRow(ORIGIN, left, right, y, rh, gap);
        y = addRow(9, left, right, y, rh, gap); // 继续阅读
        y = addRow(6, left, right, y, rh, gap); // 上一章
        y = addRow(7, left, right, y, rh, gap); // 下一章
        y = addRow(0, left, right, y, rh, gap); // 目录
        y = addRow(5, left, right, y, rh, gap + 5 * d); // 书签
        y = addRow(SEARCH, left, right, y, rh, gap);
        sectionY[1] = y; // 控制与自动滚动
        y += 16 * d;
        y = addRow(1, left, right, y, rh, gap); // 自动滚动
        y = addRow(SPEED, left, right, y, rh, gap + 5 * d); // 速度
        sectionY[2] = y; // 外观与设置
        y += 16 * d;
        y = addRow(FONT_SIZE, left, right, y, rh, gap); // 字号
        y = addRow(4, left, right, y, rh, gap); // 设置
        y = addRow(CROWN, left, right, y, rh, gap + 5 * d); // 灵敏度
        layoutSteppers(d, 27 * d);
        sectionY[3] = y; // 离开
        y += 16 * d;
        y = addRow(8, left, right, y, rh, gap); // 返回书架
        contentH = y + Math.max(24 * d, getHeight() * .14f);
    }

    private void adjustFontSize(int dir) {
        int cur = Prefs.fontSize(act);
        int idx = 1;
        for (int i = 0; i < FONTS.length; i++) {
            if (FONTS[i] == cur) {
                idx = i;
                break;
            }
        }
        int next = FONTS[Math.max(0, Math.min(FONTS.length - 1, idx + dir))];
        Prefs.setFontSize(act, next);
    }

    private void layoutSteppers(float d, float size) {
        layoutStepper(rects[SPEED], speedMinus, speedPlus, d, size);
        layoutStepper(rects[FONT_SIZE], fontMinus, fontPlus, d, size);
        layoutStepper(rects[CROWN], crownMinus, crownPlus, d, size);
    }

    private void layoutStepper(RectF bounds, RectF minus, RectF plus, float d, float size) {
        float right = bounds.right - 12 * d;
        float top = bounds.centerY() - size / 2f;
        plus.set(right - size, top, right, top + size);
        minus.set(plus.left - 4 * d - size, top, plus.left - 4 * d, top + size);
    }

    private float addRow(int index, float left, float right, float y, float h, float gap) {
        rects[index].set(left, y, right, y + h);
        return y + h + gap;
    }

    private int maxScroll() {
        return (int) Math.max(0, contentH - getHeight() + 10 * Ui.unit(act));
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        layout();
    }

    @Override
    protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[Ui.C_BG]);
        float d = Ui.unit(act);
        head.setColor(t[Ui.C_ON_SURFACE]);
        if (Ui.isMiuix(act)) {
            c.drawText("阅读菜单", Math.max(pad, safeInset(34 * d + head.ascent())), 34 * d, head);
            drawMiuix(c, t, d);
        } else {
            String title = "阅读菜单";
            c.drawText(title, (getWidth() - head.measureText(title)) / 2f, 34 * d, head);
            drawM3(c, t, d);
        }
        Ui.drawScrollBlur(c, 0, headerTop, getWidth(), getHeight(), t[Ui.C_BG],
                scroll, maxScroll(), Ui.scrollBlurEdge(act));
    }

    private float safeInset(float y) {
        return Ui.roundScreenInset(getWidth(), getHeight(), y, Ui.dp(act, 2));
    }

    private void drawM3(Canvas c, int[] t, float d) {
        c.save();
        c.clipRect(0, headerTop, getWidth(), getHeight());
        float hy = hero.top - scroll;
        card.setColor(t[Ui.C_PRIMARY_CONTAINER]);
        c.drawRoundRect(hero.left, hy, hero.right, hy + hero.height(),
                Ui.xlRadius(act), Ui.xlRadius(act), card);
        tiny.setColor(t[Ui.C_ON_PRIMARY_CONTAINER]);
        c.drawText("正在阅读", hero.left + 14 * d, hy + 17 * d, tiny);

        // 在右上方展示书籍累计阅读时长（如：已读 1h20分）
        int bookSec = reader.bookReadingSeconds();
        String durText = "已读 " + Prefs.duration(bookSec);
        float durX = hero.right - 14 * d - tiny.measureText(durText);
        c.drawText(durText, durX, hy + 17 * d, tiny);

        row.setColor(t[Ui.C_ON_PRIMARY_CONTAINER]);
        row.setTextSize(Ui.sp(act, 15));
        String chapter = book.chapterTitle(reader.chapterIndex());
        val.setColor(t[Ui.C_ON_PRIMARY_CONTAINER]);
        val.setTextSize(Ui.sp(act, 22));
        String pct = reader.percentNow() + "%";
        float pctX = hero.right - 14 * d - val.measureText(pct);
        float chapterX = hero.left + 14 * d;
        c.drawText(Ui.ellipsis(row, chapter, pctX - chapterX - 8 * d), chapterX, hy + 38 * d, row);
        c.drawText(pct, pctX, hy + 36 * d, val);
        val.setTextSize(Ui.sp(act, 11));

        // 在 Hero 底部绘制 M3E 波浪进度条
        float barL = hero.left + 14 * d;
        float barR = hero.right - 14 * d;
        float barT = hy + 50 * d;
        float barB = barT + 6 * d;
        int barTrack = Ui.withAlpha(t[Ui.C_ON_PRIMARY_CONTAINER], 40);
        int barFill = t[Ui.C_ON_PRIMARY_CONTAINER];
        Ui.drawProgressBar(act, c, barL, barT, barR, barB, reader.percentNow() / 100f, barTrack, barFill);

        if (reader.hasBookmarkOrigin()) drawM3Action(c, t, d, shifted(rects[ORIGIN]),
                act.getString(R.string.return_bookmark_origin), false);

        // 1. 上方：继续阅读（强调主操作）、上一章/下一章、目录、书签
        drawM3Action(c, t, d, shifted(rects[9]), "继续阅读", true);
        drawM3Small(c, t, d, shifted(rects[6]), act.getString(R.string.previous_chapter), "‹");
        drawM3Small(c, t, d, shifted(rects[7]), act.getString(R.string.next_chapter), "›");
        drawM3Tile(c, t, d, shifted(rects[0]), 0);
        drawM3Tile(c, t, d, shifted(rects[5]), 5);
        drawM3Action(c, t, d, shifted(rects[SEARCH]), act.getString(R.string.book_search), false);

        // 2. 中间：自动滚动、滚动速度
        drawM3Wide(c, t, d, shifted(rects[1]), act.getString(R.string.auto_scroll), null, true);
        drawM3Stepper(c, t, d, SPEED, "滚动速度", Prefs.autoSpeed(act) + " px/s");

        // 3. 下方：字号调节、设置、灵敏度、返回书架
        drawM3Stepper(c, t, d, FONT_SIZE, act.getString(R.string.font_size), Prefs.fontSize(act) + " pt");
        drawM3Tile(c, t, d, shifted(rects[4]), 4);
        drawM3Stepper(c, t, d, CROWN, act.getString(R.string.crown_sensitivity), Prefs.crownSensitivity(act) + "%");
        drawM3Action(c, t, d, shifted(rects[8]), act.getString(R.string.return_library), false);
        c.restore();
    }

    private void drawM3Tile(Canvas c, int[] t, float d, RectF r, int type) {
        card.setColor(type == 4 ? t[Ui.C_SURFACE_LOW] : t[Ui.C_SECONDARY_CONTAINER]);
        c.drawRoundRect(r, Ui.cardRadius(act), Ui.cardRadius(act), card);
        row.setColor(type == 4 ? t[Ui.C_ON_SURFACE] : t[Ui.C_ON_SECONDARY_CONTAINER]);
        row.setTextSize(Ui.sp(act, 14.5f));
        if (type == 4) {
            Paint.FontMetrics rowFm = row.getFontMetrics();
            c.drawText(act.getString(TITLES[type]), r.left + 12 * d, r.centerY() - (rowFm.ascent + rowFm.descent) / 2f, row);
            tiny.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
            String hint = "字号与外观 ›";
            float right = r.right - 12 * d;
            Paint.FontMetrics hintFm = tiny.getFontMetrics();
            c.drawText(hint, right - tiny.measureText(hint), r.centerY() - (hintFm.ascent + hintFm.descent) / 2f, tiny);
            return;
        }
        c.drawText(act.getString(TITLES[type]), r.left + 10 * d, r.top + 24 * d, row);
        tiny.setColor(t[Ui.C_ON_SECONDARY_CONTAINER]);
        String sub = type == 0 ? book.chapterCount() + " 章" : bookmarkCount + " 个书签";
        c.drawText(Ui.ellipsis(tiny, sub, r.width() - 20 * d), r.left + 10 * d, r.top + 43 * d, tiny);
    }

    private void drawM3Wide(Canvas c, int[] t, float d, RectF r, String label, String value, boolean isAuto) {
        card.setColor(t[Ui.C_SURFACE_LOW]);
        c.drawRoundRect(r, Ui.cardRadius(act), Ui.cardRadius(act), card);
        row.setColor(t[Ui.C_ON_SURFACE]);
        row.setTextSize(Ui.sp(act, 14));
        float labelY = isAuto ? r.centerY() + row.getTextSize() * .35f : r.top + 21 * d;
        float textLeft = r.left + 14 * d;
        float textRight = isAuto ? r.right - 18 * d - Ui.switchWidth(act) : speedMinus.left - 4 * d;
        c.drawText(Ui.ellipsis(row, label, textRight - textLeft), textLeft, labelY, row);
        if (value != null) {
            val.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
            val.setTextSize(Ui.sp(act, 11));
            c.drawText(Ui.ellipsis(val, value, textRight - textLeft), textLeft, r.top + 40 * d, val);
        }
        if (isAuto) {
            float sw = Ui.switchWidth(act), sh = Ui.switchHeight(act);
            float sx = r.right - 14 * d - sw;
            float sy = r.centerY() - sh / 2f;
            Ui.drawSwitch(act, c, new RectF(sx, sy, sx + sw, sy + sh), accent, autoOn);
        }
    }

    private void drawM3Stepper(Canvas c, int[] t, float d, int type, String label, String value) {
        RectF r = shifted(rects[type]);
        RectF minus = shifted(type == SPEED ? speedMinus : type == FONT_SIZE ? fontMinus : crownMinus);
        RectF plus = shifted(type == SPEED ? speedPlus : type == FONT_SIZE ? fontPlus : crownPlus);
        drawM3Wide(c, t, d, r, label, value, false);
        float size = minus.height();
        chip.setColor(t[Ui.C_SECONDARY_CONTAINER]);
        c.drawRoundRect(minus, Ui.buttonRadius(act, size), Ui.buttonRadius(act, size), chip);
        c.drawRoundRect(plus, Ui.buttonRadius(act, size), Ui.buttonRadius(act, size), chip);
        val.setColor(t[Ui.C_ON_SECONDARY_CONTAINER]);
        val.setTextSize(Ui.sp(act, 17));
        c.drawText("−", minus.centerX() - val.measureText("−") / 2f,
                minus.centerY() + val.getTextSize() * .35f, val);
        c.drawText("+", plus.centerX() - val.measureText("+") / 2f,
                plus.centerY() + val.getTextSize() * .35f, val);
        val.setTextSize(Ui.sp(act, 11));
    }

    private void drawM3Small(Canvas c, int[] t, float d, RectF r, String label, String arrow) {
        card.setColor(t[Ui.C_SURFACE_LOW]);
        c.drawRoundRect(r, Ui.cardRadius(act), Ui.cardRadius(act), card);
        row.setColor(t[Ui.C_ON_SURFACE]);
        row.setTextSize(Ui.sp(act, 13.5f));
        String shown = Ui.ellipsis(row, arrow + " " + label, r.width() - 16 * d);
        c.drawText(shown, r.centerX() - row.measureText(shown) / 2f,
                r.centerY() + row.getTextSize() * .35f, row);
    }

    private void drawM3Action(Canvas c, int[] t, float d, RectF r, String label, boolean primary) {
        card.setColor(primary ? t[Ui.C_PRIMARY] : t[Ui.C_SECONDARY_CONTAINER]);
        c.drawRoundRect(r, Ui.buttonRadius(act, r.height()), Ui.buttonRadius(act, r.height()), card);
        row.setColor(primary ? t[Ui.C_ON_PRIMARY] : t[Ui.C_ON_SECONDARY_CONTAINER]);
        row.setTextSize(Ui.sp(act, 14));
        c.drawText(label, r.centerX() - row.measureText(label) / 2f,
                r.centerY() + row.getTextSize() * .35f, row);
    }

    private RectF shifted(RectF r) {
        return new RectF(r.left, r.top - scroll, r.right, r.bottom - scroll);
    }

    private void drawMiuix(Canvas c, int[] t, float d) {
        c.save();
        c.clipRect(0, headerTop, getWidth(), getHeight());
        String[] sections = {"阅读", "控制", "章节", "离开"};
        tiny.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        tiny.setTextSize(Ui.sp(act, 9.5f));
        for (int i = 0; i < sections.length; i++) {
            float y = sectionY[i] - scroll + 11 * d;
            Paint.FontMetrics fm = tiny.getFontMetrics();
            float x = Math.max(pad, Math.max(safeInset(y + fm.ascent), safeInset(y + fm.descent)));
            c.drawText(Ui.ellipsis(tiny, sections[i], getWidth() - 2 * x), x, y, tiny);
        }
        for (int i = 0; i < MIUIX_ORDER.length; i++) {
            int type = MIUIX_ORDER[i];
            if (type == ORIGIN && !reader.hasBookmarkOrigin()) continue;
            drawMiuixRow(c, t, d, shifted(rects[type]), type);
        }
        c.restore();
    }

    private void drawMiuixRow(Canvas c, int[] t, float d, RectF r, int type) {
        card.setColor(t[Ui.C_SURFACE]);
        c.drawRoundRect(r, Ui.cardRadius(act), Ui.cardRadius(act), card);
        row.setColor(type == 8 || type == 9 ? t[Ui.C_PRIMARY] : t[Ui.C_ON_SURFACE]);
        row.setTextSize(Ui.sp(act, 13.5f));
        float textLeft = r.left + 10 * d;
        boolean stepper = type == SPEED || type == CROWN || type == FONT_SIZE;
        float textRight = stepper ? speedMinus.left - 4 * d : type == 1
                ? r.right - 18 * d - Ui.switchWidth(act) : r.right - 36 * d;
        float textY = stepper ? r.top + 18 * d : r.centerY() + row.getTextSize() * .35f;
        String rowTitle = type == 9 ? "继续阅读" : act.getString(TITLES[type]);
        c.drawText(Ui.ellipsis(row, rowTitle, textRight - textLeft), textLeft, textY, row);
        if (stepper) {
            tiny.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
            String value = type == SPEED ? Prefs.autoSpeed(act) + " px/s"
                    : type == FONT_SIZE ? Prefs.fontSize(act) + " pt" : Prefs.crownSensitivity(act) + "%";
            c.drawText(Ui.ellipsis(tiny, value, textRight - textLeft),
                    textLeft, r.bottom - 8 * d, tiny);
        }
        val.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        val.setTextSize(Ui.sp(act, 11));
        if (type == 0 || type == 4 || type == SEARCH) {
            c.drawText("›", r.right - 18 * d, r.centerY() + 4 * d, val);
        } else if (type == 3) {
            c.drawText(reader.percentNow() + "%", r.right - 14 * d
                    - val.measureText(reader.percentNow() + "%"),
                    r.centerY() + val.getTextSize() * .35f, val);
        } else if (type == 5) {
            String n = bookmarkCount + " 个";
            c.drawText(n, r.right - 14 * d - val.measureText(n),
                    r.centerY() + val.getTextSize() * .35f, val);
        } else if (type == 1) {
            float sw = Ui.switchWidth(act), sh = Ui.switchHeight(act);
            float sx = r.right - 14 * d - sw;
            float sy = r.centerY() - sh / 2f;
            Ui.drawSwitch(act, c, new RectF(sx, sy, sx + sw, sy + sh), accent, autoOn);
        } else if (stepper) {
            RectF minus = shifted(type == SPEED ? speedMinus : type == FONT_SIZE ? fontMinus : crownMinus);
            RectF plus = shifted(type == SPEED ? speedPlus : type == FONT_SIZE ? fontPlus : crownPlus);
            float size = minus.height();
            chip.setColor(t[Ui.C_SURFACE_LOW]);
            c.drawRoundRect(minus, Ui.buttonRadius(act, size), Ui.buttonRadius(act, size), chip);
            c.drawRoundRect(plus, Ui.buttonRadius(act, size), Ui.buttonRadius(act, size), chip);
            val.setColor(t[Ui.C_PRIMARY]);
            c.drawText("−", minus.centerX() - val.measureText("−") / 2f,
                    minus.centerY() + val.getTextSize() * .35f, val);
            c.drawText("+", plus.centerX() - val.measureText("+") / 2f,
                    plus.centerY() + val.getTextSize() * .35f, val);
        } else if (type == 6 || type == 7 || type == 8 || type == 9) {
            c.drawText(type == 6 ? "‹" : "›", r.right - 18 * d,
                    r.centerY() + 4 * d, val);
        }
    }

    private int indexAt(float x, float y) {
        if (y < headerTop || y >= getHeight()) return -1;
        float yy = y + scroll;
        for (int i = 0; i < rects.length; i++) {
            if (rects[i].contains(x, yy)) return i;
        }
        return -1;
    }

    private int stepperAt(int type, float x, float y) {
        float yy = y + scroll;
        RectF minus = type == SPEED ? speedMinus : type == FONT_SIZE ? fontMinus : crownMinus;
        RectF plus = type == SPEED ? speedPlus : type == FONT_SIZE ? fontPlus : crownPlus;
        if (minus.contains(x, yy)) return -1;
        if (plus.contains(x, yy)) return 1;
        return 0;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x;
                downY = y;
                downScroll = scroll;
                dragged = false;
                downItem = indexAt(x, y);
                downDirection = downItem == SPEED || downItem == CROWN || downItem == FONT_SIZE
                        ? stepperAt(downItem, x, y) : 0;
                return true;
            case MotionEvent.ACTION_MOVE:
                float dx = Math.abs(x - downX), dy = Math.abs(y - downY);
                if (!dragged && Math.max(dx, dy) > 8 * Ui.unit(act)) {
                    dragged = true;
                    verticalDrag = dy >= dx;
                }
                if (dragged && verticalDrag) {
                    scroll = (int) Math.max(0, Math.min(maxScroll(), downScroll + (downY - y) * Prefs.touchGain(act)));
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!dragged && Math.max(Math.abs(x - downX), Math.abs(y - downY)) <= Ui.dp(act, 8)
                        && indexAt(x, y) == downItem) {
                    if (downDirection != 0 && downDirection == stepperAt(downItem, x, y)) {
                        if (downItem == SPEED) {
                            Prefs.adjustAutoSpeed(act, downDirection);
                        } else if (downItem == FONT_SIZE) {
                            adjustFontSize(downDirection);
                        } else {
                            Prefs.adjustCrownSensitivity(act, downDirection);
                        }
                        Haptics.tick(act);
                        invalidate();
                    } else if (downItem >= 0) {
                        activate(downItem);
                    }
                }
                downItem = -1;
                downDirection = 0;
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                downItem = -1;
                downDirection = 0;
                return true;
        }
        return true;
    }

    private void activate(int type) {
        switch (type) {
            case SEARCH:
                BookSearchDialog.show(act, reader, book);
                break;
            case ORIGIN:
                reader.returnToBookmarkOrigin();
                Haptics.click(act);
                act.setScreen(reader);
                break;
            case 1:
                autoOn = !autoOn;
                Haptics.click(act);
                invalidate();
                break;
            case 0:
                reader.setAutoOnReturn(autoOn);
                act.setScreen(new TocView(act, book, reader.chapterIndex(), new TocView.Callback() {
                    @Override public void onPick(int ch) {
                        reader.openChapter(ch);
                        act.setScreen(reader);
                    }
                }, reader));
                break;
            case 4:
                leave(new Runnable() {
                    @Override public void run() {
                        final ReaderView self = reader;
                        act.setScreen(new SettingsView(act, new Runnable() {
                            @Override public void run() { act.setScreen(self); }
                        }));
                    }
                });
                break;
            case 5:
                leave(new Runnable() {
                    @Override public void run() {
                        act.setScreen(new BookmarkView(act, reader, book, new Runnable() {
                            @Override public void run() { act.setScreen(reader); }
                        }));
                    }
                });
                break;
            case 6:
                leave(new Runnable() {
                    @Override public void run() {
                        reader.menuPrevChapter();
                        Haptics.click(act);
                        act.setScreen(reader);
                    }
                });
                break;
            case 7:
                leave(new Runnable() {
                    @Override public void run() {
                        reader.menuNextChapter();
                        Haptics.click(act);
                        act.setScreen(reader);
                    }
                });
                break;
            case 8:
                leave(new Runnable() {
                    @Override public void run() { reader.leaveToLibrary(); }
                });
                break;
            case 9:
                onBack();
                break;
            case FONT_SIZE:
                // 单击整行也可以打开设置页详细调节
                leave(new Runnable() {
                    @Override public void run() {
                        final ReaderView self = reader;
                        act.setScreen(new SettingsView(act, new Runnable() {
                            @Override public void run() { act.setScreen(self); }
                        }));
                    }
                });
                break;
            default:
                break;
        }
    }

    private void leave(Runnable action) {
        reader.setAutoOnReturn(autoOn);
        action.run();
    }

    @Override
    public boolean handleRotary(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_SCROLL) return false;
        float v = e.getAxisValue(MotionEvent.AXIS_SCROLL);
        if (v == 0f) v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
        if (v == 0f || !Float.isFinite(v)) return false;
        float step = Ui.dp(act, Prefs.crownScrollDp(act, v));
        scroll = (int) Math.max(0, Math.min(maxScroll(), scroll - step));
        invalidate();
        return true;
    }

    @Override
    public boolean handleKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_NAVIGATE_NEXT:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                scroll = Math.min(maxScroll(), scroll + (int) (48 * Ui.unit(act)));
                invalidate();
                return true;
            case KeyEvent.KEYCODE_NAVIGATE_PREVIOUS:
            case KeyEvent.KEYCODE_DPAD_UP:
                scroll = Math.max(0, scroll - (int) (48 * Ui.unit(act)));
                invalidate();
                return true;
        }
        return false;
    }

    @Override
    public boolean onBack() {
        reader.setAutoOnReturn(autoOn);
        act.setScreen(reader);
        return true;
    }
}

package com.dsh.watchreader;

import android.graphics.Canvas;
import github.summer_moon.dsh.R;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Connected settings groups, with controls below labels on narrow watch displays. */
public class SettingsView extends Screen {

    private static final int T_THEME = 0, T_TAP = 1, T_CLEAN = 2, T_FONT = 3;
    private static final int T_SIZE = 4, T_BRIGHT = 5, T_LINE = 6, T_UI = 7;
    private static final int T_MODES = 8, T_BACK = 9, T_STYLE = 10, T_BACKUP = 11, T_ABOUT = 12, T_PREVIEW = 13;
    private static final int T_HAPTIC = 14, T_HAPTIC_STRENGTH = 15, T_GUIDE = 16, T_CROWN = 17, T_TOUCH = 18, T_CROWN_REVERSE = 19;

    private static final int[] FONTS = {12, 14, 16, 18, 20};
    private static final int[] LINES = {130, 150, 170, 190, 210};
    private static final int[] MODES = {-1, 30, 70, 100};
    private static final int THEME_COUNT = 5;
    private static final String PREVIEW_TEXT = "春江潮水连海平\n海上明月共潮生\n滟滟随波千万里";

    private static class Card {
        int type;
        final RectF rect = new RectF();
        RectF minus;
        RectF plus;
        RectF test;
        RectF[] segs;
        boolean first, last, stackedSwitch;
    }

    private final Runnable onDone;
    private final List<Card> cards = new ArrayList<Card>();
    private final TextPaint section = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint cardTitle = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint cardSub = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint control = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint preview = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chip = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accent = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint switchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private float pad, contentH, prefLabelY, showLabelY, dataLabelY;
    private float pendingScrollRatio = -1f;
    private StaticLayout previewLayout;
    private final TextPaint heading = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private int scroll;
    private float downX, downY;
    private int downScroll;
    private RectF downTarget;
    private boolean dragged, scrolling, touching;
    private final int touchSlop;

    private final String appVersion;

    public SettingsView(MainActivity a, Runnable done) {
        super(a);
        onDone = done;
        touchSlop = ViewConfiguration.get(a).getScaledTouchSlop();
        String version;
        try {
            version = a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            version = "未知";
        }
        appVersion = version;
        float d = Ui.unit(a);
        pad = 24 * d;
        section.setTextSize(Ui.sp(a, 12));
        section.setTypeface(Ui.LABEL_FACE);
        cardTitle.setTextSize(Ui.sp(a, Ui.T_CARD));
        cardTitle.setTypeface(Ui.TITLE_FACE);
        cardSub.setTextSize(Ui.sp(a, Ui.T_LABEL));
        cardSub.setTypeface(Ui.BODY_FACE);
        control.setTextSize(Ui.sp(a, 18));
        control.setTypeface(Ui.LABEL_FACE);
        heading.setTextSize(Ui.headlineSize(a));
        heading.setTypeface(Ui.TITLE_FACE);
    }

    private SettingsView(MainActivity a, Runnable done, float ratio) {
        this(a, done);
        pendingScrollRatio = ratio;
    }

    private float scrollRatio() {
        return maxScroll() > 0 ? scroll / (float) maxScroll() : 0f;
    }

    private void recreate() {
        act.setScreen(new SettingsView(act, onDone, scrollRatio()));
    }

    private boolean isStep(int type) {
        return type == T_SIZE || type == T_BRIGHT || type == T_LINE || type == T_UI || type == T_HAPTIC_STRENGTH || type == T_CROWN || type == T_TOUCH;
    }

    private int segmentColumns(float cardW, float d) {
        // Allow for the selected checkmark, label and horizontal button padding.
        return cardW - 28 * d >= 2 * 64 * d + 8 * d ? 2 : 1;
    }

    private void addCard(int type, float top, float cardW, float cardH, float d) {
        Card c = new Card();
        c.type = type;
        c.rect.set(pad, top, pad + cardW, top + cardH);
        float left = pad + 14 * d;
        float right = pad + cardW - 14 * d;
        if (isStep(type)) {
            float middle = (left + right) / 2f;
            if (type == T_HAPTIC_STRENGTH) {
                c.test = new RectF(left, top + 58 * d, right, top + 92 * d);
                c.minus = new RectF(left, top + 98 * d, middle - 3 * d, top + 140 * d);
                c.plus = new RectF(middle + 3 * d, top + 98 * d, right, top + 140 * d);
            } else {
                c.minus = new RectF(left, top + 62 * d, middle - 3 * d, top + 104 * d);
                c.plus = new RectF(middle + 3 * d, top + 62 * d, right, top + 104 * d);
            }
        } else if (type == T_MODES || type == T_STYLE) {
            int count = type == T_STYLE ? 2 : 4;
            float gap = type == T_STYLE ? 8 * d : 6 * d;
            int columns = segmentColumns(cardW, d);
            float sw = (right - left - (columns - 1) * gap) / columns;
            c.segs = new RectF[count];
            for (int i = 0; i < count; i++) {
                float x = left + (i % columns) * (sw + gap);
                float y = top + (62 + (i / columns) * 48) * d;
                c.segs[i] = new RectF(x, y, x + sw, y + 42 * d);
            }
        }
        c.stackedSwitch = (type == T_TAP || type == T_CLEAN || type == T_HAPTIC || type == T_CROWN_REVERSE)
                && cardW - 28 * d - Ui.switchWidth(act) - 10 * d < 76 * d;
        cards.add(c);
    }

    private void preparePreview(int width) {
        int fs = Prefs.fontSize(act);
        preview.setTextSize(Ui.sp(act, fs));
        preview.setTypeface(Ui.readingFace(act));
        preview.setColor(Ui.palette(act)[Ui.C_ON_SURFACE]);
        previewLayout = StaticLayout.Builder.obtain(PREVIEW_TEXT, 0, PREVIEW_TEXT.length(), preview, width)
                .setLineSpacing(0f, Math.max(1.1f, Prefs.lineSpacing(act) / 100f))
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .setIncludePad(false)
                .build();
    }

    private void addGroupRow(int type, float y, float h, float width, float d,
                             boolean first, boolean last) {
        addCard(type, y, width, h, d);
        Card item = cards.get(cards.size() - 1);
        item.first = first;
        item.last = last;
    }

    private void buildCards() {
        cards.clear();
        int w = getWidth();
        if (w <= 0) return;
        float d = Ui.unit(act);
        // Keep active content clear of the edge-back zones and the circular rim.
        pad = Math.max(w * .10f, 12 * d);
        float cardW = w - 2 * pad;
        float headerH = 50 * d;
        float rowH = 72 * d;
        float stepH = 116 * d;
        float hapticH = 148 * d;
        float toggleH = cardW - 28 * d - Ui.switchWidth(act) - 10 * d < 76 * d
                ? 110 * d : rowH;
        int columns = segmentColumns(cardW, d);
        float styleH = (116 + 48 * (2 / columns - 1)) * d;
        float modesH = (116 + 48 * (4 / columns - 1)) * d;
        preparePreview(Math.max(1, (int) (cardW - 28 * d)));
        float previewH = 64 * d + previewLayout.getHeight() + 16 * d;
        float y = 20 * d + headerH;

        prefLabelY = y + 11 * d;
        y += 22 * d;
        addGroupRow(T_STYLE, y, styleH, cardW, d, true, false); y += styleH;
        addGroupRow(T_THEME, y, rowH, cardW, d, false, false); y += rowH;
        addGroupRow(T_TAP, y, toggleH, cardW, d, false, false); y += toggleH;
        addGroupRow(T_CLEAN, y, toggleH, cardW, d, false, false); y += toggleH;
        addGroupRow(T_HAPTIC, y, toggleH, cardW, d, false, false); y += toggleH;
        addGroupRow(T_HAPTIC_STRENGTH, y, hapticH, cardW, d, false, false); y += hapticH;
        addGroupRow(T_CROWN, y, stepH, cardW, d, false, false); y += stepH;
        addGroupRow(T_CROWN_REVERSE, y, toggleH, cardW, d, false, false); y += toggleH;
        addGroupRow(T_TOUCH, y, stepH, cardW, d, false, false); y += stepH;
        addGroupRow(T_FONT, y, rowH, cardW, d, false, true); y += rowH + 18 * d;

        showLabelY = y + 11 * d;
        y += 22 * d;
        addGroupRow(T_SIZE, y, stepH, cardW, d, true, false); y += stepH;
        addGroupRow(T_BRIGHT, y, stepH, cardW, d, false, false); y += stepH;
        addGroupRow(T_LINE, y, stepH, cardW, d, false, false); y += stepH;
        addGroupRow(T_PREVIEW, y, previewH, cardW, d, false, false); y += previewH;
        addGroupRow(T_UI, y, stepH, cardW, d, false, false); y += stepH;
        addGroupRow(T_MODES, y, modesH, cardW, d, false, true); y += modesH + 18 * d;

        dataLabelY = y + 11 * d;
        y += 22 * d;
        addGroupRow(T_BACKUP, y, rowH, cardW, d, true, false); y += rowH;
        addGroupRow(T_GUIDE, y, rowH, cardW, d, false, false); y += rowH;
        addGroupRow(T_ABOUT, y, rowH, cardW, d, false, true); y += rowH + 12 * d;
        addGroupRow(T_BACK, y, 48 * d, cardW, d, true, true); y += 48 * d;
        // The final row can rest across the widest part of the round display.
        contentH = y + Math.max(0f, (getHeight() - 48 * d) / 2f);
        if (pendingScrollRatio >= 0) {
            scroll = (int) (Math.max(0f, Math.min(1f, pendingScrollRatio)) * maxScroll());
            pendingScrollRatio = -1f;
        } else {
            scroll = (int) Math.max(0f, Math.min(scroll, maxScroll()));
        }
    }

    private int maxScroll() {
        return (int) Math.max(0, contentH - getHeight());
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        buildCards();
    }

    @Override
    protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[0]);
        float d = Ui.unit(act);
        float off = -scroll;

        section.setColor(Ui.sectionColor(act, t));
        heading.setColor(t[Ui.C_ON_SURFACE]);
        boolean mi = Ui.isMiuix(act);
        float titleX = mi ? pad : (getWidth() - heading.measureText(act.getString(R.string.settings))) / 2f;
        c.drawText(act.getString(R.string.settings), titleX, off + 44 * d, heading);
        c.drawText(act.getString(R.string.preferences), pad + 4 * d, off + prefLabelY, section);
        c.drawText(act.getString(R.string.display), pad + 4 * d, off + showLabelY, section);
        c.drawText(act.getString(R.string.data_section), pad + 4 * d, off + dataLabelY, section);

        for (Card c0 : cards) {
            float top = c0.rect.top + off;
            if (top + c0.rect.height() < 0 || top > getHeight()) continue;
            drawCard(c, t, d, c0, top);
        }
        Ui.drawScrollBlur(c, 0, 0, getWidth(), getHeight(), t[0],
                scroll, maxScroll(), Ui.scrollBlurEdge(act));
    }

    private void drawCard(Canvas c, int[] t, float d, Card c0, float top) {
        float left = c0.rect.left;
        float right = c0.rect.right;
        float h = c0.rect.height();
        card.setColor(c0.type == T_PREVIEW ? Ui.cardHighColor(act, t) : Ui.cardColor(act, t));
        Ui.drawSurface(act, c, new RectF(left, top, right, top + h), card, c0.first, c0.last);
        if (!c0.last) {
            Ui.drawDivider(act, c, left + 14 * d, top + h - Math.max(1f, 0.5f * d) / 2f,
                    right - 14 * d, Ui.withAlpha(t[Ui.C_OUTLINE], Ui.isMiuix(act) ? 90 : 55));
        }
        c.save();
        c.clipRect(left, top, right, top + h);

        if (c0.type == T_BACK) {
            card.setColor(t[Ui.C_PRIMARY]);
            c.drawRoundRect(left, top, right, top + h, Ui.buttonRadius(act, h), Ui.buttonRadius(act, h), card);
            control.setColor(t[Ui.C_ON_PRIMARY]);
            control.setTextSize(Ui.sp(act, 14));
            String s = act.getString(R.string.back);
            c.drawText(s, left + (right - left - control.measureText(s)) / 2f,
                    top + h / 2f + control.getTextSize() * 0.35f, control);
            control.setTextSize(Ui.sp(act, 18));
            c.restore();
            return;
        }

        cardTitle.setColor(t[Ui.C_ON_SURFACE]);
        cardSub.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        String title;
        String value;
        switch (c0.type) {
            case T_THEME:
                title = Ui.isMiuix(act) ? act.getString(R.string.appearance) : act.getString(R.string.theme);
                value = Ui.isMiuix(act)
                        ? (Ui.isDark(Prefs.theme(act)) ? "深色" : "浅色")
                        : Ui.themeName(Prefs.theme(act));
                break;
            case T_TAP: title = "点按翻页"; value = "上下半屏翻页"; break;
            case T_CLEAN: title = "排版净化"; value = "缩进与空行"; break;
            case T_HAPTIC: title = act.getString(R.string.haptic_feedback); value = "轻触反馈"; break;
            case T_HAPTIC_STRENGTH: title = act.getString(R.string.haptic_strength); value = Prefs.hapticStrength(act) + "%"; break;
            case T_CROWN: title = act.getString(R.string.crown_sensitivity); value = Prefs.crownSensitivity(act) + "%"; break;
            case T_CROWN_REVERSE: title = "反转表冠方向"; value = Prefs.crownDirectionReversed(act) ? "已开启" : "已关闭"; break;
            case T_TOUCH: title = act.getString(R.string.touch_sensitivity); value = Prefs.touchSensitivity(act) + "%"; break;
            case T_FONT: title = act.getString(R.string.font); value = Prefs.fontName(Prefs.fontFace(act)); break;
            case T_SIZE: title = act.getString(R.string.font_size); value = Prefs.fontSize(act) + " pt"; break;
            case T_BRIGHT: title = act.getString(R.string.brightness); value = Prefs.brightness(act) < 0 ? "跟随系统" : Prefs.brightness(act) + "%"; break;
            case T_LINE: title = act.getString(R.string.line_spacing); value = String.format("%.1f 倍", Prefs.lineSpacing(act) / 100f); break;
            case T_PREVIEW:
                title = "预览";
                value = "字号 " + Prefs.fontSize(act) + " · 行距 "
                        + String.format("%.1f", Prefs.lineSpacing(act) / 100f);
                break;
            case T_UI: title = "DPI"; value = Prefs.dpi(act) + " dpi"; break;
            case T_MODES:
                title = "亮度模式";
                int brightness = Prefs.brightness(act);
                value = brightness < 0 ? "跟随系统" : "当前 " + brightness + "%";
                break;
            case T_STYLE:
                title = act.getString(R.string.style);
                value = Ui.styleName(Prefs.style(act));
                break;
            case T_BACKUP:
                title = "时长备份";
                value = "导出 / 恢复 JSON";
                break;
            case T_GUIDE: title = act.getString(R.string.guide); value = "重新查看操作说明"; break;
            case T_ABOUT:
                title = "Summer Read";
                value = "v" + appVersion + " · M3E / MIUIX";
                break;
            default:
                c.restore();
                return;
        }
        float textLeft = left + 16 * d;
        float textRight = right - 16 * d;
        boolean stackedSwitch = (c0.type == T_TAP || c0.type == T_CLEAN || c0.type == T_HAPTIC || c0.type == T_CROWN_REVERSE)
                && c0.stackedSwitch;
        if (c0.type == T_THEME) textRight = right - 48 * d;
        else if (c0.type == T_FONT || c0.type == T_BACKUP || c0.type == T_ABOUT || c0.type == T_GUIDE) textRight = right - 38 * d;
        else if ((c0.type == T_TAP || c0.type == T_CLEAN || c0.type == T_HAPTIC || c0.type == T_CROWN_REVERSE) && !stackedSwitch)
            textRight = right - 18 * d - Ui.switchWidth(act) - 10 * d;
        float textW = Math.max(0, textRight - textLeft);
        c.drawText(Ui.ellipsis(cardTitle, title, textW), textLeft, top + 28 * d, cardTitle);
        c.drawText(Ui.ellipsis(cardSub, value, textW), textLeft, top + 50 * d, cardSub);

        if (c0.type == T_PREVIEW) {
            drawPreview(c, t, d, left, top, h, right);
        } else if (c0.type == T_STYLE) {
            int style = Prefs.style(act);
            String[] labels = {"M3E", "MIUIX"};
            cardSub.setTextSize(Ui.sp(act, Ui.T_LABEL));
            cardSub.setTypeface(Ui.LABEL_FACE);
            for (int i = 0; i < 2; i++) {
                RectF source = c0.segs[i];
                RectF r = new RectF(source.left, top + source.top - c0.rect.top,
                        source.right, top + source.bottom - c0.rect.top);
                Ui.drawSegment(act, c, r, cardSub, chip, labels[i], style == i);
            }
            cardSub.setTypeface(Ui.BODY_FACE);
            cardSub.setTextSize(Ui.sp(act, Ui.T_LABEL));
        } else if (c0.type == T_THEME) {
            accent.setColor(Ui.palette(act)[Ui.C_PRIMARY]);
            c.drawCircle(right - 38 * d, top + h / 2f, 6 * d, accent);
            control.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
            control.setTextSize(Ui.sp(act, 16));
            c.drawText("›", right - 22 * d, top + h / 2f + 5 * d, control);
            control.setTextSize(Ui.sp(act, 18));
        } else if (c0.type == T_FONT || c0.type == T_BACKUP || c0.type == T_ABOUT || c0.type == T_GUIDE) {
            control.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
            control.setTextSize(Ui.sp(act, 16));
            c.drawText("›", right - 22 * d, top + h / 2f + 5 * d, control);
            control.setTextSize(Ui.sp(act, 18));
        } else if (c0.type == T_TAP || c0.type == T_CLEAN || c0.type == T_HAPTIC || c0.type == T_CROWN_REVERSE) {
            boolean on = c0.type == T_TAP ? Prefs.tapToPage(act)
                    : c0.type == T_CLEAN ? Prefs.cleanText(act)
                    : c0.type == T_HAPTIC ? Prefs.hapticsEnabled(act)
                    : Prefs.crownDirectionReversed(act);
            float sw = Ui.switchWidth(act), sh = Ui.switchHeight(act);
            float switchY = c0.stackedSwitch ? top + 82 * d : top + h / 2f;
            RectF swr = new RectF(right - 14 * d - sw, switchY - sh / 2f,
                    right - 14 * d, switchY + sh / 2f);
            Ui.drawSwitch(act, c, swr, switchPaint, on);
        } else if (isStep(c0.type)) {
            if (c0.type == T_HAPTIC_STRENGTH) drawTest(c, t, d, c0, top);
            drawStep(c, t, d, c0, top);
        } else if (c0.type == T_MODES) {
            int current = Prefs.brightness(act);
            String[] labels = {"系统", "30%", "70%", "100%"};
            cardSub.setTextSize(Ui.sp(act, Ui.T_LABEL));
            cardSub.setTypeface(Ui.LABEL_FACE);
            for (int i = 0; i < 4; i++) {
                RectF source = c0.segs[i];
                RectF r = new RectF(source.left, top + source.top - c0.rect.top,
                        source.right, top + source.bottom - c0.rect.top);
                Ui.drawSegment(act, c, r, cardSub, chip, labels[i], current == MODES[i]);
            }
            cardSub.setTypeface(Ui.BODY_FACE);
        }
        c.restore();
    }

    private void drawPreview(Canvas c, int[] t, float d, float left, float top, float h, float right) {
        if (previewLayout == null) return;
        c.save();
        c.translate(left + 14 * d, top + 64 * d);
        previewLayout.draw(c);
        c.restore();
    }

    private void drawStep(Canvas c, int[] t, float d, Card c0, float top) {
        for (int i = 0; i < 2; i++) {
            RectF r = i == 0 ? c0.minus : c0.plus;
            chip.setColor(Ui.isMiuix(act) ? t[Ui.C_SURFACE_LOW] : t[Ui.C_SECONDARY_CONTAINER]);
            c.drawRoundRect(r.left, top + (r.top - c0.rect.top), r.right,
                    top + (r.bottom - c0.rect.top), Ui.buttonRadius(act, r.height()), Ui.buttonRadius(act, r.height()), chip);
            control.setColor(Ui.isMiuix(act) ? t[Ui.C_PRIMARY] : t[Ui.C_ON_SECONDARY_CONTAINER]);
            control.setTextSize(Ui.sp(act, 18));
            String s = i == 0 ? "−" : "+";
            c.drawText(s, r.centerX() - control.measureText(s) / 2f,
                    top + (r.centerY() - c0.rect.top) + control.getTextSize() * 0.35f, control);
        }
    }

    private void drawTest(Canvas c, int[] t, float d, Card c0, float top) {
        RectF r = new RectF(c0.test.left, top + c0.test.top - c0.rect.top,
                c0.test.right, top + c0.test.bottom - c0.rect.top);
        chip.setColor(Ui.isMiuix(act) ? t[Ui.C_SURFACE_LOW] : t[Ui.C_SECONDARY_CONTAINER]);
        c.drawRoundRect(r, Ui.buttonRadius(act, r.height()), Ui.buttonRadius(act, r.height()), chip);
        control.setColor(Ui.isMiuix(act) ? t[Ui.C_PRIMARY] : t[Ui.C_ON_SECONDARY_CONTAINER]);
        control.setTextSize(Ui.sp(act, 11));
        String s = "测试震动";
        c.drawText(s, r.centerX() - control.measureText(s) / 2f,
                r.centerY() + control.getTextSize() * 0.35f, control);
        control.setTextSize(Ui.sp(act, 18));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                downScroll = scroll;
                downTarget = targetAt(downX, downY + scroll);
                dragged = scrolling = false;
                touching = true;
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (!touching) return true;
                float dx = e.getX() - downX;
                float dy = e.getY() - downY;
                if (!dragged && (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop)) {
                    dragged = true;
                    scrolling = Math.abs(dy) >= Math.abs(dx);
                }
                if (scrolling) {
                    scroll = Math.round(Math.max(0, Math.min(maxScroll(), downScroll - dy * Prefs.touchGain(act))));
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (!touching) return true;
                touching = false;
                if (!dragged && Math.abs(e.getX() - downX) <= touchSlop
                        && Math.abs(e.getY() - downY) <= touchSlop && downTarget != null
                        && downTarget == targetAt(e.getX(), e.getY() + scroll)) {
                    tap(e.getX(), e.getY() + scroll);
                }
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                downTarget = null;
                touching = false;
                dragged = true;
                return true;
        }
        return true;
    }

    private RectF targetAt(float x, float y) {
        for (Card item : cards) {
            if (!item.rect.contains(x, y)) continue;
            if (item.test != null && item.test.contains(x, y)) return item.test;
            if (item.minus != null && item.minus.contains(x, y)) return item.minus;
            if (item.plus != null && item.plus.contains(x, y)) return item.plus;
            if (item.segs != null) {
                for (RectF segment : item.segs) if (segment.contains(x, y)) return segment;
            }
            return item.rect;
        }
        return null;
    }

    private void tap(float x, float y) {
        for (Card c0 : cards) {
            if (c0.type == T_HAPTIC_STRENGTH && c0.test != null && c0.test.contains(x, y)) {
                if (Haptics.available(act)) Haptics.test(act);
                else Toast.makeText(act, "此设备不支持震动", Toast.LENGTH_SHORT).show();
                return;
            }
            if (isStep(c0.type)) {
                if (c0.minus.contains(x, y) || c0.plus.contains(x, y)) {
                    step(c0.type, c0.plus.contains(x, y) ? 1 : -1);
                    return;
                }
            }
            if (c0.type == T_MODES && c0.segs != null) {
                for (int i = 0; i < 4; i++) {
                    if (c0.segs[i].contains(x, y)) {
                        Prefs.setBrightness(act, MODES[i]);
                        act.applyBrightness();
                        Haptics.tick(act);
                        invalidate();
                        return;
                    }
                }
            }
            if (c0.type == T_STYLE && c0.segs != null) {
                for (int i = 0; i < 2; i++) {
                    if (c0.segs[i].contains(x, y)) {
                        Prefs.setStyle(act, i);
                        act.applyThemeBackground();
                        Haptics.click(act);
                        recreate();
                        return;
                    }
                }
            }
            if (c0.rect.contains(x, y)) {
                handle(c0.type);
                return;
            }
        }
    }

    private void handle(int type) {
        switch (type) {
            case T_THEME:
                Haptics.click(act);
                if (Ui.isMiuix(act)) {
                    Prefs.setTheme(act, Ui.isDark(Prefs.theme(act)) ? 4 : 1);
                } else {
                    Prefs.setTheme(act, (Prefs.theme(act) + 1) % THEME_COUNT);
                }
                act.applyThemeBackground();
                recreate();
                break;
            case T_TAP:
                Prefs.setTapToPage(act, !Prefs.tapToPage(act));
                Haptics.tick(act);
                invalidate();
                break;
            case T_CLEAN:
                Prefs.setCleanText(act, !Prefs.cleanText(act));
                Haptics.tick(act);
                invalidate();
                break;
            case T_HAPTIC:
                boolean hapticsOn = !Prefs.hapticsEnabled(act);
                Prefs.setHapticsEnabled(act, hapticsOn);
                if (hapticsOn) Haptics.click(act);
                invalidate();
                break;
            case T_CROWN_REVERSE:
                Prefs.setCrownDirectionReversed(act, !Prefs.crownDirectionReversed(act));
                Haptics.tick(act);
                invalidate();
                break;
            case T_FONT:
                Prefs.setFontFace(act, (Prefs.fontFace(act) + 1) % 3);
                Haptics.tick(act);
                buildCards();
                invalidate();
                break;
            case T_BACK:
                onDone.run();
                break;
            case T_BACKUP:
                act.setScreen(new BackupView(act, new Runnable() {
                    @Override
                    public void run() {
                        recreate();
                    }
                }));
                break;
            case T_GUIDE:
                act.setScreen(new OnboardingView(act, new Runnable() {
                    @Override public void run() { recreate(); }
                }));
                break;
            case T_ABOUT:
                Toast.makeText(act, "Summer Read v" + appVersion + " · " + act.getPackageName(), Toast.LENGTH_LONG).show();
                break;
        }
    }

    private void step(int type, int dir) {
        if (type == T_SIZE) {
            int idx = indexOf(FONTS, Prefs.fontSize(act));
            Prefs.setFontSize(act, FONTS[Math.max(0, Math.min(FONTS.length - 1, idx + dir))]);
        } else if (type == T_BRIGHT) {
            int cur = Prefs.brightness(act);
            if (cur < 0) cur = 60;
            cur = Math.max(20, Math.min(100, cur + dir * 10));
            Prefs.setBrightness(act, cur);
            act.applyBrightness();
        } else if (type == T_LINE) {
            int idx = indexOf(LINES, Prefs.lineSpacing(act));
            Prefs.setLineSpacing(act, LINES[Math.max(0, Math.min(LINES.length - 1, idx + dir))]);
        } else if (type == T_UI) {
            Prefs.setDpi(act, Prefs.dpi(act) + dir * Prefs.DPI_STEP);
            recreate();
            return;
        } else if (type == T_HAPTIC_STRENGTH) {
            Prefs.setHapticStrength(act, Prefs.hapticStrength(act) + dir * Prefs.HAPTIC_STEP);
        } else if (type == T_CROWN) {
            Prefs.adjustCrownSensitivity(act, dir);
        } else if (type == T_TOUCH) {
            Prefs.adjustTouchSensitivity(act, dir);
        }
        Haptics.tick(act);
        if (type == T_SIZE || type == T_LINE) buildCards();
        invalidate();
    }

    private static int indexOf(int[] arr, int v) {
        int best = 0;
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == v) return i;
            if (Math.abs(arr[i] - v) < Math.abs(arr[best] - v)) best = i;
        }
        return best;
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
    public boolean onBack() {
        onDone.run();
        return true;
    }
}

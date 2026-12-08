package com.dsh.watchreader;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.util.DisplayMetrics;

/**
 * M3 Expressive 设计令牌：颜色角色、形状与字阶。
 *
 * 颜色数组前 5 项保持旧下标（底/正文/次要/表面/主色），后面追加
 * primary container、secondary/tertiary、surface container、outline、error 等角色，
 * 现有页面不需要一次性重写就能吃到新色板。
 */
public final class Ui {
    private Ui() {}

    public static final Typeface BODY_FACE = Typeface.SANS_SERIF;
    public static final Typeface LABEL_FACE = Typeface.create(BODY_FACE, 500, false);
    public static final Typeface TITLE_FACE = Typeface.create(BODY_FACE, 600, false);

    // QR codes require stable contrast, independent of the selected theme.
    public static final int QR_FOREGROUND = android.graphics.Color.BLACK;
    public static final int QR_BACKGROUND = android.graphics.Color.WHITE;
    public static final int SWITCH_THUMB_MIUIX = android.graphics.Color.WHITE;

    static final float DESIGN_WIDTH = 233f;
    static final int FALLBACK_DIAMETER_PX = 466;
    static final long LIBRARY_LONG_PRESS_MS = 600;
    static final long BOOKMARK_LONG_PRESS_MS = 520;
    static final long READER_LONG_PRESS_MS = 550;
    static final long CONFIRM_TIMEOUT_MS = 3200;

    static float roundScreenRadius(float width, float height) {
        return Math.min(width, height) / 2f;
    }

    static float roundScreenHalfChord(float width, float height, float y) {
        float radius = roundScreenRadius(width, height);
        if (radius <= 0) return 0;
        float dy = Math.max(-radius, Math.min(radius, y - height / 2f));
        return (float) Math.sqrt(Math.max(0f, radius * radius - dy * dy));
    }

    static float roundScreenInset(float width, float height, float y, float padding) {
        return width / 2f - roundScreenHalfChord(width, height, y) + padding;
    }

    static Typeface readingFace(Context c) {
        int face = Prefs.fontFace(c);
        if (face == 0) return Typeface.DEFAULT;
        if (face == 2) return Typeface.SERIF;
        return BODY_FACE;
    }

    // 颜色角色下标
    public static final int C_BG = 0;
    public static final int C_ON_SURFACE = 1;
    public static final int C_ON_SURFACE_VARIANT = 2;
    public static final int C_SURFACE = 3;
    public static final int C_PRIMARY = 4;
    public static final int C_ON_PRIMARY = 5;
    public static final int C_PRIMARY_CONTAINER = 6;
    public static final int C_ON_PRIMARY_CONTAINER = 7;
    public static final int C_SECONDARY = 8;
    public static final int C_SECONDARY_CONTAINER = 9;
    public static final int C_ON_SECONDARY_CONTAINER = 10;
    public static final int C_TERTIARY = 11;
    public static final int C_TERTIARY_CONTAINER = 12;
    public static final int C_ON_TERTIARY_CONTAINER = 13;
    public static final int C_SURFACE_LOW = 14;
    public static final int C_SURFACE_HIGH = 15;
    public static final int C_OUTLINE = 16;
    public static final int C_ERROR = 17;
    public static final int C_ON_ERROR = 18;
    public static final int C_SCRIM = 19;

    /** 尺寸单位：以 233dp 宽（466px 圆屏）为基准，按屏幕实际宽度归一。 */
    public static float unit(Context c) {
        DisplayMetrics m = c.getResources().getDisplayMetrics();
        int w = Math.min(m.widthPixels, m.heightPixels);
        if (w <= 0) w = FALLBACK_DIAMETER_PX;
        float base = w / DESIGN_WIDTH;
        float scale = Prefs.dpi(c) / (float) Prefs.DPI_BASE;
        return Math.max(1.2f, Math.min(4.5f, base * scale));
    }

    public static float dp(Context c, float v) {
        return v * unit(c);
    }

    public static int dpi(Context c, float v) {
        return Math.round(dp(c, v));
    }

    public static float sp(Context c, float v) {
        return v * unit(c);
    }

    public static boolean isDark(int theme) {
        return theme <= 1;
    }

    // compose-miuix-ui 规范色板：白底 + 浅灰卡片(#F7F7F7) + 澎湃蓝(#3482FF)
    private static final int[] MIUIX_LIGHT = {
            0xFFFFFFFF, 0xFF000000, 0x99000000, 0xFFF7F7F7, 0xFF3482FF,
            0xFFFFFFFF, 0xFF5D9BFF, 0xFFFFFFFF, 0xFFE6E6E6, 0xFFF0F0F0,
            0xFFA9A9A9, 0xFFEAF2FF, 0xFFEAF2FF, 0xFF3482FF, 0xFFF0F0F0,
            0xFFE8E8E8, 0xFFD9D9D9, 0xFFE94634, 0xFFFFFFFF, 0x4D000000
    };

    // compose-miuix-ui 暗色规范：纯黑底 + 深灰卡片(#242424) + 活跃蓝(#277AF7)
    private static final int[] MIUIX_DARK = {
            0xFF000000, 0xFFF2F2F2, 0x80FFFFFF, 0xFF242424, 0xFF277AF7,
            0xFFFFFFFF, 0xFF338FE4, 0xFFFFFFFF, 0xFF505050, 0xFF434343,
            0xFF7C7C7C, 0xFF2B3B54, 0xFF2B3B54, 0xFF4788FF, 0xFF292929,
            0xFF2D2D2D, 0xFF404040, 0xFFF12522, 0xFFFFFFFF, 0x99000000
    };

    /** 当前设计风格是否 MIUIX。 */
    public static boolean isMiuix(Context c) {
        return Prefs.style(c) == Prefs.STYLE_MIUIX;
    }

    public static String styleName(int style) {
        return style == Prefs.STYLE_MIUIX ? "MIUIX" : "M3E";
    }

    /**
     * 当前实际色板：M3E 用主题色板；MIUIX 用蓝白/黑蓝两套，
     * 明暗由当前主题的深/浅属性决定，保证“外观”仍可切浅色/深色。
     */
    public static int[] palette(Context c) {
        if (isMiuix(c)) return isDark(Prefs.theme(c)) ? MIUIX_DARK : MIUIX_LIGHT;
        return theme(Prefs.theme(c));
    }

    // 形状随设计风格变化：M3E 大圆角/胶囊，MIUIX 更克制的 14–18dp 圆角
    public static float cardRadius(Context c) {
        return (isMiuix(c) ? 14 : R_CARD) * unit(c);
    }

    public static float xlRadius(Context c) {
        return (isMiuix(c) ? 18 : R_XL) * unit(c);
    }

    public static float sheetRadius(Context c) {
        return (isMiuix(c) ? 18 : R_SHEET) * unit(c);
    }

    /** Named surface roles, without ad-hoc tint overlays or gradients. */
    public static int cardColor(Context c, int[] t) {
        return t[C_SURFACE];
    }

    public static int cardHighColor(Context c, int[] t) {
        return t[C_SURFACE_HIGH];
    }

    /** Connected settings/list surface. Caller chooses the fill color. */
    public static void drawSurface(Context ctx, Canvas canvas, RectF r, Paint paint,
                                   boolean first, boolean last) {
        float outer = cardRadius(ctx);
        float inner = isMiuix(ctx) ? 0 : 4 * unit(ctx);
        float a = first ? outer : inner, b = last ? outer : inner;
        Path path = new Path();
        path.addRoundRect(r, new float[]{a,a,a,a,b,b,b,b}, Path.Direction.CW);
        canvas.drawPath(path, paint);
    }

    /** Selection controls: expressive tonal segments / MIUIX inset neutral segments. */
    public static void drawSegment(Context ctx, Canvas canvas, RectF r, TextPaint text,
                                   Paint paint, String label, boolean selected) {
        int[] t = palette(ctx);
        boolean mi = isMiuix(ctx);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(selected ? (mi ? t[C_SURFACE] : t[C_SECONDARY_CONTAINER])
                : (mi ? t[C_SURFACE_LOW] : t[C_SURFACE_HIGH]));
        float radius = mi ? 10 * unit(ctx) : (selected ? 12 * unit(ctx) : r.height() / 2f);
        canvas.drawRoundRect(r, radius, radius, paint);
        text.setColor(selected ? (mi ? t[C_PRIMARY] : t[C_ON_SECONDARY_CONTAINER]) : t[C_ON_SURFACE_VARIANT]);
        String shown = ellipsis(text, (!mi && selected ? "✓ " : "") + label, r.width() - 12 * unit(ctx));
        Paint.FontMetrics fm = text.getFontMetrics();
        canvas.drawText(shown, r.centerX() - text.measureText(shown) / 2f,
                r.centerY() - (fm.ascent + fm.descent) / 2f, text);
    }

    public static float buttonRadius(Context c, float h) {
        return isMiuix(c) ? Math.min(12 * unit(c), h / 2f) : h / 2f;
    }

    public static float tabRadius(Context c, float h) {
        return isMiuix(c) ? 9 * unit(c) : h / 2f;
    }

    public static float switchWidth(Context c) {
        return (isMiuix(c) ? 50 : 52) * unit(c);
    }

    public static float switchHeight(Context c) {
        return (isMiuix(c) ? 28 : 32) * unit(c);
    }

    public static float headlineSize(Context c) {
        return sp(c, isMiuix(c) ? 22 : T_HEADLINE);
    }

    public static int sectionColor(Context c, int[] t) {
        return isMiuix(c) ? t[C_ON_SURFACE_VARIANT] : t[C_PRIMARY];
    }

    public static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    public static int mix(int from, int to, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int a = (int) (((from >>> 24) & 0xFF) + (((to >>> 24) & 0xFF) - ((from >>> 24) & 0xFF)) * t);
        int r = (int) (((from >> 16) & 0xFF) + (((to >> 16) & 0xFF) - ((from >> 16) & 0xFF)) * t);
        int g = (int) (((from >> 8) & 0xFF) + (((to >> 8) & 0xFF) - ((from >> 8) & 0xFF)) * t);
        int b = (int) ((from & 0xFF) + ((to & 0xFF) - (from & 0xFF)) * t);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /**
     * 0 极光黑（M3E 深紫）1 深灰（M3E 蓝）2 米黄（M3E 暖橙）3 白底（M3E 紫）
     * 角色顺序见 C_* 常量。
     */
    public static int[] theme(int t) {
        switch (t) {
            case 1:
                return new int[]{
                        0xFF111318, 0xFFD4D2CA, 0xFFB5B6BE, 0xFF1B1B20, 0xFF94B5EC,
                        0xFF003063, 0xFF244A7A, 0xFFD6E3FF, 0xFFBFC6DC, 0xFF3A4055,
                        0xFFDBE2F9, 0xFF8FD5C9, 0xFF1F4B45, 0xFFB0F0E4, 0xFF111518,
                        0xFF252A30, 0xFF8C9199, 0xFFFFB4AB, 0xFF690005, 0x99000000
                };
            case 2:
                return new int[]{
                        0xFFFFF8F2, 0xFF211A14, 0xFF5C4A3E, 0xFFF4E9DC, 0xFF8A4F00,
                        0xFFFFFFFF, 0xFFFFDDBB, 0xFF2C1600, 0xFF735A3F, 0xFFF6DFC4,
                        0xFF291806, 0xFF006B60, 0xFF9EF2E4, 0xFF00201C, 0xFFFFF8F2,
                        0xFFEADFD2, 0xFF897468, 0xFFBA1A1A, 0xFFFFFFFF, 0x99000000
                };
            case 3:
                return new int[]{
                        0xFFFEF7FF, 0xFF1D1B20, 0xFF49454F, 0xFFF3EDF7, 0xFF6750A4,
                        0xFFFFFFFF, 0xFFEADDFF, 0xFF21005D, 0xFF625B71, 0xFFE8DEF8,
                        0xFF1D192B, 0xFF7D5260, 0xFFFFD8E4, 0xFF31111D, 0xFFFEF7FF,
                        0xFFECE6F0, 0xFF79747E, 0xFFB3261E, 0xFFFFFFFF, 0x99000000
                };
            case 4:
                // 青瓷：参考状态卡片/开关的浅灰底、白卡、青绿主色
                return new int[]{
                        0xFFF5FAF8, 0xFF171D1B, 0xFF3F4946, 0xFFE9EFEC, 0xFF006B60,
                        0xFFFFFFFF, 0xFF9CF0E2, 0xFF00201C, 0xFF4A635F, 0xFFD0E8E3,
                        0xFF10201D, 0xFF3D6373, 0xFFC0E8F5, 0xFF001F28, 0xFFF2F7F5,
                        0xFFE3EAE6, 0xFF6F7975, 0xFFBA1A1A, 0xFFFFFFFF, 0x99000000
                };
            default:
                return new int[]{
                        0xFF101016, 0xFFD8D2C9, 0xFFB9B3BF, 0xFF1B1B22, 0xFFBFAEE8,
                        0xFF381E72, 0xFF4F378B, 0xFFEADDFF, 0xFFCCC2DC, 0xFF4A4458,
                        0xFFE8DEF8, 0xFFEFB8C8, 0xFF633B48, 0xFFFFD9E2, 0xFF14111A,
                        0xFF26222F, 0xFF938F99, 0xFFFFB4AB, 0xFF690005, 0x99000000
                };
        }
    }

    // M3E 字阶：小屏上仍保证标题/数字有表现力
    public static final float T_DISPLAY = 32f;
    public static final float T_HEADLINE = 24f;
    public static final float T_TITLE = 20f;
    public static final float T_CARD = 16f;
    public static final float T_BODY = 14f;
    public static final float T_LABEL = 12f;
    public static final float T_SMALL = 11f;
    public static final float T_CAPTION = 10f;

    // M3E 形状令牌
    public static final float R_XL = 28f;
    public static final float R_CARD = 20f;
    public static final float R_SHEET = 28f;
    public static final float R_MEDIUM = 16f;
    public static final float R_SMALL = 10f;
    public static final float R_TINY = 8f;
    public static final float R_PILL = 100f;

    public static String themeName(int t) {
        switch (t) {
            case 1: return "深灰";
            case 2: return "米黄";
            case 3: return "白底";
            case 4: return "青瓷";
            default: return "极光黑";
        }
    }

    private static final Paint SCROLL_FADE = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** 顶部/底部滚动边缘渐隐（透明度遮罩，不是实时模糊），随滚动距离渐入。 */
    public static void drawScrollBlur(Canvas c, float left, float top, float right, float bottom,
                                      int bg, float scroll, float maxScroll, float edge) {
        if (edge <= 0 || bottom <= top) return;
        float topA = scroll <= 0 ? 0 : Math.min(1f, scroll / edge);
        float bottomA = maxScroll <= 0 || scroll >= maxScroll - 0.5f ? 0
                : Math.min(1f, (maxScroll - scroll) / edge);
        if (topA > 0.01f) {
            int a = (int) (255 * topA);
            SCROLL_FADE.setShader(new LinearGradient(0, top, 0, top + edge,
                    new int[]{withAlpha(bg, a), withAlpha(bg, (int) (a * 0.55f)), withAlpha(bg, 0)},
                    new float[]{0f, 0.4f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(left, top, right, Math.min(bottom, top + edge), SCROLL_FADE);
            SCROLL_FADE.setShader(null);
        }
        if (bottomA > 0.01f) {
            int a = (int) (255 * bottomA);
            SCROLL_FADE.setShader(new LinearGradient(0, bottom - edge, 0, bottom,
                    new int[]{withAlpha(bg, 0), withAlpha(bg, (int) (a * 0.55f)), withAlpha(bg, a)},
                    new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(left, bottom - edge, right, bottom, SCROLL_FADE);
            SCROLL_FADE.setShader(null);
        }
    }

    public static float scrollBlurEdge(Context c) {
        return (isMiuix(c) ? 12f : 18f) * unit(c);
    }

    /** 统一卡片文本省略：超宽时截断并追加省略号，绝不越出给定宽度。 */
    public static String ellipsis(TextPaint p, CharSequence text, float maxWidth) {
        if (text == null) return "";
        String s = text.toString();
        if (s.isEmpty() || maxWidth <= 0) return "";
        if (p.measureText(s) <= maxWidth) return s;
        String e = "…";
        if (p.measureText(e) > maxWidth) return "";
        int n = s.length();
        while (n > 0 && p.measureText(s.substring(0, n) + e) > maxWidth) {
            n = s.offsetByCodePoints(n, -1);
        }
        return n <= 0 ? e : s.substring(0, n) + e;
    }

    /**
     * 风格化开关：M3E 用白滑块+对勾；MIUIX 用标准蓝轨道+白滑块，无对勾。
     */
    public static void drawSwitch(Context ctx, Canvas c, RectF r, Paint p, boolean on) {
        int[] t = palette(ctx);
        boolean mi = isMiuix(ctx);
        float h = r.height(), cx = on ? r.right - h / 2f : r.left + h / 2f;
        p.setStyle(Paint.Style.FILL);
        // M3 off track is surface-container-highest; MIUIX uses a neutral gray
        // dark enough for a white thumb to stay legible.
        p.setColor(on ? t[C_PRIMARY]
                : mi ? mix(t[C_SURFACE_LOW], t[C_OUTLINE], 0.55f) : t[C_SURFACE_HIGH]);
        c.drawRoundRect(r, h / 2f, h / 2f, p);
        if (!on && !mi) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(h / 16f);
            p.setColor(t[C_OUTLINE]);
            float inset = h / 32f;
            c.drawRoundRect(r.left + inset, r.top + inset, r.right - inset, r.bottom - inset,
                    h / 2f, h / 2f, p);
            p.setStyle(Paint.Style.FILL);
        }
        float radius = mi ? h * 0.39f : h * (on ? 0.375f : 0.25f);
        p.setColor(mi ? SWITCH_THUMB_MIUIX : on ? t[C_ON_PRIMARY] : t[C_OUTLINE]);
        c.drawCircle(cx, r.centerY(), radius, p);
        if (on && !mi) {
            p.setColor(t[C_PRIMARY]);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(h / 16f);
            p.setStrokeCap(Paint.Cap.ROUND);
            Path mark = new Path();
            mark.moveTo(cx - radius * .42f, r.centerY());
            mark.lineTo(cx - radius * .10f, r.centerY() + radius * .30f);
            mark.lineTo(cx + radius * .45f, r.centerY() - radius * .32f);
            c.drawPath(mark, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setStrokeCap(Paint.Cap.BUTT);
    }

    /**
     * 规范化进度条：
     * 采用清晰、整洁的圆角胶囊进度条，端点平滑圆润，未读轨道为低饱和底色。
     */
    public static void drawProgressBar(Context ctx, Canvas c, float left, float top, float right, float bottom,
                                       float fraction, int trackColor, int progressColor) {
        if (right <= left || bottom <= top) return;
        fraction = Math.max(0f, Math.min(1f, fraction));
        float h = bottom - top;
        float r = h / 2f;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 1. 绘制底轨
        p.setStyle(Paint.Style.FILL);
        p.setColor(trackColor);
        c.drawRoundRect(new RectF(left, top, right, bottom), r, r, p);

        if (fraction <= 0.001f) return;

        // 2. 绘制进度
        float fillW = (right - left) * fraction;
        float fillRight = left + fillW;
        p.setColor(progressColor);
        c.drawRoundRect(new RectF(left, top, fillRight, bottom), r, r, p);
    }

    /**
     * 优化的 M3E 分割线：
     * M3E 风格下，分割线采用更具质感与呼吸感的设计：
     * - 两端做优雅的渐隐消融（Gradient Fade），避免硬生生切到卡片边缘
     * - 中心点缀柔和的微珠标点或纤细虚实，增强 Material 3 表现力层级
     * - MIUIX 模式下保持通栏利落的纯平细分割线
     */
    public static void drawDivider(Context ctx, Canvas c, float left, float y, float right, int color) {
        if (right <= left) return;
        float d = unit(ctx);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        if (isMiuix(ctx)) {
            p.setColor(color);
            p.setStrokeWidth(Math.max(1f, 0.6f * d));
            c.drawLine(left, y, right, y, p);
        } else {
            // M3E 优化分割线：带渐隐过渡和适度呼吸感
            float strokeH = Math.max(1f, 0.8f * d);
            float fadeLen = Math.min((right - left) * 0.22f, 18 * d);
            int baseAlpha = (color >>> 24);
            if (baseAlpha == 0) baseAlpha = 255;
            int cEdge = withAlpha(color, (int) (baseAlpha * 0.08f));
            int cMid = withAlpha(color, baseAlpha);

            p.setShader(new LinearGradient(left, y, right, y,
                    new int[]{cEdge, cMid, cMid, cEdge},
                    new float[]{0f, fadeLen / (right - left), 1f - fadeLen / (right - left), 1f},
                    Shader.TileMode.CLAMP));
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(strokeH);
            c.drawLine(left, y, right, y, p);
            p.setShader(null);

            // 中心表现力微珠点缀（微型轻质点），提升材质层次
            p.setStyle(Paint.Style.FILL);
            p.setColor(cMid);
            float dotR = Math.max(1.2f, 1.1f * d);
            c.drawCircle((left + right) / 2f, y, dotR, p);
        }
    }
}

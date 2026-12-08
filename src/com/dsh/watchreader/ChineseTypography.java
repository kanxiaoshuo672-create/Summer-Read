package com.dsh.watchreader;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.CharacterStyle;
import android.text.style.ReplacementSpan;
import android.text.style.ScaleXSpan;

/** Keep punctuation groups atomic without inserting characters into saved/searchable text. */
final class ChineseTypography {
    static final String NO_START = "，。！？、；：”’）》】）〕〉」』〗〙〛…％‰℃,.!?;:%)]}";
    static final String NO_END = "“‘（《【〔〈「『〖〘〚([{ ".trim();

    static boolean forbiddenStart(int c) { return NO_START.indexOf(c) >= 0; }
    static boolean forbiddenEnd(int c) { return NO_END.indexOf(c) >= 0; }

    // Caller owns this display-only builder; original Block.text remains untouched.
    static CharSequence apply(SpannableStringBuilder source, TextPaint paint, int width) {
        SpannableStringBuilder out = source;
        // Consecutive CJK punctuation shares some of its side bearings.
        for (int i = 0; i < source.length();) {
            int c = Character.codePointAt(source, i);
            int next = i + Character.charCount(c);
            if (c > 127 && (forbiddenStart(c) || forbiddenEnd(c))
                    && next < source.length()) {
                int n = Character.codePointAt(source, next);
                if (n > 127 && (forbiddenStart(n) || forbiddenEnd(n)))
                    out.setSpan(new ScaleXSpan(.8f), i, next, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            i = next;
        }
        int start = -1, end = -1;
        for (int i = 0; i < source.length();) {
            int c = Character.codePointAt(source, i);
            int next = i + Character.charCount(c);
            int a = -1, b = -1;
            if (forbiddenStart(c) && i > 0 && source.charAt(i - 1) != '\n') {
                a = Character.offsetByCodePoints(source, i, -1); b = next;
            }
            if (forbiddenEnd(c) && next < source.length() && source.charAt(next) != '\n') {
                a = i; b = Character.offsetByCodePoints(source, next, 1);
            }
            if (a >= 0) {
                if (start >= 0 && a < end) end = Math.max(end, b);
                else {
                    if (start >= 0) add(out, start, end, paint, width);
                    start = a; end = b;
                }
            }
            i = next;
        }
        if (start >= 0) add(out, start, end, paint, width);
        return out;
    }

    private static void add(SpannableStringBuilder text, int start, int end, TextPaint paint, int width) {
        SpannableStringBuilder run = new SpannableStringBuilder(text.subSequence(start, end));
        // Paragraph indentation belongs to the outer layout, never to the inline run.
        for (android.text.style.ParagraphStyle span : run.getSpans(0, run.length(), android.text.style.ParagraphStyle.class))
            run.removeSpan(span);
        // TextLine splits replacement drawing at MetricAffectingSpan transitions.
        // A ScaleXSpan/StyleSpan inside it draws the entire punctuation run again
        // for each slice (e.g. 人！」 becomes 人！」人！」人！」).
        // Keep styles inside the nested layout only, preserving their outside
        // portions with distinct wrappers so a style spanning both sides survives.
        for (CharacterStyle span : text.getSpans(start, end, CharacterStyle.class)) {
            int a = text.getSpanStart(span), b = text.getSpanEnd(span);
            if (a >= end || b <= start) continue;
            int flags = text.getSpanFlags(span);
            text.removeSpan(span);
            if (a < start) text.setSpan(CharacterStyle.wrap(span), a, start, flags);
            if (b > end) text.setSpan(CharacterStyle.wrap(span), end, b, flags);
        }
        text.setSpan(new PunctuationRun(run, paint, width), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private static final class PunctuationRun extends ReplacementSpan {
        private StaticLayout layout;
        private CharSequence run;
        private TextPaint runPaint;
        private final int natural;
        private final float scale;
        private final int advance;
        PunctuationRun(CharSequence run, TextPaint paint, int width) {
            natural = Math.max(1, (int) Math.ceil(Layout.getDesiredWidth(run, paint)));
            // A pathological punctuation chain still fits the available line width.
            advance = Math.min(natural, Math.max(1, width));
            scale = advance / (float) natural;
            this.run = run;
            this.runPaint = new TextPaint(paint);
        }
        private StaticLayout layout() {
            if (layout == null) {
                layout = StaticLayout.Builder.obtain(run, 0, run.length(), runPaint, natural)
                        .setIncludePad(false).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).build();
                run = null;
                runPaint = null;
            }
            return layout;
        }
        @Override public int getSize(Paint p, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            if (fm != null) p.getFontMetricsInt(fm);
            return advance;
        }
        @Override public void draw(Canvas c, CharSequence text, int start, int end,
                float x, int top, int y, int bottom, Paint p) {
            StaticLayout layout = layout();
            c.save();
            c.translate(x, y - layout.getLineBaseline(0));
            c.scale(scale, 1f);
            layout.draw(c);
            c.restore();
        }
    }
}

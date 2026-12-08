package com.dsh.watchreader;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.KeyEvent;
import android.widget.Toast;
import java.io.File;
import java.util.Locale;

/** Full book identity, laid out once and scrolled together with its actions. */
public class BookMenuView extends Screen {
    private final File book;
    private final TextPaint head = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF info = new RectF(), open = new RectF(), delete = new RectF(), back = new RectF();
    private StaticLayout titleLayout, fileLayout;
    private String fullTitle;
    private String titleLabel = "书名";
    private float d, top, bottom, titleY, fileY, metaY, scroll, contentBottom;
    private float downX, downY, lastY;
    private boolean moved, armed, attached;
    private long armedAt;
    private Thread metadataWorker;

    public BookMenuView(MainActivity a, File file) {
        super(a);
        book = file;
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        fullTitle = dot > 0 ? name.substring(0, dot) : name;
        head.setTypeface(Ui.TITLE_FACE);
        text.setTypeface(Ui.BODY_FACE);
        small.setTypeface(Ui.LABEL_FACE);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        if (metadataWorker == null && book.getName().toLowerCase(Locale.ROOT).endsWith(".epub")) {
            metadataWorker = new Thread(new Runnable() {
                public void run() {
                    EpubBook epub = null;
                    try {
                        epub = new EpubBook(book);
                        final String title = epub.title();
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                if (!attached || act.isFinishing() || title == null || title.trim().isEmpty()) return;
                                fullTitle = title.trim();
                                titleLabel = "EPUB 书名";
                                layoutContent();
                                invalidate();
                            }
                        });
                    } catch (Exception ignored) {
                        // The full filename remains available even for a damaged EPUB.
                    } finally { if (epub != null) epub.close(); }
                }
            }, "book-menu-title");
            metadataWorker.start();
        }
    }

    @Override protected void onDetachedFromWindow() {
        attached = false;
        super.onDetachedFromWindow();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        layoutContent();
    }

    private StaticLayout wrap(String value, TextPaint p, int width) {
        return StaticLayout.Builder.obtain(value, 0, value.length(), p, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false)
                .setLineSpacing(2 * d, 1.08f).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE).build();
    }

    private void layoutContent() {
        if (getWidth() <= 0) return;
        d = Math.min(Ui.unit(act), getHeight() / Ui.DESIGN_WIDTH);
        top = 52 * d; bottom = getHeight() - 34 * d;
        head.setTextSize(19 * d); text.setTextSize(13 * d); small.setTextSize(10.5f * d);
        float pad = Math.max(26 * d, Ui.roundScreenInset(getWidth(), getHeight(), top, 4 * d));
        int width = Math.max(1, (int)(getWidth() - 2 * pad - 24 * d));
        titleLayout = wrap(fullTitle, text, width);
        fileLayout = wrap(book.getName(), text, width);
        titleY = top + 32 * d;
        fileY = titleY + titleLayout.getHeight() + 32 * d;
        metaY = fileY + fileLayout.getHeight() + 24 * d;
        info.set(pad, top, getWidth() - pad, metaY + 14 * d);
        float y = info.bottom + 10 * d;
        open.set(pad, y, getWidth() - pad, y + 40 * d); y += 48 * d;
        back.set(pad, y, getWidth() - pad, y + 40 * d); y += 48 * d;
        delete.set(pad, y, getWidth() - pad, y + 40 * d);
        contentBottom = delete.bottom + 8 * d;
        scroll = Math.min(scroll, maxScroll());
    }

    private float maxScroll() { return Math.max(0, contentBottom - bottom); }
    private void scrollByAmount(float amount) {
        scroll = Math.max(0, Math.min(maxScroll(), scroll + amount));
        armed = false;
        invalidate();
    }

    @Override protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[Ui.C_BG]);
        head.setColor(t[Ui.C_ON_SURFACE]); text.setColor(t[Ui.C_ON_SURFACE]); small.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        String heading = "书籍详情";
        c.drawText(heading, Ui.isMiuix(act) ? info.left : (getWidth()-head.measureText(heading))/2, 34*d, head);
        if (titleLayout == null) return;
        c.save(); c.clipRect(0, top, getWidth(), bottom); c.translate(0, -scroll);
        paint.setColor(Ui.cardHighColor(act, t));
        c.drawRoundRect(info, Ui.cardRadius(act), Ui.cardRadius(act), paint);
        float x = info.left + 12*d;
        c.drawText(titleLabel, x, titleY - 10*d, small);
        drawLayout(c, titleLayout, x, titleY);
        c.drawText("完整文件名", x, fileY - 10*d, small);
        drawLayout(c, fileLayout, x, fileY);
        String format = book.getName().toLowerCase(Locale.ROOT).endsWith(".epub") ? "EPUB" : "TXT";
        String size = String.format(Locale.ROOT, "%.1f MB", book.length()/1048576.0);
        c.drawText(format + " · " + size, x, metaY, small);
        drawButton(c, open, "打开阅读", t[Ui.C_PRIMARY], t[Ui.C_ON_PRIMARY]);
        drawButton(c, back, "返回书架", t[Ui.C_SECONDARY_CONTAINER], t[Ui.C_ON_SECONDARY_CONTAINER]);
        drawButton(c, delete, armed ? "再点一次删除" : "删除书籍", Ui.cardColor(act,t), t[Ui.C_ERROR]);
        c.restore();
        Ui.drawScrollBlur(c,0,top,getWidth(),bottom,t[Ui.C_BG],scroll,maxScroll(),Ui.scrollBlurEdge(act));
    }
    private void drawLayout(Canvas c, StaticLayout layout, float x, float y) {
        c.save(); c.translate(x,y); layout.draw(c); c.restore();
    }
    private void drawButton(Canvas c, RectF r, String label, int bg, int fg) {
        paint.setColor(bg); c.drawRoundRect(r,Ui.buttonRadius(act,r.height()),Ui.buttonRadius(act,r.height()),paint);
        small.setColor(fg); c.drawText(label,r.centerX()-small.measureText(label)/2,r.centerY()+small.getTextSize()*.35f,small);
    }
    @Override public boolean onTouchEvent(MotionEvent e) {
        switch(e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: downX=e.getX(); downY=lastY=e.getY(); moved=false; return true;
            case MotionEvent.ACTION_MOVE:
                if(Math.abs(e.getY()-downY)>8*d || Math.abs(e.getX()-downX)>8*d) moved=true;
                if(moved) scrollByAmount((lastY-e.getY())*Prefs.touchGain(act));
                lastY=e.getY(); return true;
            case MotionEvent.ACTION_CANCEL: moved=true; armed=false; return true;
            case MotionEvent.ACTION_UP:
                if(moved || e.getY()<top || e.getY()>bottom) return true;
                float y=e.getY()+scroll;
                if(open.contains(e.getX(),y)) { act.openBook(book); return true; }
                if(back.contains(e.getX(),y)) return onBack();
                if(delete.contains(e.getX(),y)) {
                    long now=android.os.SystemClock.uptimeMillis();
                    if(!armed || now-armedAt>4000) { armed=true; armedAt=now; Haptics.warning(act); invalidate(); }
                    else if(book.delete()) {
                        Bookmarks.clear(act,book.getName());
                        if(book.getName().equals(Prefs.lastBook(act))) { Prefs.clearLastBook(act); Prefs.setReadingActive(act,false); }
                        Haptics.success(act); act.showLibrary();
                    } else { armed=false; Toast.makeText(act,"删除失败",Toast.LENGTH_SHORT).show(); invalidate(); }
                } else { armed=false; invalidate(); }
                return true;
        }
        return true;
    }
    @Override public boolean handleRotary(MotionEvent e) {
        if(e.getAction()!=MotionEvent.ACTION_SCROLL) return false;
        float delta=e.getAxisValue(MotionEvent.AXIS_SCROLL);
        if(delta==0) delta=e.getAxisValue(MotionEvent.AXIS_VSCROLL);
        if(delta==0 || !Float.isFinite(delta)) return false;
        scrollByAmount(-Ui.dp(act,Prefs.crownScrollDp(act,delta))); return true;
    }
    @Override public boolean handleKey(int key) {
        if(key==KeyEvent.KEYCODE_DPAD_DOWN || key==KeyEvent.KEYCODE_NAVIGATE_NEXT) { scrollByAmount(40*d); return true; }
        if(key==KeyEvent.KEYCODE_DPAD_UP || key==KeyEvent.KEYCODE_NAVIGATE_PREVIOUS) { scrollByAmount(-40*d); return true; }
        return false;
    }
    @Override public boolean onBack() { act.showLibrary(); return true; }
}

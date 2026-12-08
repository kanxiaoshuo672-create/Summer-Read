package com.dsh.watchreader;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.widget.Toast;

import java.io.File;

/** 长按书籍后的精简操作：删除书籍 / 返回；分组功能已移除。 */
public class BookMenuView extends Screen {

    private final File book;
    private final TextPaint head = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint row = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF deleteRect = new RectF();
    private final RectF backRect = new RectF();
    private boolean deleteArmed;

    public BookMenuView(MainActivity a, File book) {
        super(a);
        this.book = book;
        float d = Ui.unit(a);
        head.setTextSize(Ui.sp(a, Ui.isMiuix(a) ? 19 : Ui.T_TITLE));
        head.setTypeface(Ui.TITLE_FACE);
        row.setTextSize(Ui.sp(a, Ui.T_BODY));
        row.setTypeface(Ui.LABEL_FACE);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        float d = Math.min(Ui.unit(act), h / Ui.DESIGN_WIDTH);
        float pad = 24 * d;
        deleteRect.set(pad, 66 * d, w - pad, 118 * d);
        backRect.set(pad, 126 * d, w - pad, 178 * d);
    }

    @Override
    protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[0]);
        float d = Math.min(Ui.unit(act), getHeight() / Ui.DESIGN_WIDTH);
        head.setTextSize((Ui.isMiuix(act) ? 19 : Ui.T_TITLE) * d);
        row.setTextSize(Ui.T_BODY * d);
        float w = getWidth();
        head.setColor(t[Ui.C_ON_SURFACE]);
        String title = book.getName();
        c.drawText(Ui.ellipsis(head, title, w - 48 * d),
                (w - head.measureText(Ui.ellipsis(head, title, w - 48 * d))) / 2f, 34 * d, head);

        drawRow(c, t, d, deleteRect, deleteArmed ? "再点一次删除" : "删除书籍",
                deleteArmed ? t[Ui.C_ON_ERROR] : t[Ui.C_ERROR], deleteArmed ? t[Ui.C_ERROR] : Ui.cardColor(act, t));
        drawRow(c, t, d, backRect, "返回", t[Ui.C_ON_PRIMARY], t[Ui.C_PRIMARY]);
    }

    private void drawRow(Canvas c, int[] t, float d, RectF r, String text, int fg, int bg) {
        card.setColor(bg);
        c.drawRoundRect(r, Ui.buttonRadius(act, r.height()), Ui.buttonRadius(act, r.height()), card);
        c.save();
        c.clipRect(r);
        row.setColor(fg);
        c.drawText(Ui.ellipsis(row, text, r.width() - 28 * d), r.left + 14 * d,
                r.centerY() + row.getTextSize() * 0.35f, row);
        c.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_UP) return true;
        if (deleteRect.contains(e.getX(), e.getY())) {
            if (!deleteArmed) {
                deleteArmed = true;
                Haptics.warning(act);
                invalidate();
            } else {
                if (book.delete()) {
                    Haptics.success(act);
                    Bookmarks.clear(act, book.getName());
                    if (book.getName().equals(Prefs.lastBook(act))) {
                        Prefs.clearLastBook(act);
                        Prefs.setReadingActive(act, false);
                    }
                    act.showLibrary();
                } else {
                    Toast.makeText(act, "删除失败", Toast.LENGTH_SHORT).show();
                }
            }
            return true;
        }
        if (backRect.contains(e.getX(), e.getY())) {
            act.showLibrary();
            return true;
        }
        return true;
    }

    @Override
    public boolean onBack() {
        act.showLibrary();
        return true;
    }
}

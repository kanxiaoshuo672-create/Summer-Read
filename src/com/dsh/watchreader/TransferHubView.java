package com.dsh.watchreader;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.TextPaint;
import android.view.MotionEvent;

/**
 * 统一导入入口：手机传书和手表文件夹导入放在同一个页面里选择。
 *
 * 两个子页共享返回目标：从子页返回会回到本页，而不是直接回书架；
 * 本页再返回书架。
 */
public class TransferHubView extends Screen {

    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint cardTitle = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint cardSub = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint button = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chip = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF phoneRect = new RectF();
    private final RectF folderRect = new RectF();
    private final RectF backRect = new RectF();

    public TransferHubView(MainActivity a) {
        super(a);
        title.setTextSize(Ui.headlineSize(a));
        title.setTypeface(Ui.TITLE_FACE);
        small.setTextSize(Ui.sp(a, 10.5f));
        small.setTypeface(Ui.BODY_FACE);
        cardTitle.setTextSize(Ui.sp(a, Ui.T_CARD));
        cardTitle.setTypeface(Ui.isMiuix(a) ? Ui.LABEL_FACE : Ui.TITLE_FACE);
        cardSub.setTextSize(Ui.sp(a, 10.5f));
        cardSub.setTypeface(Ui.BODY_FACE);
        button.setTextSize(Ui.sp(a, 12));
        button.setTypeface(Ui.LABEL_FACE);
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        float d = Math.min(Ui.unit(act), getHeight() > 0 ? getHeight() / 250f : Ui.unit(act));
        float pad = 24 * d;
        float bw = w - 2 * pad;
        phoneRect.set(pad, 60 * d, pad + bw, 110 * d);
        folderRect.set(pad, 118 * d, pad + bw, 168 * d);
        backRect.set(w * .22f, h - 56 * d, w * .78f, h - 12 * d);
    }

    @Override
    protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[0]);
        float d = Math.min(Ui.unit(act), getHeight() > 0 ? getHeight() / 250f : Ui.unit(act));
        applyType(d);
        float w = getWidth();
        title.setColor(t[Ui.C_ON_SURFACE]);
        small.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        String h = "导入书籍";
        boolean mi = Ui.isMiuix(act);
        float pad = 24 * d;
        float titleX = mi ? pad : (w - title.measureText(h)) / 2f;
        c.drawText(h, titleX, 32 * d, title);
        String sub = "手机传书或从手表文件夹导入";
        float subX = mi ? pad : (w - small.measureText(sub)) / 2f;
        c.drawText(sub, subX, 50 * d, small);

        drawCard(c, t, d, phoneRect, "手机传书", "扫码上传 .txt / .epub");
        drawCard(c, t, d, folderRect, "文件夹导入", "从手表文件夹选择");

        small.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        String hint = "两种方式都会把书放进书架";
        c.drawText(hint, (w - small.measureText(hint)) / 2f, 186 * d, small);

        chip.setColor(t[Ui.C_SECONDARY_CONTAINER]);
        c.drawRoundRect(backRect, Ui.buttonRadius(act, backRect.height()),
                Ui.buttonRadius(act, backRect.height()), chip);
        button.setColor(t[Ui.C_ON_SECONDARY_CONTAINER]);
        String back = "返回书架";
        c.drawText(back, (w - button.measureText(back)) / 2f,
                backRect.centerY() + button.getTextSize() * 0.35f, button);
    }

    /** Layout shrinks to fit short screens; type must follow the same scale. */
    private void applyType(float d) {
        title.setTextSize((Ui.isMiuix(act) ? 22 : Ui.T_HEADLINE) * d);
        small.setTextSize(10.5f * d);
        cardTitle.setTextSize(Ui.T_CARD * d);
        cardSub.setTextSize(10.5f * d);
        button.setTextSize(12 * d);
    }

    private void drawCard(Canvas c, int[] t, float d, RectF r, String titleText, String subText) {
        card.setColor(Ui.cardColor(act, t));
        Ui.drawSurface(act, c, r, card, r == phoneRect, r == folderRect);
        c.save();
        c.clipRect(r);
        cardTitle.setColor(t[Ui.C_ON_SURFACE]);
        cardSub.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        float maxW = Math.max(0, r.width() - 18 * d - 34 * d);
        c.drawText(Ui.ellipsis(cardTitle, titleText, maxW), r.left + 18 * d, r.top + 26 * d, cardTitle);
        c.drawText(Ui.ellipsis(cardSub, subText, maxW), r.left + 18 * d, r.top + 42 * d, cardSub);
        button.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        c.drawText("›", r.right - 22 * d, r.centerY() + 5 * d, button);
        button.setColor(t[Ui.C_ON_SECONDARY_CONTAINER]);
        c.restore();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_UP) return true;
        if (phoneRect.contains(e.getX(), e.getY())) {
            act.setScreen(new UploadView(act, this));
            return true;
        }
        if (folderRect.contains(e.getX(), e.getY())) {
            act.setScreen(new ImportView(act, this));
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

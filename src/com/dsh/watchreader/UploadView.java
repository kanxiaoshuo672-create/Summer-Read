package com.dsh.watchreader;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.util.EnumMap;
import java.util.Map;

/**
 * 无线传书页：二维码 + 地址/令牌 + 传输进度 + 返回。
 *
 * 网页端与 HTTP 服务见 TransferServer / assets/transfer.html：手机扫码后可上传、
 * 查看手表书架、导出或删除书籍；传输中返回需要二次确认，避免误断传书。
 */
public class UploadView extends Screen {

    private final Screen back;
    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint big = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tiny = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint btnText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint card = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accent = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint btnBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint errorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final Handler handler = new Handler();
    private final RectF cardRect = new RectF();
    private final RectF btnRect = new RectF();
    private final RectF retryRect = new RectF();
    private final RectF barRect = new RectF();
    private final RectF barTrackRect = new RectF();

    private TransferServer server;
    private BitMatrix qr;
    private String host;
    private String token;
    private String url;
    private int received;
    private boolean transferring;
    private boolean saved;
    private boolean pendingExit;
    private float progress;
    private String fileName = "";
    private long lastProgressDrawAt;
    private int lastProgressPercent = -1;

    private final Runnable resetRunnable = new Runnable() {
        @Override
        public void run() {
            saved = false;
            progress = 0f;
            fileName = "";
            invalidate();
        }
    };

    private final Runnable pendingRunnable = new Runnable() {
        @Override
        public void run() {
            pendingExit = false;
            invalidate();
        }
    };

    public UploadView(MainActivity a, Screen backScreen) {
        super(a);
        back = backScreen;
        title.setTextSize(Ui.headlineSize(a));
        title.setTypeface(Ui.TITLE_FACE);
        big.setTextSize(Ui.sp(a, 34));
        big.setTypeface(Ui.TITLE_FACE);
        small.setTextSize(Ui.sp(a, 11));
        small.setTypeface(Ui.BODY_FACE);
        tiny.setTextSize(Ui.sp(a, 9));
        tiny.setTypeface(Ui.BODY_FACE);
        btnText.setTextSize(Ui.sp(a, 13));
        btnText.setTypeface(Ui.LABEL_FACE);
        card.setAntiAlias(true);

        server = act.ensureServer();
        if (server != null) received = server.uploadedCount();
        syncServer();
    }

    private void syncServer() {
        qr = null;
        host = null;
        token = null;
        url = null;
        if (server == null || !server.isRunning()) return;
        token = server.token();
        host = server.host();
        if (host == null) return;
        url = host + "/?token=" + token;
        buildQr();
    }

    private void buildQr() {
        if (url == null) {
            qr = null;
            return;
        }
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<EncodeHintType, Object>(EncodeHintType.class);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            hints.put(EncodeHintType.MARGIN, 4);
            qr = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 0, 0, hints);
        } catch (Exception e) {
            qr = null;
        }
    }

    // ---- 服务端回调（MainActivity 已切回 UI 线程） ----

    public void onTransferStarted(String name, long total) {
        if (act.screen != this) return;
        handler.removeCallbacks(resetRunnable);
        pendingExit = false;
        handler.removeCallbacks(pendingRunnable);
        transferring = true;
        saved = false;
        lastProgressDrawAt = 0;
        lastProgressPercent = -1;
        progress = 0.05f;
        fileName = name == null ? "" : name;
        invalidate();
    }

    public void onTransferProgress(String name, float p, long read, long total) {
        if (act.screen != this) return;
        transferring = true;
        float nextProgress = Math.max(0.05f, Math.min(0.99f, p));
        int percent = Math.round(nextProgress * 100f);
        long now = android.os.SystemClock.uptimeMillis();
        if (percent == lastProgressPercent && now - lastProgressDrawAt < 250) return;
        progress = nextProgress;
        lastProgressPercent = percent;
        lastProgressDrawAt = now;
        if (name != null && !name.isEmpty()) fileName = name;
        invalidate();
    }

    public void onTransferSaved(String name) {
        if (act.screen != this) return;
        transferring = false;
        saved = true;
        progress = 1f;
        if (name != null && !name.isEmpty()) fileName = name;
        received = server == null ? received + 1 : server.uploadedCount();
        Haptics.success(act);
        pendingExit = false;
        handler.removeCallbacks(pendingRunnable);
        handler.removeCallbacks(resetRunnable);
        handler.postDelayed(resetRunnable, 1200);
        invalidate();
    }

    public void onTransferAborted() {
        if (act.screen != this) return;
        transferring = false;
        saved = false;
        progress = 0f;
        pendingExit = false;
        handler.removeCallbacks(pendingRunnable);
        handler.removeCallbacks(resetRunnable);
        filenameReset();
        invalidate();
    }

    private void filenameReset() {
        fileName = "";
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        float d = Math.min(Ui.unit(act), getHeight() / 248f);
        float side = Math.min(w - 48 * d, h - 150 * d);
        side = Math.max(70 * d, side);
        float top = 42 * d;
        cardRect.set((w - side) / 2f, top, (w + side) / 2f, top + side);

        float bh = 44 * d;
        float bw = 100 * d;
        float by = h - bh - 12 * d;
        btnRect.set((w - bw) / 2f, by, (w + bw) / 2f, by + bh);

        float rw = 84 * d;
        float rh = 40 * d;
        float ry = by - rh - 16 * d;
        retryRect.set((w - rw) / 2f, ry, (w + rw) / 2f, ry + rh);

        float bw2 = 150 * d;
        float base = by;
        barTrackRect.set((w - bw2) / 2f, base - 58 * d, (w + bw2) / 2f, base - 52 * d);
        barRect.set(barTrackRect);
    }

    @Override
    protected void onDraw(Canvas c) {
        int[] t = Ui.palette(act);
        c.drawColor(t[0]);
        float d = Math.min(Ui.unit(act), getHeight() / 248f);
        float w = getWidth();
        title.setTextSize((Ui.isMiuix(act) ? 22 : Ui.T_HEADLINE) * d);
        small.setTextSize(11 * d);
        tiny.setTextSize(9 * d);
        title.setColor(t[1]);
        small.setColor(t[2]);
        tiny.setColor(t[2]);
        accent.setColor(t[Ui.C_PRIMARY]);
        ink.setColor(Ui.QR_FOREGROUND);
        card.setColor(t[Ui.C_SURFACE]);
        errorPaint.setColor(t[Ui.C_ERROR]);

        String head = "无线传书";
        boolean mi = Ui.isMiuix(act);
        float titleX = mi ? cardRect.left : (w - title.measureText(head)) / 2f;
        c.drawText(head, titleX, 32 * d, title);

        if (transferring || saved) {
            drawProgress(c, t, d, w);
        } else if (server == null || !server.isRunning()) {
            drawServerError(c, t, d, w);
        } else if (url == null) {
            drawOffline(c, t, d, w);
        } else {
            drawReady(c, t, d, w);
        }

        if (server == null || !server.isRunning()) drawRetry(c, t, d, w);
        drawReturn(c, t, d, w);

        if (pendingExit) {
            errorPaint.setColor(t[Ui.C_ERROR]);
            errorPaint.setTextSize(9 * d);
            String warn = "再按一次返回将中断传输";
            c.drawText(warn, (w - errorPaint.measureText(warn)) / 2f,
                    btnRect.top - 10 * d, errorPaint);
        }
    }

    private void drawReady(Canvas c, int[] t, float d, float w) {
        card.setColor(Ui.QR_BACKGROUND);
        c.drawRoundRect(cardRect, Ui.cardRadius(act), Ui.cardRadius(act), card);
        if (qr != null) {
            float cell = cardRect.width() / qr.getWidth();
            float ox = cardRect.left;
            float oy = cardRect.top;
            for (int y = 0; y < qr.getHeight(); y++) {
                for (int x = 0; x < qr.getWidth(); x++) {
                    if (qr.get(x, y)) {
                        c.drawRect(ox + x * cell, oy + y * cell,
                                ox + (x + 1) * cell + 0.35f, oy + (y + 1) * cell + 0.35f, ink);
                    }
                }
            }
        }

        float infoTop = cardRect.bottom + 8 * d;
        float infoBottom = infoTop + 26 * d;
        float infoL = cardRect.left + 10 * d;
        float infoR = cardRect.right - 10 * d;
        float infoW = infoR - infoL;
        card.setColor(Ui.cardHighColor(act, t));
        c.drawRoundRect(infoL, infoTop, infoR, infoBottom, Ui.buttonRadius(act, infoBottom-infoTop), Ui.buttonRadius(act, infoBottom-infoTop), card);
        c.save();
        c.clipRect(infoL, infoTop, infoR, infoBottom);

        float hostY = infoTop + 11 * d;
        small.setColor(t[4]);
        small.setTextSize(12.5f * d);
        String hostText = host.replace("http://", "");
        while (small.getTextSize() > 8 * d && small.measureText(hostText) > infoW - 12 * d) {
            small.setTextSize(small.getTextSize() - d * 0.5f);
        }
        hostText = Ui.ellipsis(small, hostText, infoW - 12 * d);
        c.drawText(hostText, (w - small.measureText(hostText)) / 2f, hostY, small);

        tiny.setColor(t[2]);
        tiny.setTextSize(9.5f * d);
        String tokenText = Ui.ellipsis(tiny, "令牌 " + token, infoW - 12 * d);
        c.drawText(tokenText, (w - tiny.measureText(tokenText)) / 2f, infoTop + 21.5f * d, tiny);
        c.restore();

        String status = received > 0 ? "已接收 " + received + " 本 · 等待扫码" : "服务已开启 · 等待手机扫码";
        tiny.setColor(t[2]);
        status = Ui.ellipsis(tiny, status, w - 30 * d);
        float tw = tiny.measureText(status);
        float sx = (w - tw) / 2f;
        float sy = infoBottom + 11 * d;
        accent.setColor(t[4]);
        c.drawCircle(sx - 5 * d, sy - 3 * d, 2.2f * d, accent);
        c.drawText(status, sx, sy, tiny);
    }

    private void drawProgress(Canvas c, int[] t, float d, float w) {
        int pct = saved ? 100 : Math.max(5, Math.min(99, Math.round(progress * 100)));
        float base = btnRect.top;
        big.setColor(t[4]);
        big.setTextSize(34 * d);
        String ps = pct + "%";
        c.drawText(ps, (w - big.measureText(ps)) / 2f, base - 95 * d, big);

        small.setColor(t[1]);
        small.setTextSize(10.5f * d);
        String name = fileName == null || fileName.isEmpty() ? "正在接收…" : fileName;
        String shown = Ui.ellipsis(small, name, w - 56 * d);
        c.drawText(shown, (w - small.measureText(shown)) / 2f, base - 73 * d, small);

        track.setColor(t[Ui.C_SURFACE_HIGH]);
        track.setAlpha(255);
        c.drawRoundRect(barTrackRect, 3 * d, 3 * d, track);
        fill.setColor(t[Ui.C_PRIMARY]);
        barRect.set(barTrackRect);
        barRect.right = barRect.left + barTrackRect.width() * (pct / 100f);
        if (barRect.width() > 0) c.drawRoundRect(barRect, 3 * d, 3 * d, fill);

        tiny.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        tiny.setTextSize(10.5f * d);
        String status = saved ? "已存入书架" : "传输中…";
        c.drawText(status, (w - tiny.measureText(status)) / 2f, base - 36 * d, tiny);

        tiny.setTextSize(9.5f * d);
        String hint = saved ? "已接收 " + received + " 本" : "请保持手表屏幕常亮";
        tiny.setColor(t[Ui.C_ON_SURFACE_VARIANT]);
        c.drawText(hint, (w - tiny.measureText(hint)) / 2f, base - 20 * d, tiny);
    }

    private void drawServerError(Canvas c, int[] t, float d, float w) {
        float base = btnRect.top;
        small.setColor(t[1]);
        small.setTextSize(14 * d);
        String a = Ui.ellipsis(small, "传书服务没有启动", w - 30 * d);
        c.drawText(a, (w - small.measureText(a)) / 2f, base - 88 * d, small);
        tiny.setColor(t[2]);
        tiny.setTextSize(10 * d);
        String b = Ui.ellipsis(tiny, "端口被占用，或手表未连 Wi-Fi", w - 30 * d);
        c.drawText(b, (w - tiny.measureText(b)) / 2f, base - 69 * d, tiny);
        String c2 = Ui.ellipsis(tiny, "点「重启服务」再试一次", w - 30 * d);
        c.drawText(c2, (w - tiny.measureText(c2)) / 2f, base - 53 * d, tiny);
    }

    private void drawOffline(Canvas c, int[] t, float d, float w) {
        float base = btnRect.top;
        small.setColor(t[1]);
        small.setTextSize(14 * d);
        String a = Ui.ellipsis(small, "没连上 Wi-Fi", w - 30 * d);
        c.drawText(a, (w - small.measureText(a)) / 2f, base - 85 * d, small);
        tiny.setColor(t[2]);
        tiny.setTextSize(10 * d);
        String b = Ui.ellipsis(tiny, "手表和手机要连同一个网络", w - 30 * d);
        c.drawText(b, (w - tiny.measureText(b)) / 2f, base - 66 * d, tiny);
        String c2 = Ui.ellipsis(tiny, "点屏幕刷新地址", w - 30 * d);
        c.drawText(c2, (w - tiny.measureText(c2)) / 2f, base - 49 * d, tiny);
    }

    private void drawRetry(Canvas c, int[] t, float d, float w) {
        retryRect.set((w - 108 * d) / 2f, btnRect.top - 40 * d - 8 * d,
                (w + 108 * d) / 2f, btnRect.top - 8 * d);
        btnBg.setColor(t[Ui.C_SECONDARY_CONTAINER]);
        c.drawRoundRect(retryRect, Ui.buttonRadius(act, retryRect.height()), Ui.buttonRadius(act, retryRect.height()), btnBg);
        btnText.setColor(t[Ui.C_ON_SECONDARY_CONTAINER]);
        btnText.setTextSize(12 * d);
        String s = "重启服务";
        c.drawText(s, (w - btnText.measureText(s)) / 2f,
                retryRect.centerY() + btnText.getTextSize() * 0.36f, btnText);
        btnText.setTextSize(13 * d);
    }

    private void drawReturn(Canvas c, int[] t, float d, float w) {
        btnBg.setColor(t[Ui.C_PRIMARY]);
        c.drawRoundRect(btnRect, Ui.buttonRadius(act, btnRect.height()), Ui.buttonRadius(act, btnRect.height()), btnBg);
        btnText.setColor(t[Ui.C_ON_PRIMARY]);
        btnText.setTextSize(13 * d);
        String s = back instanceof ReaderView ? "返回阅读"
                : (back instanceof TransferHubView ? "返回导入" : "返回书架");
        c.drawText(s, (w - btnText.measureText(s)) / 2f,
                btnRect.centerY() + btnText.getTextSize() * 0.36f, btnText);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() != MotionEvent.ACTION_UP) return true;
        if (btnRect.contains(e.getX(), e.getY())) {
            onBack();
            return true;
        }
        if ((server == null || !server.isRunning()) && retryRect.contains(e.getX(), e.getY())) {
            retry();
            return true;
        }
        if (!transferring) refreshAddress();
        return true;
    }

    private void retry() {
        TransferServer s = act.ensureServer();
        if (s == null) {
            Toast.makeText(act, "端口被占用，传书没开起来", Toast.LENGTH_LONG).show();
            return;
        }
        server = s;
        received = s.uploadedCount();
        syncServer();
        invalidate();
    }

    private final Runnable checkConnection = new Runnable() {
        @Override public void run() {
            refreshAddress();
            if (isAttachedToWindow()) handler.postDelayed(this, 2000);
        }
    };

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        handler.removeCallbacks(checkConnection);
        handler.post(checkConnection);
    }

    private void refreshAddress() {
        TransferServer s = act.server;
        if (s == null || !s.isRunning()) {
            server = s;
            host = token = url = null;
            qr = null;
            invalidate();
            return;
        }
        if (s != server) {
            server = s;
            received = s.uploadedCount();
            syncServer();
            invalidate();
            return;
        }
        if (!server.isRunning()) return;
        String h = server.host();
        if (h == null) {
            if (host != null || qr != null) {
                host = token = url = null;
                qr = null;
                invalidate();
            }
            return;
        }
        if (!h.equals(host) || qr == null) {
            host = h;
            token = server.token();
            url = host + "/?token=" + token;
            buildQr();
            invalidate();
        }
    }

    @Override
    public boolean onBack() {
        if (transferring && !pendingExit) {
            pendingExit = true;
            handler.removeCallbacks(pendingRunnable);
            handler.postDelayed(pendingRunnable, Ui.CONFIRM_TIMEOUT_MS);
            invalidate();
            return true;
        }
        handler.removeCallbacksAndMessages(null);
        act.stopServer();
        if (back != null) act.setScreen(back);
        else act.showLibrary();
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null);
        super.onDetachedFromWindow();
    }
}

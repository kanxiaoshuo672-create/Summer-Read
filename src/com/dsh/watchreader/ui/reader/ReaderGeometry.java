package com.dsh.watchreader.ui.reader;

/**
 * 阅读页的纯几何计算：内边距、内容区、圆屏弧半径、胶囊点击区域。
 *
 * 不引用 Canvas/Paint/RectF，输入都是像素或 dp 标量，可在 host JVM 直接测试。
 */
final class ReaderGeometry {
    private ReaderGeometry() {
    }

    static final class Metrics {
        final int padX;
        final int padTop;
        final int padBottom;
        final int contentW;
        final int contentH;
        /** 内容矩形四角到圆心的最大距离，以及允许的安全半径；测试/诊断用。 */
        final float cornerRadius;
        final float safeRadius;

        Metrics(int padX, int padTop, int padBottom, int contentW, int contentH,
                float cornerRadius, float safeRadius) {
            this.padX = padX;
            this.padTop = padTop;
            this.padBottom = padBottom;
            this.contentW = contentW;
            this.contentH = contentH;
            this.cornerRadius = cornerRadius;
            this.safeRadius = safeRadius;
        }
    }

    /**
     * 466×466 圆屏的正文安全区。
     *
     * 先把基础上下留白加大到“矩形四角落在安全圆内”，再按最终上下边界反推
     * 水平留白；这样不会为了一个角把整页正文压成窄条，也不会在低 DPI/大字号
     * 时让首行或末行压到圆弧之外。安全半径比物理半径再小 2 unit，给抗锯齿和
     * 表冠误触留余量。
     */
    static Metrics metrics(int width, int height, float unit) {
        int padX = (int) (30 * unit);
        int padTop = (int) (44 * unit);
        // Footer reserves the button height, its upper touch slop and the round bezel inset.
        int padBottom = (int) Math.ceil((24 + 8 + 16) * unit);
        if (width < 64 || height < 64) {
            return new Metrics(padX, padTop, padBottom,
                    Math.max(40, width - 2 * padX), Math.max(40, height - padTop - padBottom),
                    0f, 0f);
        }

        float safeRadius = Math.max(1f, Math.min(width, height) / 2f - 2 * unit);
        float centerX = width / 2f;
        float centerY = height / 2f;
        int minPadX = (int) (30 * unit);
        int minPadTop = (int) (44 * unit);
        int minPadBottom = (int) Math.ceil((24 + 8 + 16) * unit);

        // 两次迭代足够：上下留白改变后，水平留白只需再校一次。
        for (int pass = 0; pass < 2; pass++) {
            float dx = Math.max(0f, centerX - padX);
            float verticalReach = (float) Math.sqrt(Math.max(0f, safeRadius * safeRadius - dx * dx));
            padTop = Math.max(minPadTop, (int) Math.ceil(centerY - verticalReach));
            padBottom = Math.max(minPadBottom, (int) Math.ceil(centerY - verticalReach));

            float topDy = Math.max(0f, centerY - padTop);
            // 对上下两个边界分别取所需水平内缩，再取较大者。
            float topReach = (float) Math.sqrt(Math.max(0f, safeRadius * safeRadius - topDy * topDy));
            float bottomDistance = Math.max(0f, height - padBottom - centerY);
            float bottomReach = (float) Math.sqrt(
                    Math.max(0f, safeRadius * safeRadius - bottomDistance * bottomDistance));
            padX = Math.max(minPadX, (int) Math.ceil(centerX - Math.min(topReach, bottomReach)));
            if (padX < 0) padX = 0;
        }

        int contentW = Math.max(40, width - 2 * padX);
        int contentH = Math.max(40, height - padTop - padBottom);
        float corner = cornerDistance(
                padX, width - padX, padTop, height - padBottom, centerX, centerY);
        return new Metrics(padX, padTop, padBottom, contentW, contentH, corner, safeRadius);
    }

    /**
     * 内容矩形四个角到圆心的最大距离。必须用绝对值：当上下边距不对称时，
     * 矩形可能整体落在圆心上方或下方，max(0, y - centerY) 会漏掉整条边。
     */
    static float cornerDistance(float left, float right, float top, float bottom,
                                float centerX, float centerY) {
        float corner = 0f;
        for (float x : new float[]{left, right}) {
            for (float y : new float[]{top, bottom}) {
                float dx = Math.abs(x - centerX);
                float dy = Math.abs(y - centerY);
                corner = Math.max(corner, (float) Math.sqrt(dx * dx + dy * dy));
            }
        }
        return corner;
    }

    static float arcRadius(int width, int height, float unit) {
        return Math.min(width, height) / 2f - 2 * unit;
    }

    static float chapterTitleMaxWidth(float arcLength) {
        return Math.max(1f, arcLength * 0.92f);
    }

    static float dragSlopDp(boolean pillDown) {
        return pillDown ? 18f : 8f;
    }

    static boolean inPill(float x, float y, float left, float top, float right, float bottom, float hit) {
        return x > left - hit && x < right + hit && y > top - hit && y < bottom + hit;
    }
}

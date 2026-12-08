package com.dsh.watchreader;

import android.graphics.Bitmap;
import android.text.StaticLayout;

/** 阅读内容的最小单元：段落、标题、图片、分隔线。 */
public class Block {
    public static final int TEXT = 0;
    public static final int HEADING = 1;
    public static final int IMAGE = 2;
    public static final int HR = 3;
    public static final int NAV_PREV = 4;
    public static final int NAV_NEXT = 5;
    public static final int END = 6;

    public final int type;
    public CharSequence text;
    public int level;
    public String image;
    public boolean center;

    // EPUB 计算样式；长度保留 CSS 单位，由 ReaderView 按当前字号/视口换算。
    public String alignment;
    public String textIndent;
    public String marginLeft, marginRight, marginTop, marginBottom;

    // 运行时渲染缓存
    public StaticLayout layout;
    public Bitmap bitmap;
    public int top;
    public int height;
    public int drawLeft; // Resolved at layout time, never parse CSS in the draw loop.

    public Block(int type) {
        this.type = type;
    }

    public static Block text(CharSequence s) {
        Block b = new Block(TEXT);
        b.text = s;
        return b;
    }

    public static Block heading(CharSequence s, int level) {
        Block b = new Block(HEADING);
        b.text = s;
        b.level = level;
        return b;
    }

    public static Block image(String path) {
        Block b = new Block(IMAGE);
        b.image = path;
        return b;
    }

    public static Block hr() {
        return new Block(HR);
    }

    public static Block navPrev(String text) {
        Block b = new Block(NAV_PREV);
        b.text = text;
        return b;
    }

    public static Block navNext(String text) {
        Block b = new Block(NAV_NEXT);
        b.text = text;
        return b;
    }

    public static Block end() {
        Block b = new Block(END);
        b.text = "— 全书完 —";
        return b;
    }
}

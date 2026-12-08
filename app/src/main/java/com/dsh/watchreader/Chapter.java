package com.dsh.watchreader;

import java.util.ArrayList;

/** 一章：标题 + 若干块。chars 用于章内定位，weight 用于整书进度估算。 */
public class Chapter {
    public String title = "";
    public final ArrayList<Block> blocks = new ArrayList<Block>();
    public int chars;
    public int weight;
}

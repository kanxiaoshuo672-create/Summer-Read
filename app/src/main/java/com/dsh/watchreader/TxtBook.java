package com.dsh.watchreader;

import android.graphics.Bitmap;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** TXT：整文本 + 章节索引 + 按段落切块。 */
public class TxtBook implements Book {

    private static final Pattern CHAPTER = Pattern.compile(
            "(?m)^[ \\t\\u3000]*(第[0-9零〇一二三四五六七八九十百千万两]{1,10}[章节回卷集部篇]"
                    + "|序章|楔子|引子|前言|后记|尾声|番外)[^\\n]{0,30}$");

    private static final Pattern AUTHOR = Pattern.compile("(?:作者|著者)[:：\\s]*([^\\n\\r]{1,30})");

    private final File file;
    private final String title;
    private final String author;
    private final String text;
    private final String charsetName;
    private final String[] chapterTitles;
    private final int[] chapterStart;
    private final int[] chapterEnd;
    private final int total;

    private int cachedIndex = -1;
    private Chapter cached;

    public TxtBook(File f) throws IOException {
        file = f;
        String name = stripExt(f.getName());
        byte[] data = readAll(f);
        Decoded d = decode(data);
        text = d.text;
        charsetName = d.charset;

        Matcher am = AUTHOR.matcher(text.length() > 3000 ? text.substring(0, 3000) : text);
        author = am.find() ? am.group(1).trim() : "";

        List<Integer> starts = new ArrayList<Integer>();
        List<String> names = new ArrayList<String>();
        Matcher m = CHAPTER.matcher(text);
        while (m.find()) {
            String line = m.group().trim();
            if (line.length() > 40) continue;
            starts.add(m.start());
            names.add(line);
        }
        if (starts.size() < 2) {
            starts.clear();
            names.clear();
            int step = 4000;
            for (int i = 0; i < text.length(); i += step) {
                int s = i;
                if (i > 0) {
                    int nl = text.indexOf('\n', i - 400);
                    if (nl > 0 && nl < i + 400) s = nl + 1;
                }
                if (!starts.isEmpty() && s <= starts.get(starts.size() - 1)) s = starts.get(starts.size() - 1) + 1;
                starts.add(s);
                names.add("第 " + starts.size() + " 段");
            }
            if (starts.isEmpty()) {
                starts.add(0);
                names.add("正文");
            }
        }
        if (starts.get(0) != 0) {
            starts.add(0, 0);
            names.add(0, "开始");
        }
        int n = starts.size();
        chapterTitles = names.toArray(new String[n]);
        chapterStart = new int[n];
        chapterEnd = new int[n];
        for (int i = 0; i < n; i++) {
            chapterStart[i] = starts.get(i);
            chapterEnd[i] = (i + 1 < n) ? starts.get(i + 1) : text.length();
        }
        total = text.length();
        title = name;
    }

    @Override
    public String title() {
        return title;
    }

    @Override
    public String author() {
        return author;
    }

    @Override
    public String format() {
        return "TXT";
    }

    @Override
    public File file() {
        return file;
    }

    @Override
    public int chapterCount() {
        return chapterStart.length;
    }

    @Override
    public String chapterTitle(int index) {
        return chapterTitles[Math.max(0, Math.min(index, chapterTitles.length - 1))];
    }

    @Override
    public Chapter chapter(int index) {
        index = Math.max(0, Math.min(index, chapterCount() - 1));
        if (index == cachedIndex && cached != null) return cached;
        Chapter ch = new Chapter();
        ch.title = chapterTitles[index];
        String s = text.substring(chapterStart[index], chapterEnd[index]);
        int lineStart = 0;
        int n = s.length();
        for (int i = 0; i <= n; i++) {
            if (i == n || s.charAt(i) == '\n') {
                int end = i;
                if (end > lineStart && s.charAt(end - 1) == '\r') end--;
                if (end > lineStart) {
                    String line = s.substring(lineStart, end).trim();
                    if (!line.isEmpty()) {
                        ch.blocks.add(Block.text(line));
                        ch.chars += line.length();
                    }
                }
                lineStart = i + 1;
            }
        }
        ch.weight = n;
        cachedIndex = index;
        cached = ch;
        return ch;
    }

    @Override
    public Bitmap image(String path, int targetWidth) {
        return null;
    }

    @Override
    public int percent(int chapterIndex, int charOffset, int chapterChars) {
        if (total <= 0) return 0;
        int offset = chapterStart[Math.max(0, Math.min(chapterIndex, chapterCount() - 1))] + Math.max(0, charOffset);
        return (int) Math.min(100, offset * 100L / total);
    }

    @Override
    public void close() {
    }

    private static String stripExt(String name) {
        int i = name.lastIndexOf('.');
        return i > 0 ? name.substring(0, i) : name;
    }

    private static byte[] readAll(File f) throws IOException {
        long len = f.length();
        if (len > Limits.TXT_BYTES) throw new IOException("TXT 文件超过 " + Limits.sizeLabel(Limits.TXT_BYTES));
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(len, 1 << 20));
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    static class Decoded {
        String text;
        String charset;
    }

    static Decoded decode(byte[] d) {
        Decoded r = new Decoded();
        if (d.length >= 3 && (d[0] & 0xFF) == 0xEF && (d[1] & 0xFF) == 0xBB && (d[2] & 0xFF) == 0xBF) {
            r.text = new String(d, 3, d.length - 3, StandardCharsets.UTF_8);
            r.charset = "UTF-8";
            return r;
        }
        if (d.length >= 2 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xFE) {
            r.text = new String(d, 2, d.length - 2, StandardCharsets.UTF_16LE);
            r.charset = "UTF-16LE";
            return r;
        }
        if (d.length >= 2 && (d[0] & 0xFF) == 0xFE && (d[1] & 0xFF) == 0xFF) {
            r.text = new String(d, 2, d.length - 2, StandardCharsets.UTF_16BE);
            r.charset = "UTF-16BE";
            return r;
        }
        if (validUtf8(d)) {
            r.text = new String(d, StandardCharsets.UTF_8);
            r.charset = "UTF-8";
            return r;
        }
        int zeros = 0, sample = Math.min(d.length, 4096);
        for (int i = 1; i < sample; i += 2) if (d[i] == 0) zeros++;
        if (sample > 64 && zeros > sample / 4) {
            r.text = new String(d, StandardCharsets.UTF_16LE);
            r.charset = "UTF-16LE?";
            return r;
        }
        r.text = new String(d, Charset.forName("GB18030"));
        r.charset = "GB18030";
        return r;
    }

    private static boolean validUtf8(byte[] d) {
        CharsetDecoder dec = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            dec.decode(ByteBuffer.wrap(d));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }
}

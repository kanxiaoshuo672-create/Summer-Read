package com.dsh.watchreader;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.graphics.Typeface;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.net.URLDecoder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** EPUB2/3：container → OPF → spine/NCX/nav → XHTML 转块。 */
public class EpubBook implements Book {

    private static class SpineItem {
        String href;
        String id;
        String title;
        int size;
        int bytesBefore;
    }

    private final File file;
    private final ZipFile zip;
    private final List<SpineItem> spine = new ArrayList<SpineItem>();
    private final Map<String, String[]> manifest = new LinkedHashMap<String, String[]>();
    private final Map<String, String> tocTitles = new HashMap<String, String>();
    private String title;
    private String author = "";
    private String coverPath;
    private int totalWeight;
    private int cachedIndex = -1;
    private Chapter cached;
    private final Map<String, Bitmap> imageCache = new HashMap<String, Bitmap>();

    public EpubBook(File f) throws IOException {
        file = f;
        zip = new ZipFile(f);
        title = stripExt(f.getName());

        ZipEntry enc = zip.getEntry("META-INF/encryption.xml");
        if (enc != null) {
            close();
            throw new IOException("这本 EPUB 有 DRM，暂不支持");
        }

        String opfPath = findOpfPath();
        if (opfPath == null) {
            close();
            throw new IOException("不是有效的 EPUB：缺 OPF");
        }
        String opfDir = dirOf(opfPath);
        parseOpf(opfPath, opfDir);
        String tocId = null;
        parseToc(opfDir);
        loadWeights();
        if (spine.isEmpty()) {
            close();
            throw new IOException("这本 EPUB 没有正文");
        }
    }

    private static String stripExt(String n) {
        int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(0, i) : n;
    }

    private static String dirOf(String path) {
        int i = path.lastIndexOf('/');
        return i > 0 ? path.substring(0, i) : "";
    }

    private static XmlPullParser newParser() {
        XmlPullParser p = Xml.newPullParser();
        try {
            p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        } catch (Exception ignored) {
        }
        return p;
    }

    private static String local(String name) {
        int i = name.lastIndexOf(':');
        return i >= 0 ? name.substring(i + 1) : name;
    }

    private String findOpfPath() throws IOException {
        ZipEntry e = zip.getEntry("META-INF/container.xml");
        if (e == null) return null;
        XmlPullParser p = newParser();
        InputStream in = zip.getInputStream(e);
        try {
            p.setInput(in, null);
            int ev;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "rootfile".equals(local(p.getName()))) {
                    String path = p.getAttributeValue(null, "full-path");
                    if (path != null && !path.isEmpty()) return path;
                }
            }
        } catch (Exception ex) {
            throw new IOException("container.xml 解析失败");
        } finally {
            in.close();
        }
        return null;
    }

    private void parseOpf(String opfPath, String opfDir) throws IOException {
        ZipEntry e = zip.getEntry(opfPath);
        if (e == null) throw new IOException("OPF 不存在");
        XmlPullParser p = newParser();
        InputStream in = zip.getInputStream(e);
        String coverId = null;
        String spineToc = null;
        List<String> spineIds = new ArrayList<String>();
        try {
            p.setInput(in, null);
            int ev;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String n = local(p.getName());
                    if ("item".equals(n)) {
                        String id = p.getAttributeValue(null, "id");
                        String href = p.getAttributeValue(null, "href");
                        String mt = p.getAttributeValue(null, "media-type");
                        String props = p.getAttributeValue(null, "properties");
                        if (id != null && href != null) {
                            manifest.put(id, new String[]{resolve(opfDir, href), mt == null ? "" : mt,
                                    props == null ? "" : props});
                        }
                    } else if ("spine".equals(n)) {
                        spineToc = p.getAttributeValue(null, "toc");
                    } else if ("itemref".equals(n)) {
                        String idref = p.getAttributeValue(null, "idref");
                        if (idref != null) spineIds.add(idref);
                    } else if ("meta".equals(n)) {
                        String name = p.getAttributeValue(null, "name");
                        String content = p.getAttributeValue(null, "content");
                        if ("cover".equals(name) && content != null) coverId = content;
                    } else if ("title".equals(n)) {
                        String t = safeText(p);
                        if (t != null && !t.trim().isEmpty()) title = t.trim();
                    } else if ("creator".equals(n)) {
                        String a = safeText(p);
                        if (a != null) author = a.trim();
                    }
                }
            }
        } catch (Exception ex) {
            throw new IOException("OPF 解析失败");
        } finally {
            in.close();
        }

        for (String id : spineIds) {
            String[] item = manifest.get(id);
            if (item == null) continue;
            SpineItem si = new SpineItem();
            si.id = id;
            si.href = item[0];
            si.title = null;
            spine.add(si);
        }

        if (coverId != null && manifest.containsKey(coverId)) {
            coverPath = manifest.get(coverId)[0];
        } else {
            for (String[] v : manifest.values()) {
                if (v[2].contains("cover-image")) {
                    coverPath = v[0];
                    break;
                }
            }
        }
        this.spineTocId = spineToc;
    }

    private String spineTocId;

    private void parseToc(String opfDir) {
        String ncxPath = null;
        if (spineTocId != null && manifest.containsKey(spineTocId)) {
            ncxPath = manifest.get(spineTocId)[0];
        }
        if (ncxPath == null) {
            for (String[] v : manifest.values()) {
                if (v[1].contains("dtbncx")) {
                    ncxPath = v[0];
                    break;
                }
            }
        }
        if (ncxPath != null) {
            parseNcx(ncxPath);
        }
        if (tocTitles.isEmpty()) {
            for (String[] v : manifest.values()) {
                if (v[2].contains("nav")) {
                    parseNav(v[0]);
                    break;
                }
            }
        }
        for (SpineItem si : spine) {
            String t = tocTitles.get(si.href);
            si.title = (t != null && !t.isEmpty()) ? t : null;
        }
    }

    private void parseNcx(String path) {
        ZipEntry e = zip.getEntry(path);
        if (e == null) return;
        try {
            InputStream in = zip.getInputStream(e);
            XmlPullParser p = newParser();
            p.setInput(in, null);
            String text = null;
            int ev;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String n = local(p.getName());
                    if ("text".equals(n)) {
                        text = safeText(p);
                    } else if ("content".equals(n)) {
                        String src = p.getAttributeValue(null, "src");
                        if (src != null && text != null) {
                            String key = resolve(dirOf(path), src);
                            if (!tocTitles.containsKey(key)) tocTitles.put(key, text.trim());
                        }
                    }
                }
            }
            in.close();
        } catch (Exception ignored) {
        }
    }

    private void parseNav(String path) {
        ZipEntry e = zip.getEntry(path);
        if (e == null) return;
        try {
            InputStream in = zip.getInputStream(e);
            XmlPullParser p = newParser();
            p.setInput(in, null);
            String href = null;
            StringBuilder sb = new StringBuilder();
            int ev;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "a".equals(local(p.getName()))) {
                    href = p.getAttributeValue(null, "href");
                    sb.setLength(0);
                } else if (ev == XmlPullParser.TEXT && href != null) {
                    sb.append(p.getText());
                } else if (ev == XmlPullParser.END_TAG && "a".equals(local(p.getName())) && href != null) {
                    String key = resolve(dirOf(path), href);
                    String t = sb.toString().trim();
                    if (!t.isEmpty() && !tocTitles.containsKey(key)) tocTitles.put(key, t);
                    href = null;
                }
            }
            in.close();
        } catch (Exception ignored) {
        }
    }

    private void loadWeights() {
        int acc = 0;
        for (SpineItem si : spine) {
            ZipEntry e = zip.getEntry(si.href);
            si.size = (e != null && e.getSize() > 0) ? (int) e.getSize() : 4000;
            si.bytesBefore = acc;
            acc += si.size;
        }
        totalWeight = Math.max(1, acc);
    }

    private static String resolve(String baseDir, String href) {
        String path = href;
        int hash = path.indexOf('#');
        if (hash >= 0) path = path.substring(0, hash);
        try {
            path = URLDecoder.decode(path.replace("+", "%2B"), "UTF-8");
        } catch (Exception ignored) {
        }
        String combined = baseDir.isEmpty() ? path : baseDir + "/" + path;
        Deque<String> stack = new ArrayDeque<String>();
        for (String part : combined.split("/")) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) {
                if (!stack.isEmpty()) stack.removeLast();
            } else {
                stack.addLast(part);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String s : stack) {
            if (sb.length() > 0) sb.append('/');
            sb.append(s);
        }
        return sb.toString();
    }

    private static String safeText(XmlPullParser p) {
        try {
            return p.nextText();
        } catch (Exception e) {
            return null;
        }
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
        return "EPUB";
    }

    @Override
    public File file() {
        return file;
    }

    @Override
    public int chapterCount() {
        return spine.size();
    }

    @Override
    public String chapterTitle(int index) {
        index = Math.max(0, Math.min(index, spine.size() - 1));
        String t = spine.get(index).title;
        return t != null ? t : ("第 " + (index + 1) + " 节");
    }

    @Override
    public Chapter chapter(int index) {
        index = Math.max(0, Math.min(index, chapterCount() - 1));
        if (index == cachedIndex && cached != null) return cached;
        Chapter ch = new Chapter();
        ch.title = chapterTitle(index);
        SpineItem si = spine.get(index);
        ch.weight = si.size;
        ZipEntry e = zip.getEntry(si.href);
        if (e != null) {
            try {
                InputStream in = zip.getInputStream(e);
                parseXhtml(in, dirOf(si.href), ch);
                in.close();
            } catch (Exception ignored) {
            }
        }
        cachedIndex = index;
        cached = ch;
        return ch;
    }

    private void parseXhtml(InputStream in, String baseDir, Chapter ch) throws Exception {
        XmlPullParser p = newParser();
        p.setInput(in, null);

        SpannableStringBuilder buf = new SpannableStringBuilder();
        int bold = 0, italic = 0;
        int boldStart = -1, italicStart = -1;
        int heading = 0;
        boolean skipping = false;
        int skipDepth = 0;
        int ev;

        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String n = local(p.getName()).toLowerCase(Locale.US);
                if (skipping) {
                    skipDepth++;
                    continue;
                }
                if ("script".equals(n) || "style".equals(n) || "head".equals(n)) {
                    skipping = true;
                    skipDepth = 1;
                    continue;
                }
                if ("p".equals(n) || "div".equals(n) || "li".equals(n) || "blockquote".equals(n)) {
                    flush(ch, buf, heading);
                    heading = 0;
                } else if (n.length() == 2 && n.charAt(0) == 'h' && n.charAt(1) >= '1' && n.charAt(1) <= '6') {
                    flush(ch, buf, heading);
                    heading = n.charAt(1) - '0';
                } else if ("br".equals(n)) {
                    buf.append('\n');
                } else if ("img".equals(n)) {
                    flush(ch, buf, heading);
                    String src = p.getAttributeValue(null, "src");
                    if (src != null && !src.startsWith("data:")) {
                        ch.blocks.add(Block.image(resolve(baseDir, src)));
                    }
                } else if ("b".equals(n) || "strong".equals(n)) {
                    bold++;
                    if (bold == 1) boldStart = buf.length();
                } else if ("i".equals(n) || "em".equals(n)) {
                    italic++;
                    if (italic == 1) italicStart = buf.length();
                }
            } else if (ev == XmlPullParser.END_TAG) {
                String n = local(p.getName()).toLowerCase(Locale.US);
                if (skipping) {
                    skipDepth--;
                    if (skipDepth <= 0) {
                        skipping = false;
                        skipDepth = 0;
                    }
                    continue;
                }
                if ("b".equals(n) || "strong".equals(n)) {
                    bold--;
                    if (bold == 0 && boldStart >= 0 && boldStart < buf.length()) {
                        buf.setSpan(new StyleSpan(Typeface.BOLD), boldStart, buf.length(),
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    if (bold <= 0) bold = 0;
                } else if ("i".equals(n) || "em".equals(n)) {
                    italic--;
                    if (italic == 0 && italicStart >= 0 && italicStart < buf.length()) {
                        buf.setSpan(new StyleSpan(Typeface.ITALIC), italicStart, buf.length(),
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    if (italic <= 0) italic = 0;
                } else if ("p".equals(n) || "div".equals(n) || "li".equals(n) || "blockquote".equals(n)
                        || (n.length() == 2 && n.charAt(0) == 'h' && n.charAt(1) >= '1' && n.charAt(1) <= '6')) {
                    flush(ch, buf, heading);
                    heading = 0;
                }
            } else if (ev == XmlPullParser.TEXT) {
                if (skipping) continue;
                String t = p.getText();
                if (t == null) continue;
                t = t.replaceAll("\\s+", " ");
                if (t.isEmpty()) continue;
                if (buf.length() == 0 && t.startsWith(" ")) t = t.substring(1);
                buf.append(t);
            }
        }
        flush(ch, buf, heading);
    }

    private static void flush(Chapter ch, SpannableStringBuilder buf, int heading) {
        if (buf.length() == 0) return;
        String s = buf.toString().trim();
        if (s.isEmpty()) {
            buf.clear();
            return;
        }
        SpannableStringBuilder copy = new SpannableStringBuilder(buf);
        if (heading > 0) {
            ch.blocks.add(Block.heading(copy, heading));
        } else {
            ch.blocks.add(Block.text(copy));
        }
        ch.chars += s.length();
        buf.clearSpans();
        buf.clear();
    }

    @Override
    public Bitmap image(String path, int targetWidth) {
        Bitmap cachedBmp = imageCache.get(path);
        if (cachedBmp != null) return cachedBmp;
        ZipEntry e = zip.getEntry(path);
        if (e == null) return null;
        try {
            InputStream in = zip.getInputStream(e);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(in, null, o);
            in.close();
            int sample = 1;
            while (o.outWidth / (sample * 2) >= targetWidth && sample < 8) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            in = zip.getInputStream(e);
            Bitmap bmp = BitmapFactory.decodeStream(in, null, o);
            in.close();
            if (bmp != null) {
                if (imageCache.size() >= 4) imageCache.clear();
                imageCache.put(path, bmp);
            }
            return bmp;
        } catch (Exception e2) {
            return null;
        }
    }

    @Override
    public int percent(int chapterIndex, int charOffset, int chapterChars) {
        if (totalWeight <= 0) return 0;
        int idx = Math.max(0, Math.min(chapterIndex, spine.size() - 1));
        SpineItem si = spine.get(idx);
        float ratio = chapterChars > 0 ? Math.min(1f, charOffset / (float) chapterChars) : 0f;
        long pos = si.bytesBefore + (long) (si.size * ratio);
        return (int) Math.min(100, pos * 100L / totalWeight);
    }

    @Override
    public void close() {
        try {
            zip.close();
        } catch (Exception ignored) {
        }
        imageCache.clear();
    }
}

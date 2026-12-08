package com.dsh.watchreader;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.StyleSpan;
import android.graphics.Typeface;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Collections;
import java.util.regex.Pattern;
import java.util.regex.Matcher;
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

    // Admission limits bound source-byte equivalents and rule counts; larger sheets parse in full.
    private static final int CSS_CACHE_MAX_ENTRIES = 8;
    private static final int CSS_CACHE_MAX_BYTES = 256 * 1024;
    private static final int CSS_CACHE_MAX_RULES = 2048;
    private static final int CSS_CACHE_SHEET_MAX_BYTES = 64 * 1024;
    private final LinkedHashMap<String, CachedCss> cssCache =
            new LinkedHashMap<String, CachedCss>(8, .75f, true);
    private int cssCacheBytes, cssCacheRules;

    private static final Pattern CSS_COMMENT = Pattern.compile("(?s)/\\*.*?\\*/");
    private static final Pattern CSS_SPACE = Pattern.compile("\\s+");
    private static final Pattern HTML_SPACE = Pattern.compile("[\\t\\n\\r\\f ]+");
    private static final Pattern CSS_SELECTOR = Pattern.compile("(?:[a-zA-Z_][a-zA-Z0-9_-]*|\\*)?(?:[.#][a-zA-Z0-9_-]+)*");
    private static final Pattern CSS_IMPORTANT = Pattern.compile("![\\s]*important[\\s]*$");
    private static final Pattern CSS_WEIGHT = Pattern.compile("normal|bold|bolder|lighter|[1-9]00");
    private static final Pattern CSS_FONT_STYLE = Pattern.compile("normal|italic|oblique");
    private static final Pattern CSS_ALIGN = Pattern.compile("left|right|center|justify|start|end");
    private static final Pattern CSS_LENGTH = Pattern.compile("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:em|rem|px|pt|%)");
    private static final Pattern CSS_ZERO = Pattern.compile("[+-]?0(?:\\.0*)?");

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
            try (InputStream in = zip.getInputStream(e)) {
                parseXhtml(in, dirOf(si.href), ch);
            } catch (Exception ignored) {
            }
        }
        cachedIndex = index;
        cached = ch;
        return ch;
    }

    /** Small DOM: stylesheets can occur after the text they affect. */
    private static class HtmlNode {
        String tag;
        HtmlNode parent;
        Map<String, String> attrs = new HashMap<String, String>();
        List<Object> children = new ArrayList<Object>();
        HtmlNode(String tag, HtmlNode parent) { this.tag = tag; this.parent = parent; }
        String attr(String name) {
            String value = attrs.get(name);
            return value == null ? "" : value;
        }
    }

    private static class Declaration {
        String property, value;
        boolean important;
        Declaration(String property, String value, boolean important) {
            this.property = property; this.value = value; this.important = important;
        }
    }

    private static class CssRule {
        String[] selector;
        int specificity;
        List<Declaration> declarations;
    }

    private static class CachedCss {
        final List<CssRule> rules;
        final int bytes;
        CachedCss(List<CssRule> rules, int bytes) { this.rules = rules; this.bytes = bytes; }
    }

    private List<CssRule> externalCss(String path) throws IOException {
        CachedCss hit = cssCache.get(path);
        if (hit != null) return hit.rules;
        ZipEntry entry = zip.getEntry(path);
        if (entry == null) return Collections.emptyList();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (InputStream in = zip.getInputStream(entry)) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) != -1) bytes.write(buffer, 0, count);
        }
        List<CssRule> rules = new ArrayList<CssRule>();
        parseCss(new String(bytes.toByteArray(), "UTF-8"), rules);
        // Limits affect caching only: never truncate a stylesheet or change cascade order.
        if (bytes.size() <= CSS_CACHE_SHEET_MAX_BYTES && rules.size() <= CSS_CACHE_MAX_RULES) {
            while (!cssCache.isEmpty() && (cssCache.size() >= CSS_CACHE_MAX_ENTRIES
                    || cssCacheBytes + bytes.size() > CSS_CACHE_MAX_BYTES
                    || cssCacheRules + rules.size() > CSS_CACHE_MAX_RULES)) {
                String oldest = cssCache.keySet().iterator().next();
                CachedCss removed = cssCache.remove(oldest);
                cssCacheBytes -= removed.bytes;
                cssCacheRules -= removed.rules.size();
            }
            cssCache.put(path, new CachedCss(rules, bytes.size()));
            cssCacheBytes += bytes.size();
            cssCacheRules += rules.size();
        }
        return rules;
    }

    private static class Winner {
        Declaration declaration;
        int specificity;
        Winner(Declaration declaration, int specificity) {
            this.declaration = declaration; this.specificity = specificity;
        }
    }

    private static final String[] CSS_PROPERTIES = { "font-weight", "font-style", "text-align",
            "text-indent", "margin-left", "margin-right", "margin-top", "margin-bottom" };

    private static boolean inherited(String property) {
        return "font-weight".equals(property) || "font-style".equals(property)
                || "text-align".equals(property) || "text-indent".equals(property);
    }

    private static String initial(String property) {
        if ("font-weight".equals(property)) return "400";
        if ("font-style".equals(property)) return "normal";
        if ("text-align".equals(property)) return "start";
        return "0";
    }

    private void parseXhtml(InputStream in, String baseDir, Chapter ch) throws Exception {
        XmlPullParser p = newParser();
        p.setInput(in, null);
        HtmlNode root = new HtmlNode("", null), current = root;
        int ev;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                HtmlNode node = new HtmlNode(local(p.getName()).toLowerCase(Locale.US), current);
                for (int i = 0; i < p.getAttributeCount(); i++) {
                    node.attrs.put(local(p.getAttributeName(i)).toLowerCase(Locale.US), p.getAttributeValue(i));
                }
                current.children.add(node);
                current = node;
            } else if (ev == XmlPullParser.END_TAG) {
                if (current.parent != null) current = current.parent;
            } else if (ev == XmlPullParser.TEXT || ev == XmlPullParser.CDSECT
                    || ev == XmlPullParser.ENTITY_REF) {
                if (p.getText() != null) current.children.add(p.getText());
            }
        }
        List<CssRule> rules = new ArrayList<CssRule>();
        collectCss(root, baseDir, rules);
        TextBlocks output = new TextBlocks(ch);
        renderNode(root, new HashMap<String, String>(), rules, output, null, 0, baseDir);
        output.flush();
    }

    private void collectCss(HtmlNode node, String baseDir, List<CssRule> rules) throws IOException {
        if ("style".equals(node.tag)) {
            StringBuilder css = new StringBuilder();
            for (Object child : node.children) if (child instanceof String) css.append((String) child);
            parseCss(css.toString(), rules);
        } else if ("link".equals(node.tag)
                && hasWord(node.attr("rel").toLowerCase(Locale.US), "stylesheet")
                && !node.attr("href").isEmpty()) {
            String href = node.attr("href");
            // EPUB assets only: never fetch network stylesheets.
            if (!href.contains(":") && !href.startsWith("//")) {
                rules.addAll(externalCss(resolve(baseDir, href)));
            }
        }
        for (Object child : node.children) {
            if (child instanceof HtmlNode) collectCss((HtmlNode) child, baseDir, rules);
        }
    }

    private static void parseCss(String css, List<CssRule> rules) {
        css = CSS_COMMENT.matcher(css).replaceAll("");
        int pos = 0;
        while (pos < css.length()) {
            while (pos < css.length() && (Character.isWhitespace(css.charAt(pos)) || css.charAt(pos) == '\ufeff')) pos++;
            int open = css.indexOf('{', pos);
            if (open < 0) break;
            int semi = css.indexOf(';', pos);
            if (css.charAt(pos) == '@' && semi >= 0 && semi < open) { pos = semi + 1; continue; }
            int depth = 1, end = open + 1;
            while (end < css.length() && depth > 0) {
                char c = css.charAt(end++);
                if (c == '{') depth++;
                else if (c == '}') depth--;
            }
            if (depth != 0) break;
            String selectors = css.substring(pos, open).trim();
            if (!selectors.startsWith("@")) {
                List<Declaration> declarations = declarations(css.substring(open + 1, end - 1));
                for (String selector : selectors.split(",")) {
                    CssRule rule = selector(selector.trim());
                    if (rule != null) { rule.declarations = declarations; rules.add(rule); }
                }
            }
            pos = end;
        }
    }

    private static CssRule selector(String value) {
        if (value.isEmpty()) return null;
        CssRule rule = new CssRule();
        rule.selector = CSS_SPACE.split(value);
        for (String part : rule.selector) {
            if (!CSS_SELECTOR.matcher(part).matches() || part.isEmpty()) return null;
            int ids = 0, classes = 0;
            for (int i = 0; i < part.length(); i++) {
                if (part.charAt(i) == '#') ids++;
                if (part.charAt(i) == '.') classes++;
            }
            rule.specificity += ids * 10000 + classes * 100
                    + (part.charAt(0) != '.' && part.charAt(0) != '#' && part.charAt(0) != '*' ? 1 : 0);
        }
        return rule;
    }

    private static boolean simpleMatches(String selector, HtmlNode node) {
        int pos = 0;
        while (pos < selector.length() && selector.charAt(pos) != '.' && selector.charAt(pos) != '#') pos++;
        String tag = selector.substring(0, pos);
        if (!tag.isEmpty() && !"*".equals(tag) && !tag.equalsIgnoreCase(node.tag)) return false;
        while (pos < selector.length()) {
            char kind = selector.charAt(pos++);
            int start = pos;
            while (pos < selector.length() && selector.charAt(pos) != '.' && selector.charAt(pos) != '#') pos++;
            String name = selector.substring(start, pos);
            if (kind == '#') {
                if (!name.equals(node.attr("id"))) return false;
            } else {
                if (!hasWord(node.attr("class"), name)) return false;
            }
        }
        return true;
    }

    // Exactly Java's default \\s token boundaries, without allocating a split array per match.
    private static boolean cssWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\u000b';
    }

    private static boolean hasWord(String words, String value) {
        if (value.isEmpty()) return words.isEmpty();
        int pos = 0;
        while ((pos = words.indexOf(value, pos)) >= 0) {
            int end = pos + value.length();
            if ((pos == 0 || cssWhitespace(words.charAt(pos - 1)))
                    && (end == words.length() || cssWhitespace(words.charAt(end)))) return true;
            pos = end;
        }
        return false;
    }

    private static boolean matches(CssRule rule, HtmlNode node) {
        int i = rule.selector.length - 1;
        if (!simpleMatches(rule.selector[i--], node)) return false;
        node = node.parent;
        while (i >= 0) {
            while (node != null && !simpleMatches(rule.selector[i], node)) node = node.parent;
            if (node == null) return false;
            i--;
            node = node.parent;
        }
        return true;
    }

    private static List<Declaration> declarations(String text) {
        if (text.isEmpty()) return Collections.emptyList();
        List<Declaration> result = new ArrayList<Declaration>();
        text = CSS_COMMENT.matcher(text).replaceAll("");
        for (String entry : text.split(";")) {
            int colon = entry.indexOf(':');
            if (colon < 0) continue;
            String property = entry.substring(0, colon).trim().toLowerCase(Locale.US);
            String value = entry.substring(colon + 1).trim().toLowerCase(Locale.US);
            Matcher importantSuffix = CSS_IMPORTANT.matcher(value);
            boolean important = importantSuffix.find();
            if (important) value = value.substring(0, importantSuffix.start()).trim();
            if ("margin".equals(property)) {
                String[] parts = CSS_SPACE.split(value);
                if (parts.length < 1 || parts.length > 4) continue;
                boolean valid = true;
                for (String part : parts) if (!validValue("margin-top", part)) valid = false;
                if (!valid) continue;
                String top = parts[0], right = parts.length > 1 ? parts[1] : top;
                String bottom = parts.length > 2 ? parts[2] : top;
                String left = parts.length > 3 ? parts[3] : right;
                result.add(new Declaration("margin-top", top, important));
                result.add(new Declaration("margin-right", right, important));
                result.add(new Declaration("margin-bottom", bottom, important));
                result.add(new Declaration("margin-left", left, important));
            } else {
                for (String supported : CSS_PROPERTIES) {
                    if (supported.equals(property) && validValue(property, value)) {
                        result.add(new Declaration(property, value, important));
                        break;
                    }
                }
            }
        }
        return result;
    }

    private static boolean validValue(String property, String value) {
        if ("inherit".equals(value) || "initial".equals(value) || "unset".equals(value)) return true;
        if ("font-weight".equals(property)) return CSS_WEIGHT.matcher(value).matches();
        if ("font-style".equals(property)) return CSS_FONT_STYLE.matcher(value).matches();
        if ("text-align".equals(property)) return CSS_ALIGN.matcher(value).matches();
        return CSS_LENGTH.matcher(value).matches() || CSS_ZERO.matcher(value).matches();
    }

    private static void offer(Map<String, Winner> winners, Declaration declaration, int specificity) {
        Winner old = winners.get(declaration.property);
        if (old == null || (declaration.important && !old.declaration.important)
                || (declaration.important == old.declaration.important && specificity >= old.specificity)) {
            winners.put(declaration.property, new Winner(declaration, specificity));
        }
    }

    private static Map<String, String> computed(HtmlNode node, Map<String, String> parent, List<CssRule> rules) {
        Map<String, Winner> winners = new HashMap<String, Winner>();
        // Semantic HTML defaults are weaker than all author rules.
        if ("b".equals(node.tag) || "strong".equals(node.tag) || headingLevel(node.tag) > 0)
            offer(winners, new Declaration("font-weight", "bold", false), -1);
        if ("i".equals(node.tag) || "em".equals(node.tag))
            offer(winners, new Declaration("font-style", "italic", false), -1);
        for (CssRule rule : rules) if (matches(rule, node)) {
            for (Declaration declaration : rule.declarations) offer(winners, declaration, rule.specificity);
        }
        for (Declaration declaration : declarations(node.attr("style"))) offer(winners, declaration, 1000000);
        Map<String, String> style = new HashMap<String, String>();
        for (String property : CSS_PROPERTIES) {
            String ancestor = parent.containsKey(property) ? parent.get(property) : initial(property);
            Winner winner = winners.get(property);
            String value = winner == null ? (inherited(property) ? ancestor : initial(property)) : winner.declaration.value;
            // Missing paragraph hints preserve ReaderView's user defaults. Explicit initial still resets them.
            if (winner == null && ("text-align".equals(property) || "text-indent".equals(property)))
                value = parent.get(property);
            if ("inherit".equals(value) || ("unset".equals(value) && inherited(property))) value = ancestor;
            if ("initial".equals(value) || "unset".equals(value)) value = initial(property);
            if ("font-weight".equals(property)) {
                if (value == null) value = "400";
                int weight = ancestor == null ? 400 : Integer.parseInt(ancestor);
                if ("normal".equals(value)) value = "400";
                else if ("bold".equals(value)) value = "700";
                else if ("bolder".equals(value)) value = weight < 350 ? "400" : weight < 550 ? "700" : "900";
                else if ("lighter".equals(value)) value = weight < 550 ? "100" : weight < 750 ? "400" : "700";
            }
            style.put(property, value);
        }
        return style;
    }

    private static int headingLevel(String tag) {
        return tag.length() == 2 && tag.charAt(0) == 'h' && tag.charAt(1) >= '1' && tag.charAt(1) <= '6'
                ? tag.charAt(1) - '0' : 0;
    }

    private static boolean blockTag(String tag) {
        return headingLevel(tag) > 0 || (" body p div li blockquote section article header footer main aside nav "
                + "ul ol dl dt dd pre figure figcaption table tr td th address ").contains(" " + tag + " ");
    }

    /** StyleSpan normally ORs with the base font; an exact span also permits normal inside bold headings. */
    private static class ComputedStyleSpan extends StyleSpan {
        private final int style;
        ComputedStyleSpan(int style) { super(style); this.style = style; }
        private void apply(TextPaint paint) {
            paint.setTypeface(Typeface.create(paint.getTypeface(), style));
            paint.setFakeBoldText(false);
            paint.setTextSkewX(0);
        }
        @Override public void updateDrawState(TextPaint paint) { apply(paint); }
        @Override public void updateMeasureState(TextPaint paint) { apply(paint); }
    }

    private static void applyBlockStyle(Block block, Map<String, String> style) {
        block.alignment = style.get("text-align");
        block.center = "center".equals(block.alignment);
        block.textIndent = style.get("text-indent");
        block.marginLeft = style.get("margin-left");
        block.marginRight = style.get("margin-right");
        block.marginTop = style.get("margin-top");
        block.marginBottom = style.get("margin-bottom");
    }

    private static class TextBlocks {
        Chapter chapter;
        SpannableStringBuilder buffer = new SpannableStringBuilder();
        Map<String, String> blockStyle;
        int heading;
        TextBlocks(Chapter chapter) { this.chapter = chapter; }
        void append(String text, Map<String, String> style, Map<String, String> owner, int level) {
            if (text.isEmpty()) return;
            if (buffer.length() == 0) { blockStyle = owner == null ? style : owner; heading = level; }
            int start = buffer.length();
            buffer.append(text); // CSS indentation never inserts characters into the searchable text.
            int font = (Integer.parseInt(style.get("font-weight")) >= 600 ? Typeface.BOLD : Typeface.NORMAL)
                    | (!"normal".equals(style.get("font-style")) ? Typeface.ITALIC : Typeface.NORMAL);
            buffer.setSpan(new ComputedStyleSpan(font), start, buffer.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        void flush() {
            if (buffer.length() > 0 && !buffer.toString().trim().isEmpty()) {
                SpannableStringBuilder copy = new SpannableStringBuilder(buffer);
                Block block = heading > 0 ? Block.heading(copy, heading) : Block.text(copy);
                applyBlockStyle(block, blockStyle);
                chapter.blocks.add(block);
                chapter.chars += copy.length();
            }
            buffer.clear();
            buffer.clearSpans();
        }
    }

    private void renderNode(HtmlNode node, Map<String, String> parent, List<CssRule> rules,
                            TextBlocks output, Map<String, String> owner, int heading, String baseDir) {
        String tag = node.tag;
        if ("head".equals(tag) || "style".equals(tag) || "script".equals(tag)
                || "title".equals(tag) || "link".equals(tag) || "meta".equals(tag)) return;
        Map<String, String> style = computed(node, parent, rules);
        boolean block = blockTag(tag);
        if (block) { output.flush(); owner = style; heading = headingLevel(tag); }
        if ("br".equals(tag)) output.append("\n", style, owner, heading);
        else if ("img".equals(tag) || "hr".equals(tag)) {
            output.flush();
            if ("hr".equals(tag)) {
                Block line = Block.hr(); applyBlockStyle(line, style); output.chapter.blocks.add(line);
            } else {
                String src = node.attr("src");
                if (!src.isEmpty() && !src.contains(":") && !src.startsWith("//")) {
                    Block image = Block.image(resolve(baseDir, src));
                    applyBlockStyle(image, style); output.chapter.blocks.add(image);
                }
            }
        } else {
            for (Object child : node.children) {
                if (child instanceof String) {
                    String text = HTML_SPACE.matcher((String) child).replaceAll(" ");
                    if (text.startsWith(" ") && (output.buffer.length() == 0
                            || output.buffer.charAt(output.buffer.length() - 1) == ' '
                            || output.buffer.charAt(output.buffer.length() - 1) == '\n')) text = text.substring(1);
                    output.append(text, style, owner, heading);
                } else renderNode((HtmlNode) child, style, rules, output, owner, heading, baseDir);
            }
        }
        if (block) output.flush();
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
        cssCache.clear();
        cssCacheBytes = 0;
        cssCacheRules = 0;
    }
}

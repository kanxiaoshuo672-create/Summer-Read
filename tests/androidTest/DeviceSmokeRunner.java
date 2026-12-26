package com.dsh.watchreader;

import com.dsh.watchreader.epub.EpubBook;
import com.dsh.watchreader.epub.EpubFootnote;
import com.dsh.watchreader.epub.EpubLinkKind;
import com.dsh.watchreader.epub.EpubLinkSpan;
import com.dsh.watchreader.engine.ReaderChapterLayout;
import com.dsh.watchreader.reading.BookSearch;
import com.dsh.watchreader.reading.TxtBook;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.text.Layout;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.BackgroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.ReplacementSpan;
import android.text.style.StyleSpan;
import android.text.style.SubscriptSpan;
import android.text.style.SuperscriptSpan;
import android.text.style.UnderlineSpan;
import android.util.Log;

import com.dsh.srbt.model.BtConstants;
import com.dsh.srbt.BtEngine;
import com.dsh.srbt.model.BtPermissions;
import com.dsh.srbt.model.BtUtil;
import com.dsh.srbt.transfer.FileTransferManager;
import com.dsh.srbt.model.TaskDirection;
import com.dsh.srbt.model.TaskState;
import com.dsh.srbt.transfer.TaskStore;
import com.dsh.srbt.model.TransferTask;
import com.dsh.watchreader.bt.WatchPublish;
import com.dsh.watchreader.data.BookFiles;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import kotlin.Unit;
import kotlin.jvm.functions.Function0;

/**
 * Framework-only device smoke test (no external test runner dependency).
 *
 * Run with:
 *   adb shell am instrument -w \
 *     com.dsh.watchreader.test/com.dsh.watchreader.DeviceSmokeRunner
 *
 * It checks storage, SharedPreferences round-trip, packaged transfer assets,
 * TXT/EPUB open+chapter+image decode on the real Android runtime. It does not
 * drive UI, does not touch the user's books, and must be reported as unexecuted
 * when no watch is connected.
 */
public final class DeviceSmokeRunner extends Instrumentation {
    private static final String TAG = "SR/DeviceSmoke";

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override
    public void onStart() {
        Bundle results = new Bundle();
        StringBuilder report = new StringBuilder();
        int failures = 0;
        try {
            Context context = getTargetContext();
            failures += check(context != null, "target context exists", report);
            failures += check(Build.VERSION.SDK_INT >= 30, "minSdk contract", report);

            File probe = new File(context.getCacheDir(), "device-smoke.tmp");
            byte[] payload = "summer-read-smoke".getBytes("UTF-8");
            try (FileOutputStream output = new FileOutputStream(probe)) {
                output.write(payload);
            }
            failures += check(probe.isFile() && probe.length() == payload.length, "cache file round-trip", report);
            failures += check(probe.delete() || !probe.exists(), "cache file cleanup", report);

            SharedPreferences preferences = context.getSharedPreferences(
                    "device_smoke", Context.MODE_PRIVATE);
            failures += check(preferences.edit().putString("probe", "ok").commit(), "preferences commit", report);
            failures += check("ok".equals(preferences.getString("probe", null)), "preferences read", report);
            preferences.edit().remove("probe").commit();

            try (InputStream input = context.getAssets().open("transfer.html")) {
                failures += check(input.read() >= 0, "transfer asset readable", report);
            }

            failures += smokeTxt(context, report);
            failures += smokeTxtEncodings(context, report);
            failures += smokeEpub(context, report);
            failures += smokeEpubStyles(context, report);
            failures += smokeEpubRichContent(context, report);
            failures += smokeEpubChineseTypography(context, report);
            failures += smokeEpubLimits(context, report);
            failures += smokeBluetooth(context, report);
        } catch (Throwable error) {
            failures++;
            report.append("FAIL exception ").append(error.getClass().getSimpleName()).append('\n');
            Log.e(TAG, "device smoke failed", error);
        }
        report.append("RESULT ").append(failures == 0 ? "PASS" : "FAIL");
        results.putString("stream", report.toString());
        results.putInt("failures", failures);
        finish(failures == 0 ? Activity.RESULT_OK : 1, results);
    }

    private static int smokeTxt(Context context, StringBuilder report) throws Exception {
        File file = new File(context.getCacheDir(), "smoke.txt");
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write("第一章 开始\n这是正文。\n第二章 继续\n更多正文。\n".getBytes("UTF-8"));
        }
        int failures = 0;
        TxtBook book = new TxtBook(file);
        try {
            failures += check(book.chapterCount() >= 1, "txt chapter count", report);
            failures += check(book.chapter(0).blocks.size() > 0, "txt chapter blocks", report);
            failures += check(book.charCount() > 0, "txt char count", report);
        } finally {
            book.close();
        }
        failures += check(file.delete() || !file.exists(), "txt cleanup", report);
        return failures;
    }

    private static int smokeTxtEncodings(Context context, StringBuilder report) throws Exception {
        int failures = 0;
        String body = "第一章\n中文正文，编码测试。\n第二章\n结束。\n";
        File file = new File(context.getCacheDir(), "smoke-gb18030.txt");
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(body.getBytes("GB18030"));
        }
        TxtBook book = new TxtBook(file);
        try {
            failures += check(book.chapterCount() >= 2, "gb18030 chapters", report);
            String text = book.chapter(0).blocks.get(0).text.toString();
            failures += check(text.contains("第一章"), "gb18030 decode", report);
            failures += check(book.percent(0, 0, 1) <= book.percent(1, 0, 1), "progress monotonic", report);
        } finally {
            book.close();
        }
        failures += check(file.delete() || !file.exists(), "gb18030 cleanup", report);
        return failures;
    }

    private static int smokeEpubStyles(Context context, StringBuilder report) throws Exception {
        File file = new File(context.getCacheDir(), "smoke-style.epub");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml",
                ("<container><rootfiles><rootfile full-path=\"OPS/book.opf\" " +
                        "media-type=\"application/oebps-package+xml\"/></rootfiles></container>").getBytes("UTF-8"));
        entries.put("OPS/book.opf",
                ("<package><manifest><item id=\"c\" href=\"c.xhtml\" " +
                        "media-type=\"application/xhtml+xml\"/></manifest>" +
                        "<spine><itemref idref=\"c\"/></spine></package>").getBytes("UTF-8"));
        entries.put("OPS/c.xhtml",
                ("<html><head><style>" +
                        "p { font-size: 1.4em; line-height: 1.8; text-decoration: underline; }" +
                        ".hidden { display: none; }" +
                        "</style></head><body>" +
                        "<p class=\"one\">Styled</p><p class=\"hidden\">Hidden</p>" +
                        "<h1>Heading</h1></body></html>").getBytes("UTF-8"));
        writeZip(file, entries);
        int failures = 0;
        EpubBook book = new EpubBook(file);
        try {
            Chapter chapter = book.chapter(0);
            failures += check(chapter.error == null, "styled chapter no error", report);
            Block styled = null;
            boolean hidden = false;
            boolean heading = false;
            for (Block block : chapter.blocks) {
                String text = block.text == null ? "" : block.text.toString();
                if (text.equals("Styled")) styled = block;
                if (text.contains("Hidden")) hidden = true;
                if (block.type == Block.HEADING && text.equals("Heading")) heading = true;
            }
            failures += check(styled != null, "styled block parsed", report);
            if (styled != null) {
                failures += check("1.4em".equals(styled.fontSize), "font-size applied", report);
                failures += check("1.8".equals(styled.lineHeight), "line-height applied", report);
                failures += check(styled.underline, "text-decoration applied", report);
            }
            failures += check(!hidden, "display:none removed", report);
            failures += check(heading, "heading preserved", report);
        } finally {
            book.close();
        }
        failures += check(file.delete() || !file.exists(), "style cleanup", report);
        return failures;
    }

    private static int smokeEpubRichContent(Context context, StringBuilder report) throws Exception {
        File file = new File(context.getCacheDir(), "smoke-rich.epub");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml",
                ("<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>")
                        .getBytes("UTF-8"));
        entries.put("OPS/book.opf",
                ("<package><manifest>" +
                        "<item id=\"ch1\" href=\"ch1.xhtml\" media-type=\"application/xhtml+xml\"/>" +
                        "<item id=\"ch2\" href=\"ch2.xhtml\" media-type=\"application/xhtml+xml\"/>" +
                        "</manifest><spine><itemref idref=\"ch1\"/><itemref idref=\"ch2\"/>" +
                        "</spine></package>").getBytes("UTF-8"));
        entries.put("OPS/ch1.xhtml",
                ("<html><head><style>" +
                        "p { font-family: \"missing\", sans-serif; letter-spacing: 0.05em; white-space: pre-wrap; }" +
                        "</style></head><body>" +
                        "<p>正文 <a href=\"#target\">锚点</a> " +
                        "<a href=\"#fn1\" epub:type=\"noteref\">[1]</a> " +
                        "<a href=\"ch2.xhtml#target\">下一章</a> " +
                        "<a href=\"https://example.com/page\">外部</a> " +
                        "<a href=\"file:///sdcard/secret.txt\">本地</a></p>" +
                        "<p id=\"target\">目标段落</p>" +
                        "<ul><li>第一项</li><li><ul><li>嵌套项</li></ul></li></ul>" +
                        "<table><tr><th>列A</th><th>列B</th></tr>" +
                        "<tr><td>值1</td><td>值2</td></tr></table>" +
                        "<svg viewBox=\"0 0 10 10\"><rect x=\"1\" y=\"1\" width=\"8\" height=\"8\" fill=\"red\"/></svg>" +
                        "<aside id=\"fn1\" epub:type=\"footnote\"><p>脚注内容</p></aside>" +
                        "<p>结尾</p></body></html>").getBytes("UTF-8"));
        entries.put("OPS/ch2.xhtml",
                "<html><body><h1 id=\"target\">第二章</h1></body></html>".getBytes("UTF-8"));
        entries.put("OPS/icon.svg",
                "<svg viewBox=\"0 0 10 10\"><circle cx=\"5\" cy=\"5\" r=\"4\" fill=\"blue\"/></svg>"
                        .getBytes("UTF-8"));
        entries.put("OPS/broken.svg", "<svg><path d=\"M0 0".getBytes("UTF-8"));
        entries.put("OPS/huge.svg", new byte[600 * 1024]);
        writeZip(file, entries);
        int failures = 0;
        EpubBook book = new EpubBook(file);
        try {
            Chapter chapter = book.chapter(0);
            failures += check(chapter.error == null, "rich chapter no error", report);
            int table = 0;
            int listItems = 0;
            int nestedItems = 0;
            int inlineSvg = 0;
            boolean footnoteInBody = false;
            for (Block block : chapter.blocks) {
                if (block.type == Block.TABLE) table++;
                if (block.inlineSvg != null) inlineSvg++;
                if (block.listMarker != null) {
                    listItems++;
                    if (block.listDepth >= 2) nestedItems++;
                }
                if (block.text != null && block.text.toString().contains("脚注内容")) {
                    footnoteInBody = true;
                }
            }
            failures += check(table == 1, "epub table block", report);
            failures += check(listItems >= 2 && nestedItems >= 1, "epub nested list markers", report);
            failures += check(inlineSvg == 1, "epub inline svg block", report);
            failures += check(!footnoteInBody, "epub footnote excluded from body", report);
            EpubFootnote footnote = chapter.footnotes.get("fn1");
            failures += check(footnote != null && footnote.getContent().contains("脚注内容"),
                    "epub footnote target collected", report);

            int same = 0;
            int cross = 0;
            int external = 0;
            int unsupported = 0;
            int footnotes = 0;
            boolean validRanges = true;
            for (EpubLinkSpan link : chapter.links) {
                EpubLinkKind kind = link.getKind();
                if (kind == EpubLinkKind.SAME_CHAPTER) same++;
                else if (kind == EpubLinkKind.INTERNAL) cross++;
                else if (kind == EpubLinkKind.EXTERNAL) external++;
                else if (kind == EpubLinkKind.UNSUPPORTED) unsupported++;
                else if (kind == EpubLinkKind.FOOTNOTE) footnotes++;
                if (link.getStart() < 0 || link.getEnd() <= link.getStart() || link.getEnd() > chapter.chars) {
                    validRanges = false;
                }
            }
            failures += check(same == 1 && footnotes == 1 && cross == 1,
                    "epub same/cross/footnote links classified", report);
            failures += check(external == 1 && unsupported == 1,
                    "epub external and unsafe links classified", report);
            failures += check(validRanges, "epub link ranges valid", report);
            failures += check(book.chapter(1).error == null, "epub second chapter readable", report);
            failures += check(book.image("OPS/icon.svg", 32) != null, "epub external svg decodes", report);
            failures += check(book.image("OPS/broken.svg", 32) == null, "epub malformed svg degrades", report);
            failures += check(book.image("OPS/huge.svg", 32) == null, "epub oversized svg rejected", report);
        } finally {
            book.close();
        }
        failures += check(file.delete() || !file.exists(), "rich epub cleanup", report);
        return failures;
    }


    /**
     * Real Android TextLine/StaticLayout/ReplacementSpan/Canvas coverage for the shared
     * Chinese punctuation path in EPUB paragraphs, headings, tables and degraded tables.
     * It does not compare rendered pixels; it verifies display text, span structure,
     * widths/heights, search offsets, link hit ranges and that drawing executes.
     */
    private static int smokeEpubChineseTypography(Context context, StringBuilder report) throws Exception {
        File file = new File(context.getCacheDir(), "smoke-chinese.epub");
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("META-INF/container.xml",
                "<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>"
                        .getBytes("UTF-8"));
        entries.put("OPS/book.opf",
                ("<package><manifest><item id=\"c\" href=\"c.xhtml\" " +
                        "media-type=\"application/xhtml+xml\"/></manifest>" +
                        "<spine><itemref idref=\"c\"/></spine></package>").getBytes("UTF-8"));
        StringBuilder body = new StringBuilder();
        body.append("<html><head><style>")
                .append("p.cn { text-indent: 3em; line-height: 1.8; letter-spacing: 0.05em; ")
                .append("word-spacing: 2px; font-size: 1.2em; font-family: \"Missing Font\", serif; ")
                .append("text-align: justify; white-space: pre-wrap; padding-left: 1em; ")
                .append("padding-right: 0.5em; padding-top: 0.2em; padding-bottom: 0.3em; }")
                .append("p.center { text-align: center; } p.right { text-align: right; }")
                .append("</style></head><body>")
                .append("<h1>中文标题，标点！</h1>")
                .append("<p class=\"cn\">正文，中文标点！？还有……“引号”《书名》。</p>")
                .append("<p>混排 Hello 世界，2026 年！</p>")
                .append("<p><b>粗体，中文</b><i>斜体！</i><u>下划线。</u> H<sub>2</sub>O 和 x<sup>2</sup>。</p>")
                .append("<p>前文<a href=\"#target\">链接，文字</a>后文。</p>")
                .append("<p id=\"target\">目标，锚点。</p>")
                .append("<p class=\"center\">居中，中文。</p>")
                .append("<p class=\"right\">右对齐，中文。</p>")
                .append("<table><tr><th>表头，中文！</th><th>第二列。</th></tr>")
                .append("<tr><td>内容，A！</td><td>B；中文。</td></tr></table>")
                .append("<table><tr>");
        String[] wideCells = {"列一，", "列二！", "列三。", "列四、", "列五；", "列六：", "列七？", "列八，"};
        for (String cell : wideCells) body.append("<td>").append(cell).append("</td>");
        body.append("</tr></table></body></html>");
        entries.put("OPS/c.xhtml", body.toString().getBytes("UTF-8"));
        writeZip(file, entries);

        int failures = 0;
        EpubBook book = new EpubBook(file);
        try {
            Chapter chapter = book.chapter(0);
            failures += check(chapter.error == null, "chinese epub parses", report);
            failures += check(chapter.blocks.size() >= 10, "chinese epub block count", report);
            int originalChars = chapter.chars;

            int targetOffset = -1;
            int offset = 0;
            for (Block block : chapter.blocks) {
                if (block.text == null) continue;
                if (targetOffset < 0 && (block.type == Block.TEXT || block.type == Block.HEADING)) {
                    int local = block.text.toString().indexOf("！？");
                    if (local >= 0) targetOffset = offset + local;
                }
                offset += block.text.length();
            }
            failures += check(targetOffset >= 0, "search target offset exists", report);
            List<BookSearch.Result> hits = BookSearch.search(book, "！？", null);
            boolean searchOffsetMatched = false;
            for (BookSearch.Result hit : hits) {
                if (hit.offset == targetOffset && hit.length == 2) searchOffsetMatched = true;
            }
            failures += check(searchOffsetMatched, "search keeps UTF-16 offset after parsing", report);

            TextPaint bodyPaint = new TextPaint();
            bodyPaint.setAntiAlias(true);
            bodyPaint.setSubpixelText(true);
            bodyPaint.setTextSize(18f);
            bodyPaint.setColor(Color.BLACK);
            TextPaint[] headings = new TextPaint[7];
            for (int i = 0; i < headings.length; i++) {
                TextPaint heading = new TextPaint(bodyPaint);
                heading.setTextSize(18f + i);
                heading.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                headings[i] = heading;
            }
            int highlight = 0xFF336699;
            Function0<Unit> cancelled = new Function0<Unit>() {
                @Override
                public Unit invoke() {
                    return Unit.INSTANCE;
                }
            };
            ReaderChapterLayout layout = new ReaderChapterLayout(
                    1f, highlight, book, chapter, 0, 320, 480, bodyPaint, headings,
                    100, true, targetOffset, 2, cancelled);
            failures += check(layout.totalHeight > 0, "chinese epub layout height", report);
            failures += check(chapter.chars == originalChars, "layout does not change chapter chars", report);
            failures += check(layout.getChapterChars() == originalChars, "layout keeps chapter chars", report);

            Block heading = null;
            Block styled = null;
            Block mixed = null;
            Block inline = null;
            Block linkBlock = null;
            Block centered = null;
            Block right = null;
            List<Block> tableBlocks = new ArrayList<>();
            for (Block block : layout.blocks) {
                String value = block.text == null ? "" : block.text.toString();
                if (block.type == Block.HEADING && value.contains("中文标题")) heading = block;
                if (value.startsWith("正文，中文标点")) styled = block;
                if (value.startsWith("混排")) mixed = block;
                if (value.startsWith("粗体")) inline = block;
                if (value.startsWith("前文")) linkBlock = block;
                if (value.startsWith("居中")) centered = block;
                if (value.startsWith("右对齐")) right = block;
                if (block.type == Block.TABLE) tableBlocks.add(block);
            }
            failures += check(heading != null && heading.layout != null
                    && hasReplacement(heading.layout.getText()),
                    "chinese heading uses shared typography", report);
            failures += check(styled != null && styled.layout != null
                    && hasReplacement(styled.layout.getText()),
                    "chinese body uses shared typography", report);
            failures += check(mixed != null && mixed.layout != null
                    && hasReplacement(mixed.layout.getText()),
                    "mixed Chinese English uses shared typography", report);
            failures += check(inline != null && inline.layout != null
                    && hasReplacement(inline.layout.getText()),
                    "inline styled punctuation uses shared typography", report);
            failures += check(styled != null && "3em".equals(styled.textIndent)
                    && "1.8".equals(styled.lineHeight) && "0.05em".equals(styled.letterSpacing)
                    && "2px".equals(styled.wordSpacing) && "1.2em".equals(styled.fontSize)
                    && "pre-wrap".equals(styled.whiteSpace) && "1em".equals(styled.paddingLeft)
                    && "0.5em".equals(styled.paddingRight) && "0.2em".equals(styled.paddingTop)
                    && "0.3em".equals(styled.paddingBottom)
                    && styled.fontFamily != null && styled.fontFamily.contains("missing"),
                    "chinese CSS properties survive parsing", report);
            failures += check(styled != null && styled.drawLeft == 18,
                    "css padding-left is applied once", report);
            failures += check(styled != null && leadingMargin(styled.layout.getText()) == 54,
                    "explicit CSS text-indent is not doubled with reader default", report);
            failures += check(mixed != null && leadingMargin(mixed.layout.getText()) == 36,
                    "missing CSS text-indent falls back to reader default", report);
            failures += check(centered != null && centered.layout.getAlignment() == Layout.Alignment.ALIGN_CENTER,
                    "css center alignment survives", report);
            failures += check(right != null && right.layout.getAlignment() == Layout.Alignment.ALIGN_OPPOSITE,
                    "css right alignment survives", report);
            failures += check(styled != null
                    && hasBackgroundText(styled.layout.getText(), highlight, "！？", 0),
                    "search highlight survives punctuation grouping", report);

            int[] styleCounts = new int[8];
            for (Block block : layout.blocks) {
                if (block.layout != null) countStyles(block.layout.getText(), styleCounts, 0);
            }
            failures += check(styleCounts[0] > 0 && styleCounts[1] > 0 && styleCounts[2] > 0
                    && styleCounts[3] > 0 && styleCounts[4] > 0 && styleCounts[5] > 0
                    && styleCounts[6] > 0,
                    "font weight, italic, underline, size, sub/sup and highlight spans survive", report);

            List<?> links = (List<?>) readMember(chapter, "links");
            int linkStart = -1;
            int linkEnd = -1;
            boolean linkValuesValid = true;
            for (Object link : links) {
                int start = ((Number) invoke(link, "getStart")).intValue();
                int end = ((Number) invoke(link, "getEnd")).intValue();
                if (start < 0 || end <= start || end > chapter.chars) linkValuesValid = false;
                if (linkStart < 0 && "#target".equals(invoke(link, "getHref"))) {
                    linkStart = start;
                    linkEnd = end;
                }
            }
            failures += check(linkValuesValid, "epub link ranges stay inside chapter chars", report);
            failures += check(linkStart >= 0 && linkEnd > linkStart, "epub same-chapter link kept", report);

            if (linkStart >= 0 && linkBlock != null && linkBlock.layout != null) {
                int linkIndex = -1;
                for (int i = 0; i < layout.blocks.size(); i++) {
                    if (layout.blocks.get(i) == linkBlock) {
                        linkIndex = i;
                        break;
                    }
                }
                if (linkIndex >= 0) {
                    int base = layout.blockOffset(linkIndex);
                    int local = linkStart - base;
                    StaticLayout linkLayout = linkBlock.layout;
                    if (local >= 0 && local < linkLayout.getText().length()) {
                        int line = linkLayout.getLineForOffset(local);
                        float x = linkBlock.drawLeft + linkLayout.getPrimaryHorizontal(local) + 2f;
                        float y = layout.top(linkIndex) + linkLayout.getLineTop(line) + 2f;
                        Object hit = invoke(layout, "linkAt", x, y);
                        failures += check(hit != null, "epub link hit range maps back to parsed link", report);
                    } else {
                        failures += check(false, "epub link local offset in range", report);
                    }
                } else {
                    failures += check(false, "epub link block found", report);
                }
            }

            failures += check(tableBlocks.size() == 2, "chinese epub table count", report);
            Block normalTable = null;
            Block wideTable = null;
            for (Block block : tableBlocks) {
                Object tableLayout = readMember(block, "tableLayout");
                boolean degraded = Boolean.TRUE.equals(invoke(tableLayout, "getDegraded"));
                if (degraded) wideTable = block; else normalTable = block;
            }
            failures += check(normalTable != null && wideTable != null, "normal and degraded table layouts built", report);

            String normalPlain = "表头，中文！\n第二列。\n内容，A！\nB；中文。";
            String widePlain = String.join("\n", wideCells);
            failures += check(normalTable != null && normalPlain.equals(normalTable.text.toString()),
                    "normal table plain text unchanged", report);
            failures += check(wideTable != null && widePlain.equals(wideTable.text.toString()),
                    "degraded table plain text unchanged", report);

            List<String> normalCells = Arrays.asList("表头，中文！", "第二列。", "内容，A！", "B；中文。");
            if (normalTable != null) {
                Object tableLayout = readMember(normalTable, "tableLayout");
                List<?> cells = (List<?>) readMember(tableLayout, "cells");
                failures += check(cells.size() == normalCells.size(), "normal table cell count", report);
                for (int i = 0; i < cells.size(); i++) {
                    Object cell = cells.get(i);
                    StaticLayout cellLayout = (StaticLayout) readMember(cell, "layout");
                    boolean header = Boolean.TRUE.equals(invoke(cell, "getHeader"));
                    if (i < normalCells.size()) {
                        failures += check(normalCells.get(i).equals(cellLayout.getText().toString()),
                                "normal table cell text unchanged: " + i, report);
                    }
                    failures += check(hasReplacement(cellLayout.getText()),
                            "normal table cell uses shared typography: " + i, report);
                    failures += check(header == (i < 2), "table header flag preserved: " + i, report);
                    if (header) {
                        failures += check(cellLayout.getPaint().isFakeBoldText(),
                                "table header stays bold: " + i, report);
                    }
                    int cellWidth = ((Number) readMember(cell, "width")).intValue();
                    int padX = ((Number) readMember(cell, "paddingX")).intValue();
                    failures += check(cellLayout.getWidth() == cellWidth - padX * 2,
                            "table cell layout uses cell text width: " + i, report);
                    int cellHeight = ((Number) readMember(cell, "height")).intValue();
                    int padY = ((Number) readMember(cell, "paddingY")).intValue();
                    failures += check(cellHeight >= cellLayout.getHeight() + padY * 2,
                            "table cell height preserved: " + i, report);
                }
                failures += check(((Number) readMember(tableLayout, "height")).intValue() > 0,
                        "normal table layout height", report);
            }
            if (wideTable != null) {
                Object tableLayout = readMember(wideTable, "tableLayout");
                List<?> cells = (List<?>) readMember(tableLayout, "cells");
                failures += check(cells.size() == 1, "degraded table has one row cell", report);
                if (!cells.isEmpty()) {
                    Object cell = cells.get(0);
                    StaticLayout cellLayout = (StaticLayout) readMember(cell, "layout");
                    String expected = String.join(" ｜ ", wideCells);
                    failures += check(expected.equals(cellLayout.getText().toString()),
                            "degraded table row text unchanged", report);
                    failures += check(hasReplacement(cellLayout.getText()),
                            "degraded table row uses shared typography", report);
                }
            }

            int canvasHeight = Math.min(480, Math.max(1, layout.totalHeight));
            Bitmap bitmap = Bitmap.createBitmap(320, canvasHeight, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.drawColor(Color.WHITE);
            for (Block block : layout.blocks) {
                if (block.layout != null) {
                    canvas.save();
                    block.layout.draw(canvas);
                    canvas.restore();
                }
                if (block.type == Block.TABLE) {
                    try {
                        Object tableLayout = readMember(block, "tableLayout");
                        List<?> cells = (List<?>) readMember(tableLayout, "cells");
                        for (Object cell : cells) {
                            StaticLayout cellLayout = (StaticLayout) readMember(cell, "layout");
                            canvas.save();
                            cellLayout.draw(canvas);
                            canvas.restore();
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            int painted = 0;
            for (int y = 0; y < canvasHeight; y += 2) {
                for (int x = 0; x < 320; x += 2) {
                    if (bitmap.getPixel(x, y) != Color.WHITE) painted++;
                }
            }
            failures += check(painted > 0, "chinese layout replacement spans draw on Canvas", report);
            bitmap.recycle();
        } finally {
            book.close();
        }
        failures += check(file.delete() || !file.exists(), "chinese epub cleanup", report);
        return failures;
    }

    private static boolean hasReplacement(CharSequence text) {
        if (!(text instanceof Spanned)) return false;
        Spanned spanned = (Spanned) text;
        return spanned.getSpans(0, spanned.length(), ReplacementSpan.class).length > 0;
    }

    private static int leadingMargin(CharSequence text) {
        if (!(text instanceof Spanned)) return -1;
        Spanned spanned = (Spanned) text;
        LeadingMarginSpan[] spans = spanned.getSpans(0, spanned.length(), LeadingMarginSpan.class);
        if (spans.length == 0) return -1;
        return spans[0].getLeadingMargin(true);
    }

    private static boolean hasBackgroundText(CharSequence text, int color, String expected, int depth) {
        if (depth > 4 || !(text instanceof Spanned)) return false;
        Spanned spanned = (Spanned) text;
        BackgroundColorSpan[] highlights = spanned.getSpans(0, spanned.length(), BackgroundColorSpan.class);
        for (BackgroundColorSpan highlight : highlights) {
            if (highlight.getBackgroundColor() == color) {
                int start = spanned.getSpanStart(highlight);
                int end = spanned.getSpanEnd(highlight);
                if (start >= 0 && end > start && expected.contentEquals(text.subSequence(start, end))) {
                    return true;
                }
            }
        }
        for (ReplacementSpan replacement : spanned.getSpans(0, spanned.length(), ReplacementSpan.class)) {
            CharSequence inner = nestedText(replacement);
            if (inner != null && hasBackgroundText(inner, color, expected, depth + 1)) return true;
        }
        return false;
    }

    private static void countStyles(CharSequence text, int[] counts, int depth) {
        if (depth > 4 || !(text instanceof Spanned)) return;
        Spanned spanned = (Spanned) text;
        counts[0] += spanned.getSpans(0, spanned.length(), StyleSpan.class).length;
        counts[1] += spanned.getSpans(0, spanned.length(), UnderlineSpan.class).length;
        counts[2] += spanned.getSpans(0, spanned.length(), RelativeSizeSpan.class).length;
        counts[3] += spanned.getSpans(0, spanned.length(), SuperscriptSpan.class).length;
        counts[4] += spanned.getSpans(0, spanned.length(), SubscriptSpan.class).length;
        counts[5] += spanned.getSpans(0, spanned.length(), BackgroundColorSpan.class).length;
        counts[6] += spanned.getSpans(0, spanned.length(), ReplacementSpan.class).length;
        for (ReplacementSpan replacement : spanned.getSpans(0, spanned.length(), ReplacementSpan.class)) {
            CharSequence inner = nestedText(replacement);
            if (inner != null) countStyles(inner, counts, depth + 1);
        }
    }

    private static CharSequence nestedText(ReplacementSpan replacement) {
        try {
            Field layoutField = replacement.getClass().getDeclaredField("layout");
            layoutField.setAccessible(true);
            Object nested = layoutField.get(replacement);
            if (nested instanceof StaticLayout) return ((StaticLayout) nested).getText();
            Field runField = replacement.getClass().getDeclaredField("run");
            runField.setAccessible(true);
            Object run = runField.get(replacement);
            return run instanceof CharSequence ? (CharSequence) run : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Object readMember(Object target, String name) throws Exception {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (NoSuchFieldException missing) {
            return invoke(target, "get" + Character.toUpperCase(name.charAt(0)) + name.substring(1));
        }
    }

    private static Object invoke(Object target, String name, Object... arguments) throws Exception {
        for (Method method : target.getClass().getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != arguments.length) continue;
            method.setAccessible(true);
            return method.invoke(target, arguments);
        }
        throw new NoSuchMethodException(target.getClass().getName() + "." + name);
    }

    private static int smokeEpubLimits(Context context, StringBuilder report) throws Exception {
        int failures = 0;
        File deep = new File(context.getCacheDir(), "smoke-deep.epub");
        StringBuilder html = new StringBuilder("<html><body>");
        for (int i = 0; i < 400; i++) html.append("<div>");
        html.append("deep text");
        for (int i = 0; i < 400; i++) html.append("</div>");
        html.append("</body></html>");
        writeZip(deep, Map.of(
                "META-INF/container.xml",
                ("<container><rootfiles><rootfile full-path=\"book.opf\"/></rootfiles></container>").getBytes("UTF-8"),
                "book.opf",
                ("<package><manifest><item id=\"c\" href=\"c.xhtml\" media-type=\"application/xhtml+xml\"/>" +
                        "</manifest><spine><itemref idref=\"c\"/></spine></package>").getBytes("UTF-8"),
                "c.xhtml", html.toString().getBytes("UTF-8")));
        EpubBook deepBook = new EpubBook(deep);
        try {
            String error = deepBook.chapter(0).error;
            failures += check(error != null && error.contains("嵌套过深"), "deep nesting reported", report);
        } finally {
            deepBook.close();
        }
        failures += check(deep.delete() || !deep.exists(), "deep cleanup", report);
        return failures;
    }

    private static int smokeEpub(Context context, StringBuilder report) throws Exception {
        File file = new File(context.getCacheDir(), "smoke.epub");
        Bitmap bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, png);
        bitmap.recycle();

        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("mimetype", "application/epub+zip".getBytes("UTF-8"));
        entries.put("META-INF/container.xml",
                ("<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>")
                        .getBytes("UTF-8"));
        entries.put("OPS/book.opf",
                ("<package><metadata><title>Smoke</title><creator>Device</creator></metadata>" +
                        "<manifest><item id=\"ch\" href=\"ch.xhtml\" media-type=\"application/xhtml+xml\"/>" +
                        "<item id=\"img\" href=\"pixel.png\" media-type=\"image/png\"/></manifest>" +
                        "<spine><itemref idref=\"ch\"/></spine></package>").getBytes("UTF-8"));
        entries.put("OPS/ch.xhtml",
                ("<html><body><h1>Title</h1><p>Body text</p><img src=\"pixel.png\"/>" +
                        "<svg xmlns:xlink=\"http://www.w3.org/1999/xlink\">" +
                        "<image xlink:href=\"pixel.png\"/></svg></body></html>")
                        .getBytes("UTF-8"));
        entries.put("OPS/pixel.png", png.toByteArray());
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        int failures = 0;
        EpubBook book = new EpubBook(file);
        try {
            failures += check(book.chapterCount() == 1, "epub chapter count", report);
            failures += check("Smoke".equals(book.title()), "epub title", report);
            failures += check(book.chapter(0).blocks.size() >= 4, "epub chapter blocks", report);
            int imageBlocks = 0;
            for (Block block : book.chapter(0).blocks) {
                if (block.type == Block.IMAGE) imageBlocks++;
            }
            failures += check(imageBlocks == 2, "epub img + svg image blocks", report);
            failures += check(book.image("OPS/pixel.png", 32) != null, "epub image decode", report);
        } finally {
            book.close();
        }
        book.close();
        failures += check(file.delete() || !file.exists(), "epub cleanup", report);
        return failures;
    }

    /**
     * Verifies the Bluetooth subsystem can initialize, persist a task in an isolated directory,
     * and publish a verified file without overwriting an existing book. It does not require a
     * second device; real RFCOMM still needs the manual two-device test.
     */
    private static void writeZip(File file, Map<String, byte[]> entries) throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
    }

    private static int smokeBluetooth(Context context, StringBuilder report) throws Exception {
        int failures = 0;
        android.bluetooth.BluetoothAdapter adapter = BtPermissions.INSTANCE.adapter(context);
        failures += check(adapter != null, "bluetooth adapter exists", report);

        BtEngine engine = BtEngine.Companion.get(context);
        failures += check(engine != null, "bt engine initializes", report);
        boolean idValid = false;
        try {
            UUID.fromString(engine.getIdentity().getDeviceId());
            idValid = true;
        } catch (Exception ignored) {
        }
        failures += check(idValid, "bt identity is a stable uuid", report);

        File isolatedDir = new File(context.getCacheDir(), "bt-store-smoke-" + UUID.randomUUID());
        isolatedDir.mkdirs();
        Context isolated = new ContextWrapper(context) {
            @Override
            public Context getApplicationContext() {
                return this;
            }

            @Override
            public File getFilesDir() {
                return isolatedDir;
            }
        };
        TaskStore store = new TaskStore(isolated);
        String taskId = UUID.randomUUID().toString();
        TransferTask task = new TransferTask(
                taskId, TaskDirection.SEND, "peer", "Phone", "smoke.txt",
                12L, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                BtConstants.CHUNK_SIZE, "text/plain", TaskState.QUEUED, 0L,
                new File(isolatedDir, "source.txt").getAbsolutePath(), null, null, null,
                0L, System.currentTimeMillis(), System.currentTimeMillis());
        store.upsert(task, true);
        TaskStore reloaded = new TaskStore(isolated);
        failures += check(reloaded.get(taskId) != null, "bt task persistence round-trip", report);
        store.remove(taskId);

        String probeName = "smoke-bt-" + UUID.randomUUID() + ".txt";
        File temp = new File(context.getCacheDir(), probeName);
        try (FileOutputStream output = new FileOutputStream(temp)) {
            output.write("summer-read-bt-publish".getBytes("UTF-8"));
        }
        String sha = BtUtil.INSTANCE.sha256(temp);
        TransferTask receive = new TransferTask(
                UUID.randomUUID().toString(), TaskDirection.RECEIVE, "peer", "Phone", probeName,
                temp.length(), sha, BtConstants.CHUNK_SIZE, "text/plain", TaskState.TRANSFERRING,
                0L, temp.getAbsolutePath(), null, null, null, 0L,
                System.currentTimeMillis(), System.currentTimeMillis());
        FileTransferManager.PublishResult first = WatchPublish.INSTANCE.publish(new BookFiles(context), receive, temp);
        failures += check(first.getOk(), "publish verified receive", report);
        String firstSaved = first.getSavedName();
        failures += check(firstSaved != null, "publish returns saved name", report);

        File secondTemp = new File(context.getCacheDir(), probeName);
        try (FileOutputStream output = new FileOutputStream(secondTemp)) {
            output.write("summer-read-bt-publish-2".getBytes("UTF-8"));
        }
        String secondSha = BtUtil.INSTANCE.sha256(secondTemp);
        TransferTask receive2 = new TransferTask(
                UUID.randomUUID().toString(), TaskDirection.RECEIVE, "peer", "Phone", probeName,
                secondTemp.length(), secondSha, BtConstants.CHUNK_SIZE, "text/plain",
                TaskState.TRANSFERRING, 0L, secondTemp.getAbsolutePath(), null, null, null, 0L,
                System.currentTimeMillis(), System.currentTimeMillis());
        FileTransferManager.PublishResult second = WatchPublish.INSTANCE.publish(new BookFiles(context), receive2, secondTemp);
        failures += check(second.getOk(), "publish second same-name receive", report);
        failures += check(firstSaved == null || !firstSaved.equals(second.getSavedName()),
                "same-name receive is not overwritten", report);

        File books = new File(context.getExternalFilesDir(null), "books");
        for (String name : new String[]{firstSaved, second.getSavedName()}) {
            if (name != null) {
                File saved = new File(books, name);
                saved.delete();
            }
        }
        if (isolatedDir.isDirectory()) {
            File[] left = isolatedDir.listFiles();
            if (left != null) {
                for (File file : left) file.delete();
            }
            isolatedDir.delete();
        }
        return failures;
    }

    private static int check(boolean condition, String label, StringBuilder report) {
        if (condition) {
            report.append("PASS ").append(label).append('\n');
            Log.i(TAG, "PASS " + label);
            return 0;
        }
        report.append("FAIL ").append(label).append('\n');
        Log.e(TAG, "FAIL " + label);
        return 1;
    }
}

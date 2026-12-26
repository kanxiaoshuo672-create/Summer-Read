package com.dsh.watchreader;

import com.dsh.watchreader.epub.EpubBook;
import com.dsh.watchreader.epub.EpubFootnote;
import com.dsh.watchreader.epub.EpubLinkKind;
import com.dsh.watchreader.epub.EpubLinkSpan;
import com.dsh.watchreader.reading.TxtBook;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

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

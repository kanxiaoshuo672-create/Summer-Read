package com.dsh.watchreader;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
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
            failures += smokeEpub(context, report);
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

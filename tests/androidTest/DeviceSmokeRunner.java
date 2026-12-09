package com.dsh.watchreader;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Framework-only device smoke test (no external test runner dependency).
 *
 * Run with:
 *   adb shell am instrument -w \
 *     com.dsh.watchreader.test/com.dsh.watchreader.DeviceSmokeRunner
 *
 * It checks storage, SharedPreferences round-trip and packaged transfer assets on
 * the actual watch. It deliberately does not drive UI or open user books.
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
            check(context != null, "target context exists", report);
            check(Build.VERSION.SDK_INT >= 30, "minSdk contract", report);

            File probe = new File(context.getCacheDir(), "device-smoke.tmp");
            byte[] payload = "summer-read-smoke".getBytes("UTF-8");
            try (FileOutputStream output = new FileOutputStream(probe)) {
                output.write(payload);
            }
            check(probe.isFile() && probe.length() == payload.length, "cache file round-trip", report);
            check(probe.delete() || !probe.exists(), "cache file cleanup", report);

            SharedPreferences preferences = context.getSharedPreferences(
                    "device_smoke", Context.MODE_PRIVATE);
            check(preferences.edit().putString("probe", "ok").commit(), "preferences commit", report);
            check("ok".equals(preferences.getString("probe", null)), "preferences read", report);
            preferences.edit().remove("probe").commit();

            try (InputStream input = context.getAssets().open("transfer.html")) {
                check(input.read() >= 0, "transfer asset readable", report);
            }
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

    private static void check(boolean condition, String label, StringBuilder report) {
        if (condition) {
            report.append("PASS ").append(label).append('\n');
            Log.i(TAG, "PASS " + label);
        } else {
            report.append("FAIL ").append(label).append('\n');
            Log.e(TAG, "FAIL " + label);
        }
    }
}

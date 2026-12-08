package com.dsh.watchreader;

import android.content.Context;
import android.media.AudioAttributes;
import android.os.Build;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;

/**
 * 短促、离散的触感反馈。只在翻页、切换、确认、完成等动作触发，
 * 不在滚动帧或自动滚屏过程中持续震动。
 */
public final class Haptics {
    private Haptics() {}

    private static final AudioAttributes TOUCH = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .build();
    private static long lastMs;

    private static Vibrator vibrator(Context c) {
        try {
            Vibrator v = c.getSystemService(Vibrator.class);
            if (v != null) return v;
            return (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean available(Context c) {
        Vibrator v = vibrator(c);
        return v != null && v.hasVibrator();
    }

    public static void tick(Context c) {
        play(c, 8, false);
    }

    public static void click(Context c) {
        play(c, 14, false);
    }

    public static void success(Context c) {
        pattern(c, false, new long[]{0, 10, 45, 16},
                new int[]{0, amp(c), 0, amp(c)});
    }

    public static void warning(Context c) {
        pattern(c, false, new long[]{0, 18, 60, 18},
                new int[]{0, amp(c), 0, amp(c)});
    }

    /** 设置里的测试按钮：无视总开关，按当前强度给一次明确反馈。 */
    public static void test(Context c) {
        play(c, 40, true);
    }

    private static int amp(Context c) {
        return Math.max(1, Math.min(255, Math.round(Prefs.hapticStrength(c) * 2.55f)));
    }

    private static boolean allowed(Context c, boolean force) {
        if (!force && !Prefs.hapticsEnabled(c)) return false;
        // On newer releases the vibrator service applies the user's touch intensity/policy.
        if (Build.VERSION.SDK_INT < 33 && Settings.System.getInt(c.getContentResolver(),
                Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) == 0) return false;
        Vibrator v = vibrator(c);
        if (v == null || !v.hasVibrator()) return false;
        long now = SystemClock.uptimeMillis();
        if (!force && now - lastMs < 60L) return false;
        lastMs = now;
        return true;
    }

    private static void play(Context c, int ms, boolean force) {
        if (!allowed(c, force)) return;
        Vibrator v = vibrator(c);
        if (v == null) return;
        try {
            VibrationEffect effect;
            if (v.hasAmplitudeControl()) {
                effect = VibrationEffect.createOneShot(ms, amp(c));
            } else {
                effect = VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE);
            }
            v.vibrate(effect, TOUCH);
        } catch (Exception ignored) {
        }
    }

    private static void pattern(Context c, boolean force, long[] timings, int[] amplitudes) {
        if (!allowed(c, force)) return;
        Vibrator v = vibrator(c);
        if (v == null) return;
        try {
            VibrationEffect effect;
            if (v.hasAmplitudeControl()) {
                effect = VibrationEffect.createWaveform(timings, amplitudes, -1);
            } else {
                effect = VibrationEffect.createWaveform(timings, -1);
            }
            v.vibrate(effect, TOUCH);
        } catch (Exception ignored) {
        }
    }
}

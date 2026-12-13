package com.dsh.watchreader.ui

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.repository.SettingsRepository

/**
 * 短促、离散的触感反馈。只在翻页、切换、确认、完成等动作触发，
 * 不在滚动帧或自动滚屏过程中持续震动。
 */
class Haptics private constructor() {
    companion object {
        private val TOUCH = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .build()
        private var lastMs = 0L

        private fun vibrator(context: Context?): Vibrator? {
            return try {
                context!!.getSystemService(Vibrator::class.java)
                    ?: (context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator?)
            } catch (ignored: Exception) {
                AppLog.d("Haptics", "vibrator unavailable ${AppLog.errorClass(ignored)}")
                null
            }
        }

        @JvmStatic
        fun available(context: Context?): Boolean {
            val vibrator = vibrator(context)
            return vibrator != null && vibrator.hasVibrator()
        }

        @JvmStatic
        fun tick(context: Context) {
            play(context, 8, false)
        }

        @JvmStatic
        fun click(context: Context) {
            play(context, 14, false)
        }

        @JvmStatic
        fun success(context: Context) {
            pattern(context, longArrayOf(0, 10, 45, 16), intArrayOf(0, amp(context), 0, amp(context)))
        }

        @JvmStatic
        fun warning(context: Context) {
            pattern(context, longArrayOf(0, 18, 60, 18), intArrayOf(0, amp(context), 0, amp(context)))
        }

        /** 设置里的测试按钮：无视总开关，按当前强度给一次明确反馈。 */
        @JvmStatic
        fun test(context: Context?) {
            play(context, 40, true)
        }

        private fun amp(context: Context?): Int =
            Math.max(1, Math.min(255, Math.round(SettingsRepository.get(checkNotNull(context)).current.hapticStrength * 2.55f)))

        private fun allowed(context: Context?, force: Boolean): Boolean {
            if (!force && !SettingsRepository.get(checkNotNull(context)).current.hapticsEnabled) return false
            // On newer releases the vibrator service applies the user's touch intensity/policy.
            if (Build.VERSION.SDK_INT < 33 && Settings.System.getInt(
                    context!!.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1
                ) == 0
            ) return false
            val vibrator = vibrator(context) ?: return false
            if (!vibrator.hasVibrator()) return false
            val now = SystemClock.uptimeMillis()
            if (!force && now - lastMs < 60L) return false
            lastMs = now
            return true
        }

        private fun play(context: Context?, ms: Long, force: Boolean) {
            if (!allowed(context, force)) return
            val vibrator = vibrator(context) ?: return
            try {
                val amplitude = if (vibrator.hasAmplitudeControl()) amp(context) else VibrationEffect.DEFAULT_AMPLITUDE
                vibrator.vibrate(VibrationEffect.createOneShot(ms, amplitude), TOUCH)
            } catch (ignored: Exception) {
                // 触感是增强反馈；设备拒绝震动不影响翻页/保存等主流程。
                AppLog.d("Haptics", "vibration rejected ${AppLog.errorClass(ignored)}")
            }
        }

        private fun pattern(context: Context, timings: LongArray, amplitudes: IntArray) {
            if (!allowed(context, false)) return
            val vibrator = vibrator(context) ?: return
            try {
                val effect = if (vibrator.hasAmplitudeControl()) {
                    VibrationEffect.createWaveform(timings, amplitudes, -1)
                } else {
                    VibrationEffect.createWaveform(timings, -1)
                }
                vibrator.vibrate(effect, TOUCH)
            } catch (ignored: Exception) {
                // 同上：震动失败只降级为无触感。
                AppLog.d("Haptics", "vibration pattern rejected ${AppLog.errorClass(ignored)}")
            }
        }
    }
}

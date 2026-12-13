package com.dsh.watchreader.ui

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.dsh.watchreader.diagnostics.AppLog
import com.dsh.watchreader.repository.SettingsRepository

/**
 * 短促、离散的触感反馈。只在翻页、切换、确认、完成等动作触发，
 * 不在滚动帧或自动滚屏过程中持续震动。
 *
 * 9.3.7 起的改动（修复手表上完全感觉不到震动的问题）：
 * - 振幅下限抬到 32、时长从 8/14ms 提到 15/22ms：8ms 在部分手表上短到感觉不到；
 * - 音量/振动通道继续用 `USAGE_ASSISTANCE_SONIFICATION`，并补充 `CONTENT_TYPE_SONIFICATION`；
 * - 先调用带 `AudioAttributes` 的接口，抛异常或系统拒绝时退到不带属性的调用；
 * - 不再读已废弃的 `Settings.System.HAPTIC_FEEDBACK_ENABLED`（ColorOS 上常见
 *   写 0，会把整个 App 的触感静默关掉），总开关只认 App 自己的设置；
 * - API 31+ 走 `VibratorManager.defaultVibrator`，避免拿到错误马达。
 */
class Haptics private constructor() {
    companion object {
        private val TOUCH = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        /** 触感最短时长；再短在手表上基本不可感知。 */
        private const val TICK_MS = 15L
        private const val CLICK_MS = 22L

        private var lastMs = 0L

        private fun vibrator(context: Context?): Vibrator? {
            if (context == null) return null
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(VibratorManager::class.java)?.defaultVibrator
                        ?: legacy(context)
                } else {
                    legacy(context)
                }
            } catch (ignored: Exception) {
                AppLog.d("Haptics", "vibrator unavailable ${AppLog.errorClass(ignored)}")
                null
            }
        }

        @Suppress("DEPRECATION")
        private fun legacy(context: Context): Vibrator? =
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

        @JvmStatic
        fun available(context: Context?): Boolean {
            val vibrator = vibrator(context) ?: return false
            return try {
                vibrator.hasVibrator()
            } catch (ignored: Exception) {
                false
            }
        }

        @JvmStatic
        fun tick(context: Context) {
            play(context, TICK_MS, false)
        }

        @JvmStatic
        fun click(context: Context) {
            play(context, CLICK_MS, false)
        }

        @JvmStatic
        fun success(context: Context) {
            pattern(context, longArrayOf(0, 14, 40, 22), intArrayOf(0, amp(context), 0, amp(context)))
        }

        @JvmStatic
        fun warning(context: Context) {
            pattern(context, longArrayOf(0, 20, 55, 20), intArrayOf(0, amp(context), 0, amp(context)))
        }

        /** 设置里的测试按钮：无视总开关与节流，按当前强度给一次明确反馈。 */
        @JvmStatic
        fun test(context: Context?) {
            play(context, 60, true)
        }

        private fun amp(context: Context?): Int {
            val strength = try {
                SettingsRepository.get(checkNotNull(context)).current.hapticStrength
            } catch (ignored: Exception) {
                return VibrationEffect.DEFAULT_AMPLITUDE
            }
            // 设置下限是 10 → 26 级振幅；再乘一点保证最弱档也能感觉到。
            return Math.max(32, Math.min(255, Math.round(strength * 2.55f)))
        }

        private fun allowed(context: Context?, force: Boolean): Boolean {
            if (context == null) return false
            if (!force) {
                val enabled = try {
                    SettingsRepository.get(context).current.hapticsEnabled
                } catch (ignored: Exception) {
                    true
                }
                if (!enabled) return false
            }
            val vibrator = vibrator(context) ?: return false
            val hasVibrator = try {
                vibrator.hasVibrator()
            } catch (ignored: Exception) {
                false
            }
            if (!hasVibrator) return false
            if (force) return true
            val now = SystemClock.uptimeMillis()
            if (now - lastMs < 60L) return false
            lastMs = now
            return true
        }

        private fun play(context: Context?, ms: Long, force: Boolean) {
            if (!allowed(context, force)) return
            val vibrator = vibrator(context) ?: return
            val effect = try {
                if (vibrator.hasAmplitudeControl()) {
                    VibrationEffect.createOneShot(ms, amp(context))
                } else {
                    VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
                }
            } catch (ignored: Exception) {
                return
            }
            emit(vibrator, effect)
        }

        private fun pattern(context: Context, timings: LongArray, amplitudes: IntArray) {
            if (!allowed(context, false)) return
            val vibrator = vibrator(context) ?: return
            val effect = try {
                if (vibrator.hasAmplitudeControl()) {
                    VibrationEffect.createWaveform(timings, amplitudes, -1)
                } else {
                    VibrationEffect.createWaveform(timings, -1)
                }
            } catch (ignored: Exception) {
                return
            }
            emit(vibrator, effect)
        }

        /**
         * 先带 [TOUCH] 属性调用；部分系统/省电策略会丢掉带属性的请求，
         * 这时去掉属性再试一次，至少保证有触感。
         */
        private fun emit(vibrator: Vibrator, effect: VibrationEffect) {
            if (vibrate(vibrator, effect, true)) return
            vibrate(vibrator, effect, false)
        }

        @Suppress("DEPRECATION")
        private fun vibrate(vibrator: Vibrator, effect: VibrationEffect, withAttributes: Boolean): Boolean =
            try {
                if (withAttributes) {
                    vibrator.vibrate(effect, TOUCH)
                } else {
                    vibrator.vibrate(effect)
                }
                true
            } catch (ignored: Exception) {
                AppLog.d(
                    "Haptics",
                    "vibration rejected attributes=$withAttributes ${AppLog.errorClass(ignored)}",
                )
                false
            }
    }
}

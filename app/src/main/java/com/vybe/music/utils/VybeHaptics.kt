package com.vybe.music.utils

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings

/**
 * Crisp, Apple Taptic-inspired Haptic Feedback engine for VYBE.
 *
 * - On Android 13+ (API 33+), always passes `VibrationAttributes.USAGE_TOUCH` so touch/scrub
 *   haptics are never suppressed in silent or vibrate modes.
 * - Uses API 31+ primitive compositions (`PRIMITIVE_LOW_TICK` / `PRIMITIVE_CLICK`) when hardware
 *   reports primitive support, and falls back to tuned `createOneShot` pulses so every device
 *   feels crisp and unmistakable.
 */
object VybeHaptics {

    @Volatile
    private var cachedVibrator: Vibrator? = null

    @Volatile
    private var lastTickElapsedMs: Long = 0L

    private fun getVibrator(context: Context): Vibrator? {
        cachedVibrator?.let { return it }
        val appCtx = context.applicationContext ?: context
        val vibrator = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = appCtx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appCtx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        } catch (_: Throwable) {
            null
        }
        if (vibrator != null) {
            cachedVibrator = vibrator
        }
        return vibrator
    }

    private fun shouldVibrate(context: Context, vibrator: Vibrator?): Boolean {
        if (vibrator == null || !vibrator.hasVibrator()) return false
        return try {
            @Suppress("DEPRECATION")
            val enabled = Settings.System.getInt(
                context.contentResolver,
                Settings.System.HAPTIC_FEEDBACK_ENABLED,
                1
            )
            enabled != 0
        } catch (_: Throwable) {
            true
        }
    }

    private fun dispatchEffect(vibrator: Vibrator, effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val attrs = VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_TOUCH)
                .build()
            vibrator.vibrate(effect, attrs)
        } else {
            vibrator.vibrate(effect)
        }
    }

    private fun createScaledOneShot(vibrator: Vibrator, durationMs: Long, amplitude: Int): VibrationEffect? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val safeAmp = if (vibrator.hasAmplitudeControl()) {
                amplitude.coerceIn(1, 255)
            } else {
                VibrationEffect.DEFAULT_AMPLITUDE
            }
            VibrationEffect.createOneShot(durationMs, safeAmp)
        } else {
            null
        }
    }

    private fun triggerPredefinedOrFallback(
        context: Context,
        predefinedId: Int,
        fallbackDurationMs: Long,
        fallbackAmplitude: Int
    ) {
        try {
            val vibrator = getVibrator(context) ?: return
            if (!shouldVibrate(context, vibrator)) return

            val effect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                VibrationEffect.createPredefined(predefinedId)
            } else {
                createScaledOneShot(vibrator, fallbackDurationMs, fallbackAmplitude)
            }

            if (effect != null) {
                dispatchEffect(vibrator, effect)
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(fallbackDurationMs)
            }
        } catch (_: Throwable) {
            // Silently ignore OEM permission / vibrator service edge cases
        }
    }

    /** Ultra-crisp micro-tick: Bottom Nav tab switch, filter chips. */
    fun tick(context: Context) {
        val id = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) VibrationEffect.EFFECT_TICK else 2
        triggerPredefinedOrFallback(context, id, fallbackDurationMs = 10L, fallbackAmplitude = 110)
    }

    /**
     * Mechanical Taptic-style detent tick dedicated to continuous seekbar scrubbing.
     * Prefers API 31+ `PRIMITIVE_LOW_TICK` / `PRIMITIVE_TICK` when supported, else fires
     * a crisp `12ms` / `150` amplitude pulse routed with `USAGE_TOUCH`.
     */
    fun scrubTick(context: Context) {
        try {
            val vibrator = getVibrator(context) ?: return
            if (!shouldVibrate(context, vibrator)) return

            val effect: VibrationEffect? = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                    when {
                        vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK) -> {
                            VibrationEffect.startComposition()
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.7f)
                                .compose()
                        }
                        vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK) -> {
                            VibrationEffect.startComposition()
                                .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.55f)
                                .compose()
                        }
                        else -> createScaledOneShot(vibrator, durationMs = 12L, amplitude = 150)
                    }
                }
                else -> createScaledOneShot(vibrator, durationMs = 12L, amplitude = 150)
            }

            if (effect != null) {
                dispatchEffect(vibrator, effect)
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(12L)
            }
        } catch (_: Throwable) {
        }
    }

    /** Throttled micro-tick helper for legacy callers. */
    fun tickThrottled(context: Context, minIntervalMs: Long = 32L) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastTickElapsedMs < minIntervalMs) return
        lastTickElapsedMs = now
        scrubTick(context)
    }

    /** Crisp medium tap: Seekbar grab/release/edge stop, Play/Pause, Next/Prev, Shuffle, Repeat, cards. */
    fun click(context: Context) {
        try {
            val vibrator = getVibrator(context) ?: return
            if (!shouldVibrate(context, vibrator)) return

            val effect: VibrationEffect? = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK) -> {
                    VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.85f)
                        .compose()
                }
                else -> createScaledOneShot(vibrator, durationMs = 18L, amplitude = 200)
            }

            if (effect != null) {
                dispatchEffect(vibrator, effect)
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(18L)
            }
        } catch (_: Throwable) {
        }
    }

    /** Satisfying fuller confirmation pulse: Heart Like pop, Download, Playlist Add/Sync, Left-Swipe remove. */
    fun confirm(context: Context) {
        try {
            val vibrator = getVibrator(context) ?: return
            if (!shouldVibrate(context, vibrator)) return

            val effect = createScaledOneShot(vibrator, durationMs = 26L, amplitude = 240)
            if (effect != null) {
                dispatchEffect(vibrator, effect)
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(26L)
            }
        } catch (_: Throwable) {
        }
    }

    /** Subtle double-tap: YT notice ("Feature will be available soon") or blocked/unavailable action. */
    fun softError(context: Context) {
        try {
            val vibrator = getVibrator(context) ?: return
            if (!shouldVibrate(context, vibrator)) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                dispatchEffect(vibrator, VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                dispatchEffect(vibrator, VibrationEffect.createWaveform(longArrayOf(0L, 12L, 38L, 12L), -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(20L)
            }
        } catch (_: Throwable) {
        }
    }
}

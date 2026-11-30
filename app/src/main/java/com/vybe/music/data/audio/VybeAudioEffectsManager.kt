package com.vybe.music.data.audio

import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.media.audiofx.Equalizer
import android.util.Log

/**
 * Manages VYBE's in-app 5-band Equalizer and Android System Audio Effects (Dolby Atmos, Dirac, etc.).
 * Guarantees:
 * 1. Zero unwanted boost / digital clipping by default:
 *    - Starts completely FLAT (0 dB on all bands) and disabled by default.
 *    - Capped at a safe studio range of -6 dB to +6 dB (never +15 dB).
 *    - Zero active LoudnessEnhancer or BassBoost positive gain.
 * 2. Stop double audio processing:
 *    - Internal Equalizer and Android System Audio Effects are mutually exclusive.
 *    - If System Audio Effects is active, internal Equalizer is disabled.
 *    - If internal Equalizer is tuned/enabled, external system audio effect session is closed.
 */
object VybeAudioEffectsManager {
    private const val TAG = "VybeAudioEffects"
    const val PREFS_NAME = "vybe_audio_prefs"
    const val KEY_EQ_ENABLED = "eq_enabled"
    const val KEY_SYSTEM_AUDIO_EFFECTS = "system_audio_effects"
    const val KEY_BAND_PREFIX = "eq_band_"

    const val MIN_SAFE_GAIN_DB = -6.0f
    const val MAX_SAFE_GAIN_DB = 6.0f

    private var equalizer: Equalizer? = null
    private var currentSessionId: Int = 0
    private var isSystemSessionOpen: Boolean = false

    fun init(context: Context, audioSessionId: Int) {
        if (audioSessionId <= 0) return
        currentSessionId = audioSessionId
        applyEffects(context, audioSessionId)
    }

    @Synchronized
    fun applyEffects(context: Context, audioSessionId: Int) {
        val sessionId = if (audioSessionId > 0) audioSessionId else currentSessionId
        if (sessionId <= 0) return

        val sessionChanged = sessionId != currentSessionId
        currentSessionId = sessionId

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val systemEffects = prefs.getBoolean(KEY_SYSTEM_AUDIO_EFFECTS, false)
        val eqEnabled = prefs.getBoolean(KEY_EQ_ENABLED, false)

        if (systemEffects) {
            // Release internal equalizer completely so sound is never double-processed or AudioTrack locked
            releaseInternalEqualizer()

            // Open Android system audio effect control session (Dolby Atmos, etc.)
            if (!isSystemSessionOpen) {
                try {
                    val intent = Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                        putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                        putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                        putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
                    }
                    context.sendBroadcast(intent)
                    isSystemSessionOpen = true
                    Log.i(TAG, "Opened system audio effect session for session=$sessionId")
                } catch (e: Exception) {
                    Log.w(TAG, "Error opening system audio effect session: ${e.message}")
                }
            }
            return
        }

        // Close system audio effect session if open
        if (isSystemSessionOpen) {
            try {
                val intent = Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                }
                context.sendBroadcast(intent)
                isSystemSessionOpen = false
                Log.i(TAG, "Closed system audio effect session for session=$sessionId")
            } catch (e: Exception) {
                Log.w(TAG, "Error closing system audio effect session: ${e.message}")
            }
        }

        // Check if all bands are flat (0 dB); never attach an Equalizer if disabled or completely flat
        val hasNonFlatBand = eqEnabled && (0 until 5).any { i ->
            kotlin.math.abs(prefs.getFloat("$KEY_BAND_PREFIX$i", 0f)) >= 0.05f
        }

        if (!eqEnabled || !hasNonFlatBand) {
            releaseInternalEqualizer()
            Log.d(TAG, "Audio effects OFF/flat -> Equalizer released/bypassed for session=$sessionId")
            return
        }

        // Apply internal 5-band Equalizer only when explicitly enabled with non-flat bands
        try {
            if (sessionChanged) {
                releaseInternalEqualizer()
            }
            if (equalizer == null) {
                equalizer = Equalizer(0, sessionId)
            }
            val eq = equalizer!!
            val numBands = eq.numberOfBands.toInt()
            val range = eq.bandLevelRange // [minMb, maxMb], typically [-1500, 1500]
            val minMb = range?.getOrNull(0) ?: -1500
            val maxMb = range?.getOrNull(1) ?: 1500

            for (i in 0 until minOf(numBands, 5)) {
                val gainDb = prefs.getFloat("$KEY_BAND_PREFIX$i", 0f).coerceIn(MIN_SAFE_GAIN_DB, MAX_SAFE_GAIN_DB)
                // 1 dB = 100 millibels
                val targetMb = (gainDb * 100).toInt().coerceIn(minMb.toInt(), maxMb.toInt()).toShort()
                eq.setBandLevel(i.toShort(), targetMb)
            }
            eq.enabled = true
            Log.i(TAG, "Internal Equalizer enabled with safe studio tuning [-6dB..+6dB] on session=$sessionId")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to configure internal Equalizer for session=$sessionId: ${e.message}")
            releaseInternalEqualizer()
        }
    }

    private fun releaseInternalEqualizer() {
        try {
            equalizer?.enabled = false
        } catch (_: Exception) {}
        try {
            equalizer?.release()
        } catch (_: Exception) {}
        equalizer = null
    }

    @Synchronized
    fun release(context: Context) {
        releaseInternalEqualizer()

        if (isSystemSessionOpen && currentSessionId > 0) {
            try {
                val intent = Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, currentSessionId)
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, context.packageName)
                }
                context.sendBroadcast(intent)
                isSystemSessionOpen = false
            } catch (_: Exception) {}
        }
        currentSessionId = 0
    }
}

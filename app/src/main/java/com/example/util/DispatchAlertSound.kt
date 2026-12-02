package com.example.util

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private const val TAG = "DispatchAlertSound"

object DispatchAlertSound {
    private val VIBRATION_PATTERN = longArrayOf(0L, 300L, 150L, 300L, 150L, 500L)

    fun vibrateDispatchPattern(context: Context) {
        runCatching {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                manager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator?.hasVibrator() == true) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createWaveform(VIBRATION_PATTERN, -1))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(VIBRATION_PATTERN, -1)
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "Vibration unavailable: ${err.message}")
        }
    }

    /**
     * Plays a repeating urgent alarm chime + phone vibration pulse until the coroutine is cancelled
     * (i.e., when the driver taps "Acknowledge & Start Mission").
     */
    suspend fun playRepeatingDispatchAlarm(context: Context) = withContext(Dispatchers.IO) {
        var toneGenerator: ToneGenerator? = null
        try {
            toneGenerator = runCatching {
                ToneGenerator(AudioManager.STREAM_ALARM, 95)
            }.getOrNull()

            while (currentCoroutineContext().isActive) {
                vibrateDispatchPattern(context)
                runCatching {
                    toneGenerator?.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 280)
                }
                delay(340L)
                if (!currentCoroutineContext().isActive) break
                runCatching {
                    toneGenerator?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 300)
                }
                delay(360L)
                if (!currentCoroutineContext().isActive) break
                runCatching {
                    toneGenerator?.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 420)
                }
                delay(1800L)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Unable to play repeating dispatch alarm: ${e.message}")
        } finally {
            runCatching { toneGenerator?.stopTone() }
            runCatching { toneGenerator?.release() }
        }
    }
}

package me.egigoka.pomodorough.ui

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.egigoka.pomodorough.data.CanonicalTimer
import me.egigoka.pomodorough.data.TimerPhase
import me.egigoka.pomodorough.data.TimerStatus

internal fun shouldPlayRain(enabled: Boolean, timer: CanonicalTimer?): Boolean =
    enabled && timer?.phase == TimerPhase.Focus && timer.status == TimerStatus.Running

@Composable
internal fun FocusRain(preferences: TimerPreferences, timer: CanonicalTimer?) {
    val owner = LocalLifecycleOwner.current
    if (!shouldPlayRain(preferences.rain, timer)) return
    LaunchedEffect(owner, preferences, timer?.id) {
        try {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { playRain() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: RuntimeException) {
            // expected-silent: the audio device can be unavailable. Disable rain and show an inline error.
            Log.w("FocusRain", "Cannot play ambient audio", failure)
            preferences.rainUnavailable()
        }
    }
}

private const val SampleRate = 22_050

// Low-pass noise with a short fade at the loop boundary to avoid clicks.
internal fun rainSamples(): ShortArray {
    var level = 0f
    val random = Random(46)
    val length = SampleRate * 8
    return ShortArray(length) { index ->
        level = level * 0.85f + (random.nextFloat() - 0.5f) * 0.15f
        val gain = minOf(1f, minOf(index, length - index - 1) / 128f)
        (level * gain * 9_000).toInt().toShort()
    }
}

private suspend fun playRain(): Unit = withContext(Dispatchers.Default) {
    val samples = rainSamples()
    ensureActive()
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setSampleRate(SampleRate).build())
        .setBufferSizeInBytes(samples.size * Short.SIZE_BYTES)
        .setTransferMode(AudioTrack.MODE_STATIC)
        .build()
    try {
        check(track.write(samples, 0, samples.size) == samples.size)
        check(track.setLoopPoints(0, samples.size, -1) == AudioTrack.SUCCESS)
        ensureActive()
        track.play()
        awaitCancellation()
    } finally {
        track.release()
    }
}

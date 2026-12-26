package com.smartcast.tv.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Plays a gentle, seamlessly looping warm ambient pad during photo slides and smoothly
 * ducks volume down to 0% whenever a video starts.
 */
class AmbientAudioController(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private var player: ExoPlayer? = null
    private var rampJob: Job? = null
    private var enabled: Boolean = false
    private var duckedForVideo: Boolean = false

    fun setEnabled(isEnabled: Boolean) {
        if (enabled == isEnabled) return
        enabled = isEnabled
        if (isEnabled) {
            scope.launch {
                val p = ensurePlayer() ?: return@launch
                withContext(Dispatchers.Main) {
                    if (!p.isPlaying) p.play()
                    animateVolume(target = if (duckedForVideo) 0f else BASE_VOLUME, durationMs = 600L)
                }
            }
        } else {
            scope.launch(Dispatchers.Main) {
                animateVolume(target = 0f, durationMs = 350L)
                player?.pause()
            }
        }
    }

    fun setDuckedForVideo(isVideoActive: Boolean) {
        if (duckedForVideo == isVideoActive) return
        duckedForVideo = isVideoActive
        if (!enabled) return
        scope.launch(Dispatchers.Main) {
            if (isVideoActive) {
                animateVolume(target = 0f, durationMs = 400L)
            } else {
                player?.let { if (!it.isPlaying) it.play() }
                animateVolume(target = BASE_VOLUME, durationMs = 650L)
            }
        }
    }

    private suspend fun ensurePlayer(): ExoPlayer? {
        player?.let { return it }
        val wavFile = withContext(Dispatchers.IO) { ensureAmbientPadWav() } ?: return null
        return withContext(Dispatchers.Main) {
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.fromUri(Uri.fromFile(wavFile)))
                repeatMode = Player.REPEAT_MODE_ONE
                volume = 0f
                prepare()
            }.also { player = it }
        }
    }

    private fun animateVolume(target: Float, durationMs: Long) {
        val p = player ?: return
        rampJob?.cancel()
        val start = p.volume
        if (start == target) return
        rampJob = scope.launch(Dispatchers.Main) {
            val steps = 16
            val stepDelay = (durationMs / steps).coerceAtLeast(16L)
            for (i in 1..steps) {
                val t = i.toFloat() / steps
                p.volume = start + (target - start) * t
                delay(stepDelay)
            }
            p.volume = target
        }
    }

    private fun ensureAmbientPadWav(): File? {
        val target = File(context.cacheDir, "ambient_pad_loop.wav")
        if (target.exists() && target.length() > 1000L) return target
        return runCatching {
            val sampleRate = 22_050
            val durationSec = 8
            val numSamples = sampleRate * durationSec
            val dataBytes = numSamples * 2
            val buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)

            // RIFF/WAVE header (16-bit mono PCM)
            buf.put("RIFF".toByteArray())
            buf.putInt(36 + dataBytes)
            buf.put("WAVE".toByteArray())
            buf.put("fmt ".toByteArray())
            buf.putInt(16)
            buf.putShort(1) // PCM
            buf.putShort(1) // Mono
            buf.putInt(sampleRate)
            buf.putInt(sampleRate * 2)
            buf.putShort(2)
            buf.putShort(16)
            buf.put("data".toByteArray())
            buf.putInt(dataBytes)

            // Warm slow-breathing major-7th ambient chord (C3, G3, B3, E4)
            val freqs = doubleArrayOf(130.81, 196.00, 246.94, 329.63)
            for (i in 0 until numSamples) {
                val t = i.toDouble() / sampleRate
                // Seamless loop envelope
                val lfo = 0.72 + 0.28 * sin(2.0 * PI * t / durationSec)
                var sample = 0.0
                for (f in freqs) {
                    sample += sin(2.0 * PI * f * t)
                }
                val pcm = ((sample / freqs.size) * 0.22 * lfo * Short.MAX_VALUE)
                    .toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
                buf.putShort(pcm)
            }

            FileOutputStream(target).use { it.write(buf.array()) }
            target
        }.getOrNull()
    }

    fun release() {
        rampJob?.cancel()
        rampJob = null
        player?.release()
        player = null
    }

    private companion object {
        const val BASE_VOLUME = 0.22f
    }
}

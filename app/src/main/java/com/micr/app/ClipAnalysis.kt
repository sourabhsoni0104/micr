package com.micr.app

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/** What a test recording says about the microphone that made it. Levels are in dBFS: 0 is the loudest possible. */
data class ClipReport(
    val speechDb: Float,
    val backgroundDb: Float,
    val peakDb: Float,
    val clipped: Boolean,
) {
    val separationDb: Float get() = speechDb - backgroundDb

    val verdict: String get() = when {
        speechDb <= SILENCE_DB -> "Nothing was picked up"
        clipped -> "Too loud: the sound is distorting"
        separationDb < 10f -> "Your voice barely rises above the background"
        separationDb < 20f -> "Usable, with audible background"
        else -> "Clear, with a quiet background"
    }

    companion object { const val SILENCE_DB = -65f }
}

/** One finished recording, kept only in memory. */
class MicClip(
    val key: String,
    val name: String,
    val samples: ShortArray,
    val durationMs: Long,
    val waveform: List<Float>,
    val report: ClipReport,
)

object ClipAnalysis {
    private const val FLOOR_DB = -80f
    private const val CLIP_LEVEL = 32_700
    private const val CLIPPED_SAMPLES = 8

    /** Peak height of each slice of the recording, 0 to 1, for drawing. */
    fun waveform(samples: ShortArray, slices: Int): List<Float> {
        if (samples.isEmpty() || slices <= 0) return emptyList()
        return List(slices) { slice ->
            val from = (slice.toLong() * samples.size / slices).toInt()
            val to = ((slice + 1L) * samples.size / slices).toInt().coerceIn(from + 1, samples.size.coerceAtLeast(from + 1))
            var peak = 0
            for (index in from until minOf(to, samples.size)) peak = maxOf(peak, abs(samples[index].toInt()))
            sqrt(peak / 32_768f).coerceIn(0f, 1f)
        }
    }

    /** Speech is the loudest fifth of short windows, background the quietest fifth. */
    fun report(samples: ShortArray, sampleRate: Int): ClipReport {
        val window = (sampleRate / 20).coerceAtLeast(1)
        val levels = (0 until samples.size / window).map { rmsDb(samples, it * window, window) }.sorted()
        if (levels.isEmpty()) return ClipReport(FLOOR_DB, FLOOR_DB, FLOOR_DB, false)
        val fifth = (levels.size / 5).coerceAtLeast(1)
        val peak = samples.maxOf { abs(it.toInt()) }
        return ClipReport(
            speechDb = levels.takeLast(fifth).average().toFloat(),
            backgroundDb = levels.take(fifth).average().toFloat(),
            peakDb = toDb(peak / 32_768.0),
            clipped = samples.count { abs(it.toInt()) >= CLIP_LEVEL } >= CLIPPED_SAMPLES,
        )
    }

    /** The new clip goes first; an older clip from the same microphone is replaced. */
    fun keep(clips: List<MicClip>, clip: MicClip, limit: Int = 4): List<MicClip> =
        (listOf(clip) + clips.filter { it.key != clip.key }).take(limit)

    private fun rmsDb(samples: ShortArray, from: Int, count: Int): Float {
        var sum = 0.0
        for (index in from until from + count) {
            val value = samples[index] / 32_768.0
            sum += value * value
        }
        return toDb(sqrt(sum / count))
    }

    private fun toDb(value: Double): Float =
        if (value <= 0.0001) FLOOR_DB else (20.0 * log10(value)).toFloat()
}

enum class ToneSide { LEFT, BOTH, RIGHT }

object TestTone {
    /** Two-channel samples, left and right in turn, with only the asked side sounding. */
    fun stereo(side: ToneSide, sampleRate: Int, durationMs: Int, frequency: Double): ShortArray {
        val frames = sampleRate * durationMs / 1000
        val out = ShortArray(frames * 2)
        for (frame in 0 until frames) {
            val envelope = minOf(1.0, frame / (sampleRate * 0.03), (frames - frame) / (sampleRate * 0.05)).coerceAtLeast(0.0)
            val value = (kotlin.math.sin(2.0 * Math.PI * frequency * frame / sampleRate) * Short.MAX_VALUE * 0.16 * envelope)
                .toInt().toShort()
            if (side != ToneSide.RIGHT) out[frame * 2] = value
            if (side != ToneSide.LEFT) out[frame * 2 + 1] = value
        }
        return out
    }
}

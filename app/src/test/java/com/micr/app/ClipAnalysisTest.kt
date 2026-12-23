package com.micr.app

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipAnalysisTest {
    private val rate = 16_000

    /** One second quiet, one second of tone. */
    private fun spoken(quiet: Double, loud: Double) = ShortArray(rate * 2) { index ->
        ((if (index < rate) quiet else loud) * 32_767 * sin(2 * PI * 300 * index / rate)).toInt().toShort()
    }

    private fun clip(key: String) = MicClip(key, key, ShortArray(1), 1, emptyList(), ClipAnalysis.report(ShortArray(0), rate))

    @Test fun separatesVoiceFromBackground() {
        val report = ClipAnalysis.report(spoken(0.01, 0.5), rate)
        assertEquals(-9f, report.speechDb, 0.3f)
        assertEquals(-43f, report.backgroundDb, 0.5f)
        assertEquals("Clear, with a quiet background", report.verdict)
        assertFalse(report.clipped)
    }

    @Test fun namesSilenceNoiseAndDistortion() {
        assertEquals("Nothing was picked up", ClipAnalysis.report(ShortArray(rate), rate).verdict)
        assertEquals("Your voice barely rises above the background", ClipAnalysis.report(spoken(0.2, 0.3), rate).verdict)
        val square = ShortArray(rate) { if (it % 40 < 20) Short.MAX_VALUE else Short.MIN_VALUE }
        assertTrue(ClipAnalysis.report(square, rate).clipped)
    }

    @Test fun shortAndEmptyRecordingsAreSafe() {
        assertEquals("Nothing was picked up", ClipAnalysis.report(ShortArray(3), rate).verdict)
        assertEquals(emptyList<Float>(), ClipAnalysis.waveform(ShortArray(0), 72))
        assertEquals(72, ClipAnalysis.waveform(ShortArray(5) { 1000 }, 72).size)
    }

    @Test fun waveformFollowsTheSound() {
        val bars = ClipAnalysis.waveform(spoken(0.0, 0.8), 10)
        assertTrue(bars.take(5).all { it == 0f })
        assertTrue(bars.drop(5).all { it > 0.85f })
    }

    @Test fun recordingTheSameMicrophoneReplacesItsClip() {
        var clips = listOf<MicClip>()
        for (key in listOf("a", "b", "a", "c", "d", "e")) clips = ClipAnalysis.keep(clips, clip(key))
        assertEquals(listOf("e", "d", "c", "a"), clips.map { it.key })
    }

    @Test fun toneSoundsOnlyOnTheAskedSide() {
        val left = TestTone.stereo(ToneSide.LEFT, rate, 200, 660.0)
        assertTrue(left.indices.filter { it % 2 == 1 }.all { left[it] == 0.toShort() })
        assertTrue(left.indices.filter { it % 2 == 0 }.any { left[it] > 4000 })
        val both = TestTone.stereo(ToneSide.BOTH, rate, 200, 660.0)
        assertTrue(both.indices.step(2).all { both[it] == both[it + 1] })
    }

    @Test fun builtInPartsAreNamedByPlaceNotModelCode() {
        val mic = android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC
        assertEquals("Bottom microphone", audioEndpointName(mic, "SM-S921B", "bottom"))
        assertEquals("Built-in microphone", audioEndpointName(mic, "SM-S921B", ""))
        assertEquals("Desk Mic", audioEndpointName(android.media.AudioDeviceInfo.TYPE_USB_DEVICE, "Desk Mic", "card=1;device=0"))
    }
}

package com.micr.app

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class MicrScreenTest {
    @get:Rule val rule = createComposeRule()

    /** A few bursts of sound over hiss, shaped like a spoken sentence. */
    private fun clip(name: String, voice: Double, hiss: Double): MicClip {
        val random = Random(name.hashCode())
        val samples = ShortArray(64_000) { index ->
            val time = index / 16_000.0
            val words = maxOf(0.0, sin(time * 2.4 * PI)) * abs(sin(time * 11)) * if (time in 0.4..3.3) 1.0 else 0.0
            ((voice * words * sin(time * 2 * PI * 180) + hiss * (random.nextDouble() - 0.5)) * 32_767).toInt().toShort()
        }
        return MicClip(name, name, samples, 4_000, ClipAnalysis.waveform(samples, 72), ClipAnalysis.report(samples, 16_000))
    }

    private val state = MicrUiState(
        inputs = listOf(
            AudioEndpoint("b", "Bottom microphone", "Built-in microphone", EndpointDirection.INPUT, 1),
            AudioEndpoint("k", "Back microphone", "Built-in microphone", EndpointDirection.INPUT, 2),
        ),
        outputs = listOf(AudioEndpoint("s", "Built-in speaker", "Built-in speaker", EndpointDirection.OUTPUT, 3)),
        clips = listOf(clip("Bottom microphone", 0.7, 0.006), clip("Back microphone", 0.25, 0.05)),
    )

    private fun show(state: MicrUiState, actions: MicrActions = MicrActions()) = rule.setContent {
        MicrTheme { MicrContent(state, SystemRouteUiState(), false, false, false, actions) }
    }

    @Test fun comparesTwoMicrophonesAndPlaysTheChosenOne() {
        var played: String? = null
        show(state, MicrActions(playClip = { played = it }))
        save("compare.png")
        rule.onNodeWithText("Bottom microphone kept your voice furthest above the background.").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("Play Back microphone").performScrollTo().performClick()
        assertEquals("Back microphone", played)
    }

    @Test fun recordingLocksTheOtherControls() {
        show(state.copy(isRecording = true, elapsedMs = 2_400, inputRoute = "Bottom microphone", liveWave = state.clips[0].waveform.take(40)))
        save("listening.png")
        rule.onNodeWithText("Stop  2.4 s").assertIsDisplayed()
        rule.onNodeWithText("Left").performScrollTo().assertIsNotEnabled()
    }

    @Test fun toneButtonsPassTheirSide() {
        val sides = mutableListOf<ToneSide>()
        show(state, MicrActions(playTone = { sides += it }))
        for (name in listOf("Left", "Both", "Right")) rule.onNodeWithText(name).performScrollTo().performClick()
        assertEquals(ToneSide.entries, sides)
    }

    private fun save(name: String) {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        File(context.filesDir, name).outputStream().use {
            rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}

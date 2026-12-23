package com.micr.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt

class MicrActions(
    val pickMic: (String?) -> Unit = {},
    val pickSpeaker: (String?) -> Unit = {},
    val record: () -> Unit = {},
    val stopRecording: () -> Unit = {},
    val playClip: (String) -> Unit = {},
    val playTone: (ToneSide) -> Unit = {},
    val stopPlayback: () -> Unit = {},
    val dismissMessage: () -> Unit = {},
    val allowBluetooth: () -> Unit = {},
    val applyInput: (Int) -> Unit = {},
    val applyOutput: (Int) -> Unit = {},
    val restoreInput: () -> Unit = {},
    val restoreOutput: () -> Unit = {},
    val restoreAll: () -> Unit = {},
    val checkSetup: () -> Unit = {},
    val dismissRouteMessage: () -> Unit = {},
    val openBluetooth: () -> Unit = {},
    val openSound: () -> Unit = {},
)

private data class Choice(val name: String, val detail: String?, val selected: Boolean, val enabled: Boolean, val pick: () -> Unit)

@Composable
fun MicrContent(
    state: MicrUiState,
    route: SystemRouteUiState,
    needsBluetooth: Boolean,
    micBlocked: Boolean,
    micNeedsSettings: Boolean,
    actions: MicrActions,
) {
    Column(Modifier.fillMaxSize().background(Marigold).statusBarsPadding().background(Fog).verticalScroll(rememberScrollState())) {
        Field(Marigold, Ink) { MicTest(state, micBlocked, micNeedsSettings, needsBluetooth, actions) }
        if (state.clips.isNotEmpty()) Field(Paper, Ink) { Clips(state, actions) }
        Field(Cobalt, Paper) { SpeakerTest(state, actions) }
        Field(Fog, Ink, Modifier.navigationBarsPadding()) { WholePhone(route, actions) }
    }
}

@Composable
private fun Field(color: Color, content: Color, modifier: Modifier = Modifier, body: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalContentColor provides content) {
        Column(Modifier.fillMaxWidth().background(color).then(modifier).padding(horizontal = 22.dp, vertical = 26.dp), content = body)
    }
}

@Composable
private fun MicTest(state: MicrUiState, blocked: Boolean, needsSettings: Boolean, needsBluetooth: Boolean, actions: MicrActions) {
    Title(if (state.isRecording) "Listening" else "Test a microphone", large = true)
    Spacer(Modifier.height(6.dp))
    Text(
        if (state.isRecording) "Through: ${state.inputRoute ?: "finding out…"}"
        else "Say a sentence, pause, then stop. Up to 10 seconds, kept only until you close Micr.",
        style = MaterialTheme.typography.bodyMedium,
    )
    Spacer(Modifier.height(18.dp))
    val latest = state.clips.firstOrNull()
    Waveform(
        bars = if (state.isRecording) state.liveWave.takeLast(LIVE_BARS) else latest?.waveform.orEmpty(),
        slots = if (state.isRecording) LIVE_BARS else latest?.waveform?.size ?: LIVE_BARS,
        progress = null,
        color = Ink,
        description = if (state.isRecording) "Level ${state.levelDb.roundToInt()} decibels" else "Shape of the last recording",
        modifier = Modifier.fillMaxWidth().height(112.dp),
    )
    Spacer(Modifier.height(18.dp))
    if (state.isRecording) {
        BigButton("Stop  ${seconds(state.elapsedMs)}", Signal, Paper, onClick = actions.stopRecording)
    } else {
        BigButton(if (state.clips.isEmpty()) "Record" else "Record again", Ink, Marigold, enabled = !state.isPlaying, onClick = actions.record)
    }
    state.routeNotice?.takeIf { state.isRecording }?.let { Notice(it) }
    if (blocked) {
        Notice(
            if (needsSettings) "Microphone access is blocked. Allow it in the app settings to record."
            else "Micr needs the microphone only while you record a test.",
            if (needsSettings) "Open settings" else "Try again",
            actions.record,
        )
    }
    state.message?.let { Notice(it, "Close", actions.dismissMessage) }
    Spacer(Modifier.height(20.dp))
    Choices(
        listOf(Choice("Phone default", "What other apps get", state.selectedInputKey == null, !state.busy) { actions.pickMic(null) }) +
            state.inputs.map { Choice(it.name, it.detail, state.selectedInputKey == it.stableKey, !state.busy) { actions.pickMic(it.stableKey) } },
    )
    if (needsBluetooth) Notice("To list Bluetooth headsets, allow Nearby devices.", "Allow", actions.allowBluetooth)
}

@Composable
private fun Clips(state: MicrUiState, actions: MicrActions) {
    Title(if (state.clips.size > 1) "Compare" else "How it sounded")
    if (state.clips.size == 1) {
        Text("Record through another microphone to compare the two.", style = MaterialTheme.typography.bodyMedium, color = Slate)
    }
    state.clips.forEachIndexed { index, clip ->
        Spacer(Modifier.height(18.dp))
        if (index > 0) {
            HorizontalDivider(color = Fog, thickness = 2.dp)
            Spacer(Modifier.height(18.dp))
        }
        val playing = state.playingKey == clip.key
        Text(clip.name, style = MaterialTheme.typography.titleLarge)
        Text(clip.report.verdict, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlayButton(playing, enabled = playing || !state.busy, name = clip.name) {
                if (playing) actions.stopPlayback() else actions.playClip(clip.key)
            }
            Spacer(Modifier.width(14.dp))
            Waveform(
                clip.waveform, clip.waveform.size, if (playing) state.playProgress else null, Ink,
                "Recording, ${seconds(clip.durationMs)}", Modifier.weight(1f).height(52.dp),
            )
        }
        val report = clip.report
        if (report.speechDb > ClipReport.SILENCE_DB) Text(
            "Voice ${report.speechDb.roundToInt()} dB, background ${report.backgroundDb.roundToInt()} dB, " +
                "${report.separationDb.roundToInt()} dB apart",
            Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = Slate,
        )
    }
    if (state.clips.size > 1) {
        val best = state.clips.filter { !it.report.clipped && it.report.separationDb >= 10f }.maxByOrNull { it.report.separationDb }
        best?.let {
            Spacer(Modifier.height(18.dp))
            Text("${it.name} kept your voice furthest above the background.", style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun SpeakerTest(state: MicrUiState, actions: MicrActions) {
    Title("Test a speaker")
    Spacer(Modifier.height(6.dp))
    Text(
        when {
            state.isPlaying -> "Playing through: ${state.outputRoute ?: "finding out…"}"
            state.outputRoute != null -> "Last played through: ${state.outputRoute}"
            else -> "Play a short tone on one side or both."
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    state.routeNotice?.takeIf { state.isPlaying }?.let { Notice(it) }
    Spacer(Modifier.height(16.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(ToneSide.LEFT to "Left", ToneSide.BOTH to "Both", ToneSide.RIGHT to "Right").forEach { (side, name) ->
            val on = state.toneSide == side
            BigButton(
                name, if (on) Marigold else Paper, Ink, Modifier.weight(1f), enabled = !state.busy || on,
            ) { if (on) actions.stopPlayback() else actions.playTone(side) }
        }
    }
    Spacer(Modifier.height(16.dp))
    Choices(
        listOf(Choice("Phone default", "What other apps get", state.selectedOutputKey == null, !state.busy) { actions.pickSpeaker(null) }) +
            state.outputs.map { Choice(it.name, it.detail, state.selectedOutputKey == it.stableKey, !state.busy) { actions.pickSpeaker(it.stableKey) } },
    )
}

@Composable
private fun ColumnScope.WholePhone(route: SystemRouteUiState, actions: MicrActions) {
    Title("Change it for every app")
    Spacer(Modifier.height(6.dp))
    if (route.connection == BridgeConnection.READY) {
        Text(
            "Apps that pick their own microphone or speaker, and phone calls, can still ignore this.",
            style = MaterialTheme.typography.bodyMedium,
        )
        route.message?.let { Notice(it, "Close", actions.dismissRouteMessage) }
        Spacer(Modifier.height(20.dp))
        Text("Microphone", style = MaterialTheme.typography.titleLarge)
        Text(route.inputPolicyLabel, style = MaterialTheme.typography.bodySmall, color = Slate)
        Choices(
            listOf(
                Choice("Let Android decide", null, route.selectedInputKey == null && route.inputPolicyLabel == "System automatic",
                    !route.busy && route.baselineAvailable, actions.restoreInput),
            ) + route.inputs.map { Choice(systemName(it), audioDeviceTypeName(it.type), route.selectedInputKey == it.stableKey, !route.busy) { actions.applyInput(it.id) } },
        )
        Spacer(Modifier.height(20.dp))
        Text("Music and video", style = MaterialTheme.typography.titleLarge)
        Text(route.outputPolicyLabel, style = MaterialTheme.typography.bodySmall, color = Slate)
        if (route.outputAvailable) {
            Choices(
                listOf(Choice("Let Android decide", null, route.selectedOutputKey == null, !route.busy && route.baselineAvailable, actions.restoreOutput)) +
                    route.outputs.map { Choice(systemName(it), audioDeviceTypeName(it.type), route.selectedOutputKey == it.stableKey, !route.busy) { actions.applyOutput(it.id) } },
            )
        }
        if (route.baselineAvailable) {
            Spacer(Modifier.height(16.dp))
            BigButton("Put everything back", Ink, Paper, enabled = !route.busy, onClick = actions.restoreAll)
        }
    } else {
        Text(
            "Android lets only a computer turn this on. Connect the phone by USB with USB debugging enabled, then run " +
                "tools/enable-system-routing.sh from the Micr project. Repeat after each restart.",
            style = MaterialTheme.typography.bodyMedium,
        )
        route.message?.takeUnless { it.startsWith("USB setup required") }?.let { Notice(it, "Close", actions.dismissRouteMessage) }
        Spacer(Modifier.height(16.dp))
        val checking = route.connection == BridgeConnection.CHECKING
        BigButton(if (checking) "Checking…" else "Check again", Ink, Paper, enabled = !checking, onClick = actions.checkSetup)
    }
    Spacer(Modifier.height(20.dp))
    LinkRow("Bluetooth settings", actions.openBluetooth)
    HorizontalDivider(color = Ink.copy(alpha = 0.15f))
    LinkRow("Sound settings", actions.openSound)
}

private fun systemName(endpoint: SystemEndpoint): String =
    audioEndpointName(endpoint.type, endpoint.displayName, endpoint.address)

@Composable
private fun Title(text: String, large: Boolean = false) {
    Text(
        text, Modifier.semantics { heading() },
        style = if (large) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineSmall,
    )
}

@Composable
private fun Choices(choices: List<Choice>) {
    val color = LocalContentColor.current
    Column(Modifier.selectableGroup()) {
        choices.forEachIndexed { index, choice ->
            if (index > 0) HorizontalDivider(color = color.copy(alpha = 0.18f))
            val shown = if (choice.enabled) color else color.copy(alpha = 0.6f)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .selectable(choice.selected, choice.enabled, Role.RadioButton, choice.pick).padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Canvas(Modifier.size(22.dp)) {
                    drawCircle(shown, radius = size.minDimension / 2 - 1.dp.toPx(), style = Stroke(2.dp.toPx()))
                    if (choice.selected) drawCircle(shown, radius = size.minDimension * 0.27f)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(choice.name, style = MaterialTheme.typography.labelLarge, color = shown)
                    choice.detail?.takeIf { it != choice.name }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = shown) }
                }
            }
        }
    }
}

@Composable
private fun BigButton(
    text: String, fill: Color, ink: Color, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit,
) {
    Box(
        modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(8.dp))
            .background(if (enabled) fill else fill.copy(alpha = 0.45f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = MaterialTheme.typography.labelLarge, color = ink, textAlign = TextAlign.Center) }
}

@Composable
private fun PlayButton(playing: Boolean, enabled: Boolean, name: String, onClick: () -> Unit) {
    Canvas(
        Modifier.size(52.dp).clip(CircleShape).background(if (enabled) Ink else Slate)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (playing) "Stop $name" else "Play $name" },
    ) {
        if (playing) {
            drawRect(Paper, Offset(size.width * 0.35f, size.height * 0.35f), Size(size.width * 0.3f, size.height * 0.3f))
        } else {
            drawPath(
                androidx.compose.ui.graphics.Path().apply {
                    moveTo(size.width * 0.40f, size.height * 0.30f)
                    lineTo(size.width * 0.72f, size.height * 0.50f)
                    lineTo(size.width * 0.40f, size.height * 0.70f)
                    close()
                },
                Paper,
            )
        }
    }
}

@Composable
private fun Notice(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Spacer(Modifier.height(12.dp))
    Row(
        Modifier.fillMaxWidth().background(Ink, RoundedCornerShape(8.dp)).padding(start = 14.dp).heightIn(min = 52.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f).padding(vertical = 12.dp), style = MaterialTheme.typography.bodySmall, color = Paper)
        if (action != null) {
            Text(
                action, Modifier.clickable(role = Role.Button, onClick = onAction).padding(14.dp),
                style = MaterialTheme.typography.labelLarge, color = Marigold,
            )
        } else Spacer(Modifier.width(14.dp))
    }
}

@Composable
private fun LinkRow(text: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        Canvas(Modifier.size(14.dp)) {
            drawLine(Ink, Offset(size.width * 0.3f, 0f), Offset(size.width * 0.8f, size.height / 2), 2.dp.toPx())
            drawLine(Ink, Offset(size.width * 0.8f, size.height / 2), Offset(size.width * 0.3f, size.height), 2.dp.toPx())
        }
    }
}

/** Bars around a centre line. Slots without sound yet stay as dots, so the empty state shows where the voice will go. */
@Composable
private fun Waveform(bars: List<Float>, slots: Int, progress: Float?, color: Color, description: String, modifier: Modifier) {
    Canvas(modifier.semantics { contentDescription = description }) {
        val step = size.width / slots.coerceAtLeast(1)
        val width = step * 0.58f
        for (slot in 0 until slots) {
            val level = bars.getOrNull(slot) ?: 0f
            val height = (level * size.height).coerceAtLeast(width)
            val played = progress == null || slot.toFloat() / slots <= progress
            drawRoundRect(
                if (played) color else color.copy(alpha = 0.28f),
                Offset(slot * step + (step - width) / 2, (size.height - height) / 2),
                Size(width, height), CornerRadius(width / 2),
            )
        }
    }
}

private fun seconds(milliseconds: Long): String = String.format(Locale.ROOT, "%.1f s", milliseconds.coerceAtLeast(0) / 1000.0)

private const val LIVE_BARS = 48

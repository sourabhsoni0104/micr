package com.micr.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

class MainActivity : ComponentActivity() {
    private lateinit var controller: MicrAudioController
    private lateinit var routeBridge: SystemRouteBridge

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        controller = MicrAudioController(this)
        controller.selectInput(null)
        controller.selectOutput(null)
        routeBridge = SystemRouteBridge(this)
        setContent {
            MicrTheme {
                val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
                DisposableEffect(lifecycle) {
                    val observer = LifecycleEventObserver { _, event ->
                        when (event) {
                            Lifecycle.Event.ON_START -> {
                                controller.refreshDevices()
                                routeBridge.startPolling()
                            }
                            Lifecycle.Event.ON_STOP -> {
                                routeBridge.stopPolling()
                                val message = if (controller.state.value.busy) {
                                    "Audio stopped when Micr left the foreground."
                                } else null
                                controller.stopEverything(message)
                            }
                            else -> Unit
                        }
                    }
                    lifecycle.addObserver(observer)
                    onDispose { lifecycle.removeObserver(observer) }
                }
                MicrScreen(controller, routeBridge)
            }
        }
    }

    override fun onDestroy() {
        controller.release()
        routeBridge.release()
        super.onDestroy()
    }
}

@Composable
private fun MicrScreen(controller: MicrAudioController, routeBridge: SystemRouteBridge) {
    val state by controller.state
    val routeState by routeBridge.state
    val context = LocalContext.current
    val activity = context as ComponentActivity
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var permissionEpoch by remember { mutableIntStateOf(0) }
    var micPermissionDenied by rememberSaveable { mutableStateOf(false) }
    var micPermissionNeedsSettings by rememberSaveable { mutableStateOf(false) }
    val hasMicPermission = remember(permissionEpoch) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    val needsBluetoothPermission = remember(permissionEpoch) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permissionEpoch++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val openAppSettings = {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
            }
        )
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionEpoch++
        if (granted) {
            micPermissionDenied = false
            micPermissionNeedsSettings = false
            controller.startRecording()
        } else {
            micPermissionDenied = true
            micPermissionNeedsSettings = !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)
        }
    }
    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionEpoch++
        controller.refreshDevices()
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Navy950) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Header(state, routeState.connection)
            Spacer(Modifier.height(18.dp))
            ScopeNotice()

            Spacer(Modifier.height(18.dp))
            SystemRoutingSection(
                state = routeState,
                onInput = routeBridge::applyInput,
                onOutput = routeBridge::applyOutput,
                onRestoreInput = routeBridge::restoreInput,
                onRestoreOutput = routeBridge::restoreOutput,
                onRestoreAll = routeBridge::restoreAll,
                onRefresh = routeBridge::refresh,
                onDismiss = routeBridge::clearMessage,
            )

            if (needsBluetoothPermission) {
                Spacer(Modifier.height(12.dp))
                PermissionNotice { bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT) }
            }

            if (micPermissionDenied && !hasMicPermission) {
                Spacer(Modifier.height(12.dp))
                MicrophonePermissionNotice(
                    needsSettings = micPermissionNeedsSettings,
                    onRetry = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onSettings = openAppSettings,
                )
            }

            state.message?.let { message ->
                Spacer(Modifier.height(12.dp))
                MessageBanner(message, controller::clearMessage)
            }

            Spacer(Modifier.height(26.dp))
            SectionHeading("VERIFY", "Test the system microphone")
            Spacer(Modifier.height(10.dp))
            RecordingPanel(
                state = state,
                onRecord = {
                    if (hasMicPermission) controller.startRecording()
                    else if (micPermissionNeedsSettings) openAppSettings()
                    else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                },
                onStop = controller::stopRecording,
            )

            Spacer(Modifier.height(24.dp))
            SectionHeading("VERIFY", "Test the system media output")
            Spacer(Modifier.height(10.dp))
            PlaybackPanel(
                state = state,
                onPlay = controller::playRecording,
                onTone = controller::playTestTone,
                onStop = controller::stopPlayback,
            )

            Spacer(Modifier.height(28.dp))
            SettingsPanel(
                openBluetooth = { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                openSound = { context.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) },
            )
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun MicrophonePermissionNotice(needsSettings: Boolean, onRetry: () -> Unit, onSettings: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF352225)), shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (needsSettings) "Microphone access is blocked. Allow it in Micr’s app settings to record."
                else "Microphone access was denied. Micr needs it only when you record a test clip.",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFFFDAD7),
            )
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(
                onClick = if (needsSettings) onSettings else onRetry,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
            ) { Text(if (needsSettings) "Settings" else "Try again") }
        }
    }
}

@Composable
private fun Header(state: MicrUiState, bridgeConnection: BridgeConnection) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier.size(50.dp).clip(RoundedCornerShape(15.dp)).background(Teal400),
            contentAlignment = Alignment.Center,
        ) {
            MicrophoneGlyph(Modifier.size(28.dp), Navy950)
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text("Micr", fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp)
            Text("Choose your audio route", style = MaterialTheme.typography.bodyMedium, color = Muted)
        }
        Column(horizontalAlignment = Alignment.End) {
            StatusPill(
                when {
                    state.isRecording -> "RECORDING"
                    state.isPlaying && state.isTone -> "TESTING"
                    state.isPlaying -> "PLAYING"
                    bridgeConnection == BridgeConnection.UNAVAILABLE -> "USB SETUP"
                    bridgeConnection == BridgeConnection.CHECKING -> "CHECKING"
                    else -> "READY"
                }
            )
            Spacer(Modifier.height(5.dp))
            Text("${state.connectedCount} endpoints", style = MaterialTheme.typography.labelSmall, color = Muted)
        }
    }
}

@Composable
private fun ScopeNotice() {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF0C2934)),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF1C5360)),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Text("i", color = Navy950, fontWeight = FontWeight.Bold,
                modifier = Modifier.size(22.dp).clip(CircleShape).background(Teal300).padding(start = 8.dp, top = 1.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text("System defaults, with Android rules", fontWeight = FontWeight.SemiBold, color = Teal300)
                Spacer(Modifier.height(3.dp))
                Text(
                    "System defaults apply across apps that follow Android routing. Apps that choose their own route, phone calls, and emergency audio may override them.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFC0D5D8),
                    lineHeight = 18.sp,
                )
            }
        }
    }
}

@Composable
private fun SystemRoutingSection(
    state: SystemRouteUiState,
    onInput: (Int) -> Unit,
    onOutput: (Int) -> Unit,
    onRestoreInput: () -> Unit,
    onRestoreOutput: () -> Unit,
    onRestoreAll: () -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("SYSTEM ROUTING", style = MaterialTheme.typography.labelSmall, color = Teal300,
                fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            Text("Phone defaults", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        }
        StatusPill(
            when (state.connection) {
                BridgeConnection.READY -> if (state.busy) "APPLYING" else "CONNECTED"
                BridgeConnection.CHECKING -> "CHECKING"
                BridgeConnection.UNAVAILABLE -> "USB SETUP"
            }
        )
    }
    Spacer(Modifier.height(10.dp))

    if (state.connection != BridgeConnection.READY) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF30291A)),
            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF705A30)),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(Modifier.padding(16.dp)) {
                Text("USB setup required", fontWeight = FontWeight.SemiBold, color = Warning)
                Spacer(Modifier.height(5.dp))
                Text(
                    "Connect this phone to a computer with USB debugging enabled, then run tools/enable-system-routing.sh. Setup is needed again after a reboot.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFFFE1B2),
                    lineHeight = 18.sp,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(onClick = onRefresh, enabled = state.connection != BridgeConnection.CHECKING) {
                    Text("Check connection")
                }
            }
        }
        state.message?.let {
            Spacer(Modifier.height(8.dp))
            MessageBanner(it, onDismiss)
        }
        return
    }

    state.message?.let {
        Spacer(Modifier.height(8.dp))
        MessageBanner(it, onDismiss)
    }

    Spacer(Modifier.height(14.dp))
    Text("MICROPHONE DEFAULT", style = MaterialTheme.typography.labelSmall, color = Muted,
        fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
    Text(state.inputPolicyLabel, style = MaterialTheme.typography.bodySmall, color = Teal300,
        modifier = Modifier.padding(top = 3.dp, bottom = 9.dp))
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DeviceOption(
            name = "Android automatic",
            detail = "Restore the pre-Micr preferences",
            selected = state.selectedInputKey == null && state.inputPolicyLabel == "System automatic",
            enabled = !state.busy && state.baselineAvailable,
            onClick = onRestoreInput,
        )
        state.inputs.forEach { endpoint ->
            DeviceOption(
                name = endpoint.displayName,
                detail = endpointDetail(endpoint),
                selected = state.selectedInputKey == endpoint.stableKey,
                enabled = !state.busy,
                onClick = { onInput(endpoint.id) },
            )
        }
    }

    Spacer(Modifier.height(20.dp))
    Text("MEDIA OUTPUT DEFAULT", style = MaterialTheme.typography.labelSmall, color = Muted,
        fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
    Text(state.outputPolicyLabel, style = MaterialTheme.typography.bodySmall,
        color = if (state.outputAvailable) Teal300 else Warning,
        modifier = Modifier.padding(top = 3.dp, bottom = 9.dp))
    if (state.outputAvailable) {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DeviceOption(
                name = "Android automatic",
                detail = "Restore the pre-Micr media preference",
                selected = state.selectedOutputKey == null,
                enabled = !state.busy && state.baselineAvailable,
                onClick = onRestoreOutput,
            )
            state.outputs.forEach { endpoint ->
                DeviceOption(
                    name = endpoint.displayName,
                    detail = endpointDetail(endpoint),
                    selected = state.selectedOutputKey == endpoint.stableKey,
                    enabled = !state.busy,
                    onClick = { onOutput(endpoint.id) },
                )
            }
        }
    }

    if (state.baselineAvailable) {
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onRestoreAll, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
            Text("Restore all original defaults")
        }
    }
}

private fun endpointDetail(endpoint: SystemEndpoint): String {
    val route = audioDeviceTypeName(endpoint.type)
    return if (endpoint.address.isBlank()) route else "$route · ${endpoint.address}"
}

@Composable
private fun PermissionNotice(onGrant: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF30291A)), shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Allow Nearby devices to show and route Bluetooth audio.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Color(0xFFFFE1B2))
            Spacer(Modifier.width(8.dp))
            FilledTonalButton(onClick = onGrant, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp)) { Text("Allow") }
        }
    }
}

@Composable
private fun MessageBanner(message: String, dismiss: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Navy800).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Mist)
        Text("Dismiss", color = Teal300, fontWeight = FontWeight.Medium,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = dismiss).padding(8.dp))
    }
}

@Composable
private fun DeviceSection(
    eyebrow: String,
    title: String,
    automaticDetail: String,
    devices: List<AudioEndpoint>,
    selectedKey: String?,
    enabled: Boolean,
    onSelected: (String?) -> Unit,
) {
    SectionHeading(eyebrow, title)
    Spacer(Modifier.height(10.dp))
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        DeviceOption(
            name = "Automatic",
            detail = automaticDetail,
            selected = selectedKey == null,
            enabled = enabled,
            onClick = { onSelected(null) },
        )
        devices.forEach { device ->
            DeviceOption(
                name = device.name,
                detail = device.detail,
                selected = selectedKey == device.stableKey,
                enabled = enabled,
                onClick = { onSelected(device.stableKey) },
            )
        }
        if (devices.isEmpty()) {
            Text("No audio endpoints reported by Android.", style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.padding(8.dp))
        }
    }
}

@Composable
private fun SectionHeading(eyebrow: String, title: String) {
    Text(eyebrow, style = MaterialTheme.typography.labelSmall, color = Teal300, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
    Spacer(Modifier.height(3.dp))
    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun DeviceOption(name: String, detail: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val borderColor = if (selected) Teal400 else Color(0xFF294955)
    val background = if (selected) Color(0xFF10363F) else Navy900
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(background)
            .border(1.dp, borderColor, RoundedCornerShape(15.dp))
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(22.dp).border(2.dp, if (selected) Teal400 else Muted, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Box(Modifier.size(12.dp).background(Teal400, CircleShape))
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium, color = if (enabled) Mist else Muted)
            Text(detail, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Text("SELECTED", style = MaterialTheme.typography.labelSmall, color = Teal300, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun RecordingPanel(state: MicrUiState, onRecord: () -> Unit, onStop: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Navy900), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (state.isRecording) "Recording" else "Microphone test", fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(formatTime(if (state.isRecording) state.elapsedMs else state.clipDurationMs), color = if (state.isRecording) Teal300 else Muted, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(13.dp))
            LinearProgressIndicator(
                progress = { if (state.isRecording) state.level.coerceAtLeast(0.015f) else 0f },
                modifier = Modifier.fillMaxWidth().height(9.dp).clip(CircleShape).semantics {
                    contentDescription = if (state.isRecording) "Microphone level ${state.levelDb.toInt()} decibels" else "Microphone level idle"
                },
                color = Teal400,
                trackColor = Navy700,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (state.isRecording) "Live level  ${state.levelDb.toInt()} dBFS" else "Record up to 10 seconds. The clip stays in memory.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
            ActiveRoute(
                label = if (state.isRecording) "Actual input" else "Last verified input",
                route = state.inputRoute,
                idleText = "Not tested yet",
                notice = if (state.isRecording) state.routeNotice else null,
                active = state.isRecording,
            )
            Spacer(Modifier.height(14.dp))
            if (state.isRecording) {
                OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) { Text("Stop recording") }
            } else {
                Button(onClick = onRecord, enabled = !state.isPlaying, modifier = Modifier.fillMaxWidth()) {
                    MicrophoneGlyph(Modifier.size(18.dp), Navy950)
                    Spacer(Modifier.width(8.dp))
                    Text(if (state.clipDurationMs > 0) "Record again" else "Start recording")
                }
            }
        }
    }
}

@Composable
private fun PlaybackPanel(state: MicrUiState, onPlay: () -> Unit, onTone: () -> Unit, onStop: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Navy900), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text("Speaker test", fontWeight = FontWeight.SemiBold)
            ActiveRoute(
                label = if (state.isPlaying) "Actual output" else "Last verified output",
                route = state.outputRoute,
                idleText = "Not tested yet",
                notice = if (state.isPlaying) state.routeNotice else null,
                active = state.isPlaying,
            )
            Spacer(Modifier.height(14.dp))
            if (state.isPlaying) {
                OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.isTone) "Stop tone" else "Stop playback")
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = onPlay, enabled = state.clipDurationMs > 0 && !state.isRecording, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp)) {
                        Text("Play clip", maxLines = 1)
                    }
                    FilledTonalButton(onClick = onTone, enabled = !state.isRecording, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp)) {
                        Text("Test tone", maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveRoute(label: String, route: String?, idleText: String, notice: String?, active: Boolean) {
    Spacer(Modifier.height(14.dp))
    HorizontalDivider(color = Color(0xFF24434D))
    Spacer(Modifier.height(11.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).background(if (active) Teal400 else Muted, CircleShape))
        Spacer(Modifier.width(8.dp))
        Text("$label: ", style = MaterialTheme.typography.bodySmall, color = Muted)
        Text(route ?: idleText, style = MaterialTheme.typography.bodySmall, color = if (route != null) Mist else Muted, fontWeight = FontWeight.Medium)
    }
    notice?.let {
        Spacer(Modifier.height(7.dp))
        Text(it, style = MaterialTheme.typography.bodySmall, color = Warning, lineHeight = 17.sp)
    }
}

@Composable
private fun SettingsPanel(openBluetooth: () -> Unit, openSound: () -> Unit) {
    SectionHeading("PHONE SETTINGS", "Adjust system routes")
    Spacer(Modifier.height(6.dp))
    Text("Pair devices and change Android’s phone-wide audio settings.", style = MaterialTheme.typography.bodySmall, color = Muted)
    Spacer(Modifier.height(12.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = openBluetooth, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) { Text("Bluetooth") }
        OutlinedButton(onClick = openSound, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)) { Text("Sound") }
    }
}

@Composable
private fun StatusPill(text: String) {
    Text(
        text,
        color = Teal300,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp,
        modifier = Modifier.clip(CircleShape).background(Color(0xFF12373D)).padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
private fun MicrophoneGlyph(modifier: Modifier, color: Color) {
    Canvas(modifier) {
        val stroke = size.minDimension * 0.095f
        drawRoundRect(
            color = color,
            topLeft = Offset(size.width * 0.34f, size.height * 0.08f),
            size = Size(size.width * 0.32f, size.height * 0.50f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.width * 0.16f),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(size.width * 0.20f, size.height * 0.27f),
            size = Size(size.width * 0.60f, size.height * 0.50f),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        drawLine(color, Offset(size.width * 0.5f, size.height * 0.77f), Offset(size.width * 0.5f, size.height * 0.92f), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.34f, size.height * 0.92f), Offset(size.width * 0.66f, size.height * 0.92f), stroke, StrokeCap.Round)
    }
}

private fun formatTime(milliseconds: Long): String {
    val totalSeconds = milliseconds.coerceAtLeast(0) / 1000.0
    return "%04.1f s".format(totalSeconds)
}

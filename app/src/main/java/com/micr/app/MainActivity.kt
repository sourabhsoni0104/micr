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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

class MainActivity : ComponentActivity() {
    private lateinit var controller: MicrAudioController
    private lateinit var routeBridge: SystemRouteBridge

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        controller = MicrAudioController(this)
        // Each launch starts on the phone defaults, so a test checks what other apps will get.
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

    MicrContent(
        state = state,
        route = routeState,
        needsBluetooth = needsBluetoothPermission,
        micBlocked = micPermissionDenied && !hasMicPermission,
        micNeedsSettings = micPermissionNeedsSettings,
        actions = MicrActions(
            pickMic = controller::selectInput,
            pickSpeaker = controller::selectOutput,
            record = {
                if (hasMicPermission) controller.startRecording()
                else if (micPermissionNeedsSettings) openAppSettings()
                else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            },
            stopRecording = controller::stopRecording,
            playClip = controller::playClip,
            playTone = controller::playTone,
            stopPlayback = controller::stopPlayback,
            dismissMessage = controller::clearMessage,
            allowBluetooth = { bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT) },
            applyInput = routeBridge::applyInput,
            applyOutput = routeBridge::applyOutput,
            restoreInput = routeBridge::restoreInput,
            restoreOutput = routeBridge::restoreOutput,
            restoreAll = routeBridge::restoreAll,
            checkSetup = routeBridge::refresh,
            dismissRouteMessage = routeBridge::clearMessage,
            openBluetooth = { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
            openSound = { context.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) },
        ),
    )
}

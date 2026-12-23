package com.micr.app

import android.media.AudioDeviceInfo
import java.util.Locale
import kotlin.math.ln
import kotlin.math.sqrt

enum class EndpointDirection { INPUT, OUTPUT }

data class AudioEndpoint(
    val stableKey: String,
    val name: String,
    val detail: String,
    val direction: EndpointDirection,
    val deviceId: Int,
)

data class SelectionResult(
    val selectedKey: String?,
    val wasReset: Boolean,
)

object DeviceSelectionPolicy {
    fun reconcile(savedKey: String?, availableKeys: Collection<String>): SelectionResult {
        if (savedKey.isNullOrBlank()) return SelectionResult(null, false)
        return if (savedKey in availableKeys) {
            SelectionResult(savedKey, false)
        } else {
            SelectionResult(null, true)
        }
    }

    fun stableKey(type: Int, productName: String?, address: String?): String {
        val product = productName.orEmpty().trim().lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ")
        val safeAddress = address.orEmpty().trim().lowercase(Locale.ROOT)
        return listOf(type.toString(), product, safeAddress).joinToString("|")
    }
}

/** Filters Android's internal capture plumbing that cannot be selected by an ordinary app. */
fun isSelectableAudioDevice(type: Int, direction: EndpointDirection): Boolean {
    val common = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_AUX_LINE,
        AudioDeviceInfo.TYPE_IP, AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC,
        AudioDeviceInfo.TYPE_HDMI_EARC, AudioDeviceInfo.TYPE_DOCK,
        AudioDeviceInfo.TYPE_DOCK_ANALOG, AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_MULTICHANNEL_GROUP,
    )
    return when (direction) {
        EndpointDirection.INPUT -> type == AudioDeviceInfo.TYPE_BUILTIN_MIC || type in common
        EndpointDirection.OUTPUT -> type in common || type in setOf(
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST,
        )
    }
}

object AudioLevelMath {
    /** RMS level normalized to 0..1, with a gentle square-root lift for quiet speech. */
    fun normalizedRms(samples: ShortArray, count: Int): Float {
        val safeCount = count.coerceAtMost(samples.size)
        if (safeCount <= 0) return 0f
        var sumSquares = 0.0
        for (index in 0 until safeCount) {
            val value = samples[index].toDouble() / Short.MAX_VALUE
            sumSquares += value * value
        }
        val rms = sqrt(sumSquares / safeCount)
        return sqrt(rms).toFloat().coerceIn(0f, 1f)
    }

    fun dbfs(samples: ShortArray, count: Int): Float {
        val safeCount = count.coerceAtMost(samples.size)
        if (safeCount <= 0) return -80f
        var sumSquares = 0.0
        for (index in 0 until safeCount) {
            val value = samples[index].toDouble() / Short.MAX_VALUE
            sumSquares += value * value
        }
        val rms = sqrt(sumSquares / safeCount)
        if (rms <= 0.0001) return -80f
        return (20.0 * ln(rms) / ln(10.0)).toFloat().coerceAtLeast(-80f)
    }
}

internal fun AudioDeviceInfo.toEndpoint(direction: EndpointDirection): AudioEndpoint {
    val product = runCatching { productName?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
    val addressValue = runCatching { address }.getOrDefault("")
    val typeName = audioDeviceTypeName(type)
    return AudioEndpoint(
        stableKey = DeviceSelectionPolicy.stableKey(type, product, addressValue),
        name = audioEndpointName(type, product, addressValue),
        detail = typeName,
        direction = direction,
        deviceId = id,
    )
}

/** Built-in parts report the phone's model code as their name, so they are named by where they are instead. */
internal fun audioEndpointName(type: Int, product: String?, address: String?): String {
    val place = address.orEmpty().trim().takeIf { text -> text.isNotEmpty() && text.all { it.isLetter() || it == ' ' } }
        ?.replaceFirstChar(Char::uppercaseChar)
    return when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> if (place == null) "Built-in microphone" else "$place microphone"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE ->
            audioDeviceTypeName(type)
        else -> product?.takeIf { it.isNotBlank() } ?: audioDeviceTypeName(type)
    }
}

internal fun audioEndpointDetail(typeName: String, address: String?): String {
    val exposedAddress = address.orEmpty().trim()
    if (exposedAddress.isEmpty()) return typeName
    return "$typeName · ${exposedAddress.replaceFirstChar(Char::uppercaseChar)}"
}

internal fun audioDeviceTypeName(type: Int): String = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Phone earpiece"
    AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in microphone"
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Built-in speaker"
    AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headphones"
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth headset"
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth audio"
    AudioDeviceInfo.TYPE_USB_DEVICE -> "USB audio device"
    AudioDeviceInfo.TYPE_USB_HEADSET -> "USB headset"
    AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB accessory"
    AudioDeviceInfo.TYPE_HDMI -> "HDMI"
    AudioDeviceInfo.TYPE_HDMI_ARC -> "HDMI ARC"
    AudioDeviceInfo.TYPE_HDMI_EARC -> "HDMI eARC"
    AudioDeviceInfo.TYPE_DOCK -> "Dock audio"
    AudioDeviceInfo.TYPE_DOCK_ANALOG -> "Analog dock audio"
    AudioDeviceInfo.TYPE_AUX_LINE -> "Auxiliary line"
    AudioDeviceInfo.TYPE_LINE_ANALOG -> "Analog line"
    AudioDeviceInfo.TYPE_LINE_DIGITAL -> "Digital line"
    AudioDeviceInfo.TYPE_TELEPHONY -> "Telephony audio"
    AudioDeviceInfo.TYPE_IP -> "Network audio device"
    AudioDeviceInfo.TYPE_BUS -> "Audio bus"
    AudioDeviceInfo.TYPE_HEARING_AID -> "Hearing aid"
    AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth LE headset"
    AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth LE speaker"
    AudioDeviceInfo.TYPE_BLE_BROADCAST -> "Bluetooth LE broadcast"
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> "Built-in speaker"
    AudioDeviceInfo.TYPE_MULTICHANNEL_GROUP -> "Multichannel audio"
    else -> "Audio device"
}

data class MicrUiState(
    val inputs: List<AudioEndpoint> = emptyList(),
    val outputs: List<AudioEndpoint> = emptyList(),
    val selectedInputKey: String? = null,
    val selectedOutputKey: String? = null,
    val isRecording: Boolean = false,
    val isPlaying: Boolean = false,
    val level: Float = 0f,
    val levelDb: Float = -80f,
    val elapsedMs: Long = 0,
    val clips: List<MicClip> = emptyList(),
    val liveWave: List<Float> = emptyList(),
    val playingKey: String? = null,
    val playProgress: Float = 0f,
    val toneSide: ToneSide? = null,
    val inputRoute: String? = null,
    val outputRoute: String? = null,
    val routeNotice: String? = null,
    val message: String? = null,
) {
    val connectedCount: Int get() = inputs.size + outputs.size
    val busy: Boolean get() = isRecording || isPlaying
}

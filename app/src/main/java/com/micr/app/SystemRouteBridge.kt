package com.micr.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class SystemEndpoint(
    val id: Int,
    val type: Int,
    val address: String,
    val product: String,
    val isInput: Boolean,
) {
    val stableKey: String get() = "$type|$address"
    val displayName: String get() {
        val addressLabel = address.trim().takeIf { it.isNotEmpty() }?.replaceFirstChar { it.uppercase() }
        val base = when {
            type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Built-in microphone"
            type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Built-in speaker"
            type == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Phone earpiece"
            product.isNotBlank() -> product
            else -> audioDeviceTypeName(type)
        }
        return if (addressLabel != null && !base.contains(addressLabel, ignoreCase = true)) "$base · $addressLabel" else base
    }
}

enum class BridgeConnection { CHECKING, READY, UNAVAILABLE }

data class SystemRouteUiState(
    val connection: BridgeConnection = BridgeConnection.CHECKING,
    val busy: Boolean = false,
    val inputs: List<SystemEndpoint> = emptyList(),
    val outputs: List<SystemEndpoint> = emptyList(),
    val selectedInputKey: String? = null,
    val selectedOutputKey: String? = null,
    val inputPolicyLabel: String = "System automatic",
    val outputPolicyLabel: String = "System automatic",
    val outputAvailable: Boolean = false,
    val baselineAvailable: Boolean = false,
    val message: String? = null,
)

class SystemRouteBridge(context: Context) {
    private val appContext = context.applicationContext
    private val key = loadOrCreateKey(appContext)
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val requestInFlight = AtomicBoolean(false)
    private var polling: ScheduledFuture<*>? = null
    private val mutableState = mutableStateOf(SystemRouteUiState())
    val state: State<SystemRouteUiState> = mutableState

    fun startPolling() {
        if (polling != null) return
        refresh()
        polling = executor.scheduleWithFixedDelay({ refreshInternal(silent = true) }, 4, 4, TimeUnit.SECONDS)
    }

    fun stopPolling() {
        polling?.cancel(false)
        polling = null
    }

    fun refresh() = refreshInternal(silent = false)

    fun applyInput(deviceId: Int) = mutate("applyInput", JSONObject().put("deviceId", deviceId), "Applying microphone…")
    fun applyOutput(deviceId: Int) = mutate("applyOutput", JSONObject().put("deviceId", deviceId), "Applying media output…")
    fun restoreInput() = mutate("restoreInput", JSONObject(), "Restoring microphone defaults…")
    fun restoreOutput() = mutate("restoreOutput", JSONObject(), "Restoring media output…")
    fun restoreAll() = mutate("restoreAll", JSONObject(), "Restoring system defaults…")

    fun clearMessage() {
        mutableState.value = mutableState.value.copy(message = null)
    }

    fun release() {
        stopPolling()
        executor.shutdownNow()
    }

    private fun refreshInternal(silent: Boolean) {
        if (!requestInFlight.compareAndSet(false, true)) return
        if (!silent) main.post { mutableState.value = mutableState.value.copy(connection = BridgeConnection.CHECKING) }
        executor.execute {
            try {
                val payload = SystemRouteClient.request(key, "inspect", "{}")
                val json = JSONObject(payload)
                if (!json.optBoolean("ok", false) || !hasInspectShape(json)) {
                    val message = json.optString("error", "The route helper returned incomplete policy state.")
                    main.post {
                        mutableState.value = mutableState.value.copy(
                            connection = BridgeConnection.UNAVAILABLE,
                            busy = false,
                            message = if (silent) mutableState.value.message ?: message else message,
                        )
                    }
                } else {
                    val parsed = parse(json, null)
                    main.post { mutableState.value = parsed }
                }
            } catch (error: Exception) {
                main.post {
                    mutableState.value = SystemRouteUiState(
                        connection = BridgeConnection.UNAVAILABLE,
                        message = if (silent) mutableState.value.message else friendlyError(error),
                    )
                }
            } finally {
                requestInFlight.set(false)
            }
        }
    }

    private fun mutate(operation: String, body: JSONObject, progress: String) {
        if (!requestInFlight.compareAndSet(false, true)) return
        main.post { mutableState.value = mutableState.value.copy(busy = true, message = progress) }
        executor.execute {
            try {
                val payload = SystemRouteClient.request(key, operation, body.toString())
                val json = JSONObject(payload)
                val operationMessage = if (json.optBoolean("ok", false)) {
                    when (operation) {
                        "applyInput" -> "System microphone preference applied."
                        "applyOutput" -> "System media output preference applied."
                        else -> "System routing preference restored."
                    }
                } else json.optString("error", "Android declined the routing change.")
                if (json.has("inputs")) {
                    val parsed = parse(json, operationMessage)
                    main.post { mutableState.value = parsed }
                } else {
                    main.post {
                        mutableState.value = mutableState.value.copy(
                            connection = BridgeConnection.READY,
                            busy = false,
                            message = operationMessage,
                        )
                    }
                }
            } catch (error: Exception) {
                main.post {
                    mutableState.value = mutableState.value.copy(
                        connection = BridgeConnection.UNAVAILABLE,
                        busy = false,
                        message = friendlyError(error),
                    )
                }
            } finally {
                requestInFlight.set(false)
            }
        }
    }

    private fun parse(json: JSONObject, operationMessage: String?): SystemRouteUiState {
        val inputs = endpoints(json.optJSONArray("inputs"), true)
        val outputs = endpoints(json.optJSONArray("outputs"), false)
        val capture = json.optJSONObject("capturePresets")
        val inputKeys = mutableListOf<String>()
        var hasEmptyInput = false
        var hasUnknownInput = false
        if (capture != null) {
            capture.keys().forEach { key ->
                val value = capture.opt(key)
                if (value is JSONArray) {
                    if (value.length() == 0) hasEmptyInput = true
                    else attributeKey(value.optJSONObject(0))?.let(inputKeys::add)
                } else hasUnknownInput = true
            }
        }
        val uniformInput = inputKeys.distinct().singleOrNull()?.takeIf { !hasEmptyInput }
        val inputLabel = when {
            hasUnknownInput && inputKeys.isEmpty() -> "Policy unavailable"
            inputKeys.isEmpty() -> "System automatic"
            uniformInput != null -> inputs.firstOrNull { it.stableKey == uniformInput }?.displayName ?: "Custom device"
            else -> "Mixed by audio category"
        }

        val media = json.optJSONObject("mediaStrategy")
        val mediaAvailable = media?.optBoolean("available", false) == true
        val preferredOutput = media?.optJSONArray("preferred")
        val outputKey = if (preferredOutput != null && preferredOutput.length() > 0) {
            attributeKey(preferredOutput.optJSONObject(0))
        } else null
        val outputLabel = when {
            outputKey != null -> outputs.firstOrNull { it.stableKey == outputKey }?.displayName
                ?: "Preferred device unavailable · $outputKey"
            mediaAvailable -> "System automatic"
            else -> "Not supported on this build"
        }

        return SystemRouteUiState(
            connection = BridgeConnection.READY,
            busy = false,
            inputs = inputs,
            outputs = outputs,
            selectedInputKey = uniformInput,
            selectedOutputKey = outputKey,
            inputPolicyLabel = inputLabel,
            outputPolicyLabel = outputLabel,
            outputAvailable = mediaAvailable,
            baselineAvailable = json.optBoolean("baselineAvailable", false),
            message = operationMessage,
        )
    }

    private fun hasInspectShape(json: JSONObject): Boolean =
        json.optJSONArray("inputs") != null &&
            json.optJSONArray("outputs") != null &&
            json.optJSONObject("capturePresets") != null &&
            json.optJSONObject("mediaStrategy") != null

    private fun endpoints(array: JSONArray?, input: Boolean): List<SystemEndpoint> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(SystemEndpoint(
                    id = item.optInt("id", -1),
                    type = item.optInt("type", 0),
                    address = item.optString("address", ""),
                    product = item.optString("product", ""),
                    isInput = input,
                ))
            }
        }.filter { it.id >= 0 }.sortedWith(compareBy<SystemEndpoint> { !it.displayName.startsWith("Built-in") }.thenBy { it.displayName })
    }

    private fun attributeKey(value: JSONObject?): String? {
        if (value == null) return null
        return "${value.optInt("type", -1)}|${value.optString("address", "")}".takeIf { !it.startsWith("-1|") }
    }

    private fun friendlyError(error: Exception): String = when (error) {
        is SecurityException -> "An outdated route helper answered. Reboot the phone, then run USB setup again."
        else -> "USB setup required. Start system routing again after this phone reboots."
    }

    companion object {
        private fun loadOrCreateKey(context: Context): ByteArray {
            val file = File(context.noBackupFilesDir, "route-key")
            if (file.isFile) return SystemRouteClient.decodeKey(file.readText())
            val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
            val encoded = Base64.getEncoder().encodeToString(bytes)
            val temp = File(context.noBackupFilesDir, "route-key.tmp")
            temp.writeText(encoded)
            if (!temp.renameTo(file)) {
                temp.delete()
                throw IllegalStateException("Could not create route key")
            }
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
            return bytes
        }
    }
}

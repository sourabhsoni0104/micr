package com.micr.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

class MicrAudioController(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val preferences = appContext.getSharedPreferences("device_preferences", Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioExecutor = Executors.newSingleThreadExecutor()
    private val operationActive = AtomicBoolean(false)
    private val recordingFlag = AtomicBoolean(false)
    private val playbackFlag = AtomicBoolean(false)
    private val mutableState = mutableStateOf(
        MicrUiState(
            selectedInputKey = preferences.getString(INPUT_KEY, null),
            selectedOutputKey = preferences.getString(OUTPUT_KEY, null),
        )
    )

    val state: State<MicrUiState> = mutableState

    @Volatile private var activeRecord: AudioRecord? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var operationStopMessage: String? = null

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .setOnAudioFocusChangeListener({ change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
                change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK
            ) {
                mainHandler.post { stopEverything("Audio stopped because another app needed audio.") }
            }
        }, mainHandler)
        .build()

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = refreshDevices()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = refreshDevices()
    }

    init {
        audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler)
        refreshDevices()
    }

    fun refreshDevices() {
        val oldState = mutableState.value
        val inputRead = readDevices(AudioManager.GET_DEVICES_INPUTS, EndpointDirection.INPUT)
        val outputRead = readDevices(AudioManager.GET_DEVICES_OUTPUTS, EndpointDirection.OUTPUT)
        val inputs = inputRead ?: oldState.inputs
        val outputs = outputRead ?: oldState.outputs
        val inputResult = if (inputRead == null) SelectionResult(oldState.selectedInputKey, false)
            else DeviceSelectionPolicy.reconcile(oldState.selectedInputKey, inputs.map { it.stableKey })
        val outputResult = if (outputRead == null) SelectionResult(oldState.selectedOutputKey, false)
            else DeviceSelectionPolicy.reconcile(oldState.selectedOutputKey, outputs.map { it.stableKey })

        if (inputResult.wasReset) preferences.edit().remove(INPUT_KEY).apply()
        if (outputResult.wasReset) preferences.edit().remove(OUTPUT_KEY).apply()

        mutableState.value = oldState.copy(
            inputs = inputs,
            outputs = outputs,
            selectedInputKey = inputResult.selectedKey,
            selectedOutputKey = outputResult.selectedKey,
            message = when {
                inputRead == null || outputRead == null -> "Some device details are unavailable. Allow Nearby devices and try again."
                inputResult.wasReset || outputResult.wasReset -> "The device you were testing disconnected. Micr went back to the phone default."
                else -> oldState.message
            },
        )
        if ((inputResult.wasReset && recordingFlag.get()) ||
            (outputResult.wasReset && playbackFlag.get())
        ) {
            stopEverything("The device you were testing disconnected, so the test stopped.")
        }
    }

    private fun readDevices(flags: Int, direction: EndpointDirection): List<AudioEndpoint>? =
        runCatching {
            audioManager.getDevices(flags)
                .filter { isSelectableAudioDevice(it.type, direction) }
                .map { it.toEndpoint(direction) }
                .distinctBy { it.stableKey }
                .sortedWith(compareBy<AudioEndpoint> { !it.detail.contains("Built-in") }.thenBy { it.name })
        }.getOrNull()

    fun selectInput(stableKey: String?) {
        if (operationActive.get()) return
        preferences.edit().apply {
            if (stableKey == null) remove(INPUT_KEY) else putString(INPUT_KEY, stableKey)
        }.apply()
        mutableState.value = mutableState.value.copy(
            selectedInputKey = stableKey,
            inputRoute = null,
            routeNotice = null,
            message = null,
        )
    }

    fun selectOutput(stableKey: String?) {
        if (operationActive.get()) return
        preferences.edit().apply {
            if (stableKey == null) remove(OUTPUT_KEY) else putString(OUTPUT_KEY, stableKey)
        }.apply()
        mutableState.value = mutableState.value.copy(
            selectedOutputKey = stableKey,
            outputRoute = null,
            routeNotice = null,
            message = null,
        )
    }

    fun startRecording() {
        if (!operationActive.compareAndSet(false, true)) return
        recordingFlag.set(true)
        operationStopMessage = null
        val focusResult = audioManager.requestAudioFocus(focusRequest)
        if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            recordingFlag.set(false)
            operationActive.set(false)
            mutableState.value = mutableState.value.copy(message = "Another app is using audio. Try again in a moment.")
            return
        }
        val selectedKey = mutableState.value.selectedInputKey
        mutableState.value = mutableState.value.copy(
            isRecording = true,
            elapsedMs = 0,
            liveWave = emptyList(),
            level = 0f,
            levelDb = -80f,
            inputRoute = null,
            routeNotice = null,
            message = null,
        )

        audioExecutor.execute {
            if (!recordingFlag.get()) {
                completeAbortedRecording()
                return@execute
            }
            val sampleRate = SAMPLE_RATE
            val minimumBuffer = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minimumBuffer <= 0) {
                finishRecordingWithError("This device could not provide a compatible microphone format.")
                return@execute
            }

            val bufferSize = max(minimumBuffer * 2, 4096)
            val recorder = try {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferSize)
                    .build()
            } catch (error: SecurityException) {
                finishRecordingWithError("Microphone permission is required to record.")
                return@execute
            } catch (error: Exception) {
                finishRecordingWithError("Could not open the microphone: ${error.safeMessage()}")
                return@execute
            }

            activeRecord = recorder
            val preferred = findDevice(selectedKey, AudioManager.GET_DEVICES_INPUTS)
            val preferenceAccepted = selectedKey == null ||
                (preferred != null && runCatching { recorder.setPreferredDevice(preferred) }.getOrDefault(false))
            val routingListener = AudioRouting.OnRoutingChangedListener { router ->
                postInputRoute(router.routedDevice, selectedKey, preferenceAccepted)
            }
            recorder.addOnRoutingChangedListener(routingListener, mainHandler)
            val allSamples = ShortArray(sampleRate * MAX_RECORDING_SECONDS)
            val readBuffer = ShortArray(bufferSize / 2)
            var written = 0
            val startedAt = System.nanoTime()
            var completionMessage: String? = null
            var completedClip: MicClip? = null
            var heardThrough: AudioDeviceInfo? = null

            try {
                if (!recordingFlag.get()) return@execute
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("Microphone initialization failed")
                }
                recorder.startRecording()
                if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw IllegalStateException("Microphone did not start")
                }
                postInputRoute(recorder.routedDevice, selectedKey, preferenceAccepted)

                while (recordingFlag.get() && written < allSamples.size) {
                    val requested = minOf(readBuffer.size, allSamples.size - written)
                    val count = recorder.read(readBuffer, 0, requested, AudioRecord.READ_BLOCKING)
                    if (count > 0) {
                        readBuffer.copyInto(allSamples, written, 0, count)
                        written += count
                        val elapsed = (System.nanoTime() - startedAt) / 1_000_000L
                        val level = AudioLevelMath.normalizedRms(readBuffer, count)
                        val db = AudioLevelMath.dbfs(readBuffer, count)
                        mainHandler.post {
                            if (recordingFlag.get()) {
                                mutableState.value = mutableState.value.copy(
                                    elapsedMs = elapsed.coerceAtMost(MAX_RECORDING_SECONDS * 1000L),
                                    level = level,
                                    levelDb = db,
                                    liveWave = mutableState.value.liveWave + level,
                                )
                            }
                        }
                        recorder.routedDevice?.let { heardThrough = it }
                        postInputRoute(recorder.routedDevice, selectedKey, preferenceAccepted)
                    } else if (count < 0 && recordingFlag.get()) {
                        throw IllegalStateException("Audio capture failed ($count)")
                    } else if (count < 0) {
                        break
                    }
                }
                if (written > 0) {
                    val samples = allSamples.copyOf(written)
                    val endpoint = heardThrough?.toEndpoint(EndpointDirection.INPUT)
                    completedClip = MicClip(
                        key = endpoint?.stableKey ?: "unknown",
                        name = endpoint?.routeLabel() ?: "Unknown microphone",
                        samples = samples,
                        durationMs = written * 1000L / sampleRate,
                        waveform = ClipAnalysis.waveform(samples, WAVEFORM_SLICES),
                        report = ClipAnalysis.report(samples, sampleRate),
                    )
                }
                if (written == 0) completionMessage = "Nothing was recorded. Try again."
            } catch (error: Exception) {
                if (recordingFlag.get()) completionMessage = "Recording stopped: ${error.safeMessage()}"
            } finally {
                recordingFlag.set(false)
                recorder.removeOnRoutingChangedListener(routingListener)
                runCatching { if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop() }
                recorder.release()
                activeRecord = null
                abandonAudioFocus()
                val stoppedMessage = operationStopMessage
                operationStopMessage = null
                mainHandler.post {
                    val current = mutableState.value
                    mutableState.value = current.copy(
                        isRecording = false,
                        level = 0f,
                        levelDb = -80f,
                        clips = completedClip?.let { ClipAnalysis.keep(current.clips, it) } ?: current.clips,
                        message = stoppedMessage ?: completionMessage ?: current.message,
                    )
                    operationActive.set(false)
                }
            }
        }
    }

    fun stopRecording() {
        if (!recordingFlag.getAndSet(false)) return
        runCatching { activeRecord?.stop() }
    }

    fun playClip(key: String) {
        val clip = mutableState.value.clips.firstOrNull { it.key == key } ?: return
        startPlayback(clip.samples, clipKey = key, side = null)
    }

    fun playTone(side: ToneSide) {
        startPlayback(TestTone.stereo(side, SAMPLE_RATE, TONE_DURATION_MS, TONE_FREQUENCY), clipKey = null, side = side)
    }

    /** A tone has two channels, a recorded clip has one. */
    private fun startPlayback(samples: ShortArray, clipKey: String?, side: ToneSide?) {
        val isTone = side != null
        val channels = if (isTone) 2 else 1
        val channelMask = if (isTone) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val frames = samples.size / channels
        if (!operationActive.compareAndSet(false, true)) return
        playbackFlag.set(true)
        operationStopMessage = null
        val selectedKey = mutableState.value.selectedOutputKey
        val focusResult = audioManager.requestAudioFocus(focusRequest)
        if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            playbackFlag.set(false)
            operationActive.set(false)
            mutableState.value = mutableState.value.copy(message = "Another app is using audio. Try again in a moment.")
            return
        }
        mutableState.value = mutableState.value.copy(
            isPlaying = true,
            toneSide = side,
            playingKey = clipKey,
            playProgress = 0f,
            outputRoute = null,
            routeNotice = null,
            message = null,
        )

        audioExecutor.execute {
            if (!playbackFlag.get()) {
                completeAbortedPlayback()
                return@execute
            }
            val minimumBuffer = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(if (isTone) AudioAttributes.CONTENT_TYPE_SONIFICATION else AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(channelMask)
                            .build()
                    )
                    .setBufferSizeInBytes(max(minimumBuffer, 4096))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (error: Exception) {
                finishPlaybackWithError("Could not open the selected output: ${error.safeMessage()}")
                return@execute
            }
            activeTrack = track
            val preferred = findDevice(selectedKey, AudioManager.GET_DEVICES_OUTPUTS)
            val preferenceAccepted = selectedKey == null ||
                (preferred != null && runCatching { track.setPreferredDevice(preferred) }.getOrDefault(false))
            val routingListener = AudioRouting.OnRoutingChangedListener { router ->
                postOutputRoute(router.routedDevice, selectedKey, preferenceAccepted)
            }
            track.addOnRoutingChangedListener(routingListener, mainHandler)
            var completionMessage: String? = null

            try {
                if (!playbackFlag.get()) return@execute
                if (track.state != AudioTrack.STATE_INITIALIZED) throw IllegalStateException("Output initialization failed")
                track.play()
                postOutputRoute(track.routedDevice, selectedKey, preferenceAccepted)
                var offset = 0
                while (playbackFlag.get() && offset < samples.size) {
                    val requested = minOf(PLAYBACK_CHUNK_SAMPLES, samples.size - offset)
                    val count = track.write(samples, offset, requested, AudioTrack.WRITE_BLOCKING)
                    if (count > 0) offset += count
                    else if (count < 0 && playbackFlag.get()) throw IllegalStateException("Audio output failed ($count)")
                    else if (count < 0) break
                    postOutputRoute(track.routedDevice, selectedKey, preferenceAccepted)
                    postProgress(track.playbackHeadPosition, frames)
                }
                if (playbackFlag.get()) {
                    val deadline = System.nanoTime() + (frames * 1000L / SAMPLE_RATE + 500L) * 1_000_000L
                    while (playbackFlag.get() && track.playbackHeadPosition < frames && System.nanoTime() < deadline) {
                        postProgress(track.playbackHeadPosition, frames)
                        Thread.sleep(20)
                    }
                }
            } catch (error: Exception) {
                if (playbackFlag.get()) completionMessage = "Playback stopped: ${error.safeMessage()}"
            } finally {
                playbackFlag.set(false)
                track.removeOnRoutingChangedListener(routingListener)
                runCatching { track.pause() }
                runCatching { track.flush() }
                track.release()
                activeTrack = null
                abandonAudioFocus()
                val stoppedMessage = operationStopMessage
                operationStopMessage = null
                mainHandler.post {
                    mutableState.value = mutableState.value.copy(
                        isPlaying = false,
                        toneSide = null,
                        playingKey = null,
                        message = stoppedMessage ?: completionMessage ?: mutableState.value.message,
                    )
                    operationActive.set(false)
                }
            }
        }
    }

    fun stopPlayback() {
        if (!playbackFlag.getAndSet(false)) return
        runCatching { activeTrack?.pause() }
        runCatching { activeTrack?.flush() }
    }

    fun stopEverything(message: String? = null) {
        if (message != null && operationActive.get()) operationStopMessage = message
        stopRecording()
        stopPlayback()
        mutableState.value = mutableState.value.copy(
            level = 0f,
            levelDb = -80f,
            message = message ?: mutableState.value.message,
        )
    }

    fun clearMessage() {
        mutableState.value = mutableState.value.copy(message = null)
    }

    fun release() {
        stopEverything()
        abandonAudioFocus()
        operationActive.set(false)
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        audioExecutor.shutdownNow()
    }

    private fun postProgress(position: Int, frames: Int) {
        val progress = (position.toFloat() / frames.coerceAtLeast(1)).coerceIn(0f, 1f)
        mainHandler.post {
            if (playbackFlag.get()) mutableState.value = mutableState.value.copy(playProgress = progress)
        }
    }

    private fun findDevice(stableKey: String?, flags: Int): AudioDeviceInfo? {
        if (stableKey == null) return null
        return runCatching {
            audioManager.getDevices(flags).firstOrNull {
                DeviceSelectionPolicy.stableKey(it.type, it.productName?.toString(), runCatching { it.address }.getOrDefault("")) == stableKey
            }
        }.getOrNull()
    }

    private fun postInputRoute(actual: AudioDeviceInfo?, requestedKey: String?, accepted: Boolean) {
        val actualEndpoint = actual?.toEndpoint(EndpointDirection.INPUT)
        val notice = routeNotice(requestedKey, actualEndpoint, accepted)
        mainHandler.post {
            if (recordingFlag.get()) {
                mutableState.value = mutableState.value.copy(
                    inputRoute = actualEndpoint?.routeLabel() ?: "Finding out…",
                    routeNotice = notice,
                )
            }
        }
    }

    private fun postOutputRoute(actual: AudioDeviceInfo?, requestedKey: String?, accepted: Boolean) {
        val actualEndpoint = actual?.toEndpoint(EndpointDirection.OUTPUT)
        val notice = routeNotice(requestedKey, actualEndpoint, accepted)
        mainHandler.post {
            if (playbackFlag.get()) {
                mutableState.value = mutableState.value.copy(
                    outputRoute = actualEndpoint?.routeLabel() ?: "Finding out…",
                    routeNotice = notice,
                )
            }
        }
    }

    private fun routeNotice(requestedKey: String?, actual: AudioEndpoint?, accepted: Boolean): String? {
        if (requestedKey == null) return null
        if (!accepted) return "Android declined the requested device; the system chose the active route."
        if (actual != null && actual.stableKey != requestedKey) {
            return "Android routed audio through ${actual.name} instead of the requested device."
        }
        return null
    }

    private fun AudioEndpoint.routeLabel(): String =
        if (name == detail || detail == "Built-in microphone") name else "$name ($detail)"

    private fun finishRecordingWithError(message: String) {
        recordingFlag.set(false)
        abandonAudioFocus()
        mainHandler.post {
            mutableState.value = mutableState.value.copy(
                isRecording = false,
                level = 0f,
                levelDb = -80f,
                message = message,
            )
            operationActive.set(false)
        }
    }

    private fun completeAbortedRecording() {
        recordingFlag.set(false)
        abandonAudioFocus()
        val stoppedMessage = operationStopMessage
        operationStopMessage = null
        mainHandler.post {
            mutableState.value = mutableState.value.copy(
                isRecording = false,
                level = 0f,
                levelDb = -80f,
                message = stoppedMessage ?: mutableState.value.message,
            )
            operationActive.set(false)
        }
    }

    private fun completeAbortedPlayback() {
        playbackFlag.set(false)
        abandonAudioFocus()
        val stoppedMessage = operationStopMessage
        operationStopMessage = null
        mainHandler.post {
            mutableState.value = mutableState.value.copy(
                isPlaying = false,
                toneSide = null,
                playingKey = null,
                message = stoppedMessage ?: mutableState.value.message,
            )
            operationActive.set(false)
        }
    }

    private fun finishPlaybackWithError(message: String) {
        playbackFlag.set(false)
        abandonAudioFocus()
        mainHandler.post {
            mutableState.value = mutableState.value.copy(
                isPlaying = false,
                toneSide = null,
                playingKey = null,
                message = message,
            )
            operationActive.set(false)
        }
    }

    private fun abandonAudioFocus() {
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    private fun Throwable.safeMessage(): String = message?.take(120) ?: javaClass.simpleName

    companion object {
        private const val INPUT_KEY = "selected_input"
        private const val OUTPUT_KEY = "selected_output"
        private const val SAMPLE_RATE = 16_000
        private const val WAVEFORM_SLICES = 72
        private const val MAX_RECORDING_SECONDS = 10
        private const val TONE_DURATION_MS = 850
        private const val TONE_FREQUENCY = 660.0
        private const val PLAYBACK_CHUNK_SAMPLES = 1024
    }
}

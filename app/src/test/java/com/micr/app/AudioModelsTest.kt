package com.micr.app

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioModelsTest {
    @Test fun `selection survives device id churn because stable key excludes id`() {
        val first = DeviceSelectionPolicy.stableKey(7, "  Studio   Mic ", "AA:BB")
        val reconnected = DeviceSelectionPolicy.stableKey(7, "studio mic", "aa:bb")
        assertEquals(first, reconnected)
    }

    @Test fun `same product microphones remain distinct by physical address`() {
        val bottom = DeviceSelectionPolicy.stableKey(15, "Built-in microphone", "bottom")
        val back = DeviceSelectionPolicy.stableKey(15, "Built-in microphone", "back")
        assertFalse(bottom == back)
    }

    @Test fun `actual route detail includes exposed physical address`() {
        assertEquals("Built-in microphone · Back", audioEndpointDetail("Built-in microphone", " back "))
        assertEquals("Built-in speaker", audioEndpointDetail("Built-in speaker", ""))
    }

    @Test fun `missing selected device falls back to automatic`() {
        val result = DeviceSelectionPolicy.reconcile("usb|mic|port", listOf("built-in"))
        assertNull(result.selectedKey)
        assertTrue(result.wasReset)
    }

    @Test fun `automatic selection stays automatic`() {
        val result = DeviceSelectionPolicy.reconcile(null, listOf("anything"))
        assertNull(result.selectedKey)
        assertFalse(result.wasReset)
    }

    @Test fun `silence level is zero and floor db`() {
        val silence = ShortArray(32)
        assertEquals(0f, AudioLevelMath.normalizedRms(silence, silence.size), 0.0001f)
        assertEquals(-80f, AudioLevelMath.dbfs(silence, silence.size), 0.0001f)
    }

    @Test fun `empty buffer is handled even when count is positive`() {
        assertEquals(0f, AudioLevelMath.normalizedRms(ShortArray(0), 8), 0.0001f)
        assertEquals(-80f, AudioLevelMath.dbfs(ShortArray(0), 8), 0.0001f)
    }

    @Test fun `full scale signal has normalized level one`() {
        val signal = ShortArray(16) { Short.MAX_VALUE }
        assertEquals(1f, AudioLevelMath.normalizedRms(signal, signal.size), 0.001f)
        assertEquals(0f, AudioLevelMath.dbfs(signal, signal.size), 0.01f)
    }

    @Test fun `internal capture plumbing is not offered as a microphone`() {
        assertFalse(isSelectableAudioDevice(AudioDeviceInfo.TYPE_TELEPHONY, EndpointDirection.INPUT))
        assertFalse(isSelectableAudioDevice(AudioDeviceInfo.TYPE_REMOTE_SUBMIX, EndpointDirection.INPUT))
        assertFalse(isSelectableAudioDevice(AudioDeviceInfo.TYPE_UNKNOWN, EndpointDirection.INPUT))
        assertFalse(isSelectableAudioDevice(AudioDeviceInfo.TYPE_BUS, EndpointDirection.INPUT))
        assertTrue(isSelectableAudioDevice(AudioDeviceInfo.TYPE_BUILTIN_MIC, EndpointDirection.INPUT))
        assertTrue(isSelectableAudioDevice(AudioDeviceInfo.TYPE_USB_HEADSET, EndpointDirection.INPUT))
        assertFalse(isSelectableAudioDevice(AudioDeviceInfo.TYPE_TELEPHONY, EndpointDirection.OUTPUT))
        assertTrue(isSelectableAudioDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, EndpointDirection.OUTPUT))
        assertTrue(isSelectableAudioDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, EndpointDirection.OUTPUT))
    }
}

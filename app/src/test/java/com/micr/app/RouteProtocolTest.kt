package com.micr.app

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteProtocolTest {
    private val key = ByteArray(32) { index -> index.toByte() }
    private val clientNonce = ByteArray(32) { 0x11 }
    private val serverNonce = ByteArray(32) { 0x22 }

    @Test fun `same authenticated transcript produces same proof`() {
        val first = RouteProtocol.mac(key, "server", clientNonce, serverNonce)
        val second = RouteProtocol.mac(key, "server", clientNonce, serverNonce)
        assertArrayEquals(first, second)
        assertTrue(RouteProtocol.constantTimeEquals(first, second))
    }

    @Test fun `proof fails after command body changes`() {
        val original = RouteProtocol.mac(
            key, "client", clientNonce, serverNonce,
            RouteProtocol.utf8("applyInput"), RouteProtocol.utf8("{\"deviceId\":14}"),
        )
        val changed = RouteProtocol.mac(
            key, "client", clientNonce, serverNonce,
            RouteProtocol.utf8("applyInput"), RouteProtocol.utf8("{\"deviceId\":15}"),
        )
        assertFalse(RouteProtocol.constantTimeEquals(original, changed))
    }

    @Test fun `server and client proof domains cannot be replayed`() {
        val server = RouteProtocol.mac(key, "server", clientNonce, serverNonce)
        val client = RouteProtocol.mac(key, "client", clientNonce, serverNonce)
        assertFalse(RouteProtocol.constantTimeEquals(server, client))
    }

    @Test fun `proof from another key is rejected`() {
        val expected = RouteProtocol.mac(key, "server", clientNonce, serverNonce)
        val wrongKey = ByteArray(32) { index -> (index + 1).toByte() }
        val supplied = RouteProtocol.mac(wrongKey, "server", clientNonce, serverNonce)
        assertFalse(RouteProtocol.constantTimeEquals(expected, supplied))
    }

    @Test fun `oversized frames are rejected before writing`() {
        val output = DataOutputStream(ByteArrayOutputStream())
        try {
            RouteProtocol.writeFrame(output, ByteArray(RouteProtocol.MAX_FRAME_BYTES + 1))
            fail("Expected oversized frame rejection")
        } catch (expected: java.io.IOException) {
            assertTrue(expected.message.orEmpty().contains("too large"))
        }
    }
}

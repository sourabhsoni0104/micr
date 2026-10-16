package com.micr.app;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Shared, length-delimited authentication primitives for the localhost route bridge. */
public final class RouteProtocol {
    public static final int PORT = 38427;
    public static final int MAX_FRAME_BYTES = 32 * 1024;
    public static final int NONCE_BYTES = 32;
    public static final String KEY_PATH = "/data/local/tmp/micr-route.key";
    public static final String BASELINE_PATH = "/data/local/tmp/micr-route-baseline.json";

    private RouteProtocol() {}

    public static byte[] randomNonce() {
        byte[] value = new byte[NONCE_BYTES];
        new SecureRandom().nextBytes(value);
        return value;
    }

    public static byte[] mac(byte[] key, String label, byte[]... fields)
            throws GeneralSecurityException {
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(key, "HmacSHA256"));
        updatePart(hmac, label.getBytes(StandardCharsets.UTF_8));
        for (byte[] field : fields) updatePart(hmac, field);
        return hmac.doFinal();
    }

    public static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    public static boolean constantTimeEquals(byte[] expected, byte[] actual) {
        return MessageDigest.isEqual(expected, actual);
    }

    public static void writeFrame(DataOutputStream output, byte[] value) throws IOException {
        if (value.length > MAX_FRAME_BYTES) throw new IOException("Frame too large");
        output.writeInt(value.length);
        output.write(value);
        output.flush();
    }

    public static void writeString(DataOutputStream output, String value) throws IOException {
        writeFrame(output, utf8(value));
    }

    public static byte[] readFrame(DataInputStream input) throws IOException {
        int length;
        try {
            length = input.readInt();
        } catch (EOFException error) {
            throw new IOException("Connection closed", error);
        }
        if (length < 0 || length > MAX_FRAME_BYTES) throw new IOException("Invalid frame length " + length);
        byte[] value = new byte[length];
        input.readFully(value);
        return value;
    }

    public static String readString(DataInputStream input) throws IOException {
        return new String(readFrame(input), StandardCharsets.UTF_8);
    }

    private static void updatePart(Mac mac, byte[] value) {
        mac.update((byte) (value.length >>> 24));
        mac.update((byte) (value.length >>> 16));
        mac.update((byte) (value.length >>> 8));
        mac.update((byte) value.length);
        mac.update(value);
    }
}

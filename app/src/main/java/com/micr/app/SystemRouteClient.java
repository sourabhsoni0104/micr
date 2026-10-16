package com.micr.app;

import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.Base64;

/** Authenticated one-request client used by both the Android UI and the shell bootstrap CLI. */
public final class SystemRouteClient {
    private SystemRouteClient() {}

    public static String request(byte[] key, String operation, String body) throws Exception {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), RouteProtocol.PORT), 2000);
            socket.setSoTimeout(5000);
            DataInputStream input = new DataInputStream(socket.getInputStream());
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            byte[] clientNonce = RouteProtocol.randomNonce();
            RouteProtocol.writeFrame(output, clientNonce);

            byte[] serverNonce = RouteProtocol.readFrame(input);
            byte[] serverProof = RouteProtocol.readFrame(input);
            if (serverNonce.length != RouteProtocol.NONCE_BYTES || serverProof.length != 32) {
                throw new SecurityException("Invalid route helper challenge");
            }
            byte[] expectedServerProof = RouteProtocol.mac(key, "server", clientNonce, serverNonce);
            if (!RouteProtocol.constantTimeEquals(expectedServerProof, serverProof)) {
                throw new SecurityException("Route helper authentication failed");
            }

            byte[] operationBytes = RouteProtocol.utf8(operation);
            byte[] bodyBytes = RouteProtocol.utf8(body);
            byte[] requestProof = RouteProtocol.mac(
                    key, "client", clientNonce, serverNonce, operationBytes, bodyBytes);
            RouteProtocol.writeFrame(output, operationBytes);
            RouteProtocol.writeFrame(output, bodyBytes);
            RouteProtocol.writeFrame(output, requestProof);

            byte[] payload = RouteProtocol.readFrame(input);
            byte[] responseProof = RouteProtocol.readFrame(input);
            if (responseProof.length != 32) throw new SecurityException("Invalid route helper response proof");
            byte[] expectedResponseProof = RouteProtocol.mac(
                    key, "response", clientNonce, serverNonce, payload);
            if (!RouteProtocol.constantTimeEquals(expectedResponseProof, responseProof)) {
                throw new SecurityException("Route helper response authentication failed");
            }
            return new String(payload, java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    public static byte[] decodeKey(String base64) {
        byte[] key = Base64.getDecoder().decode(base64.trim());
        if (key.length != 32) throw new IllegalArgumentException("Route key must be 256 bits");
        return key;
    }

    /** app_process CLI used by enable-system-routing.sh to authenticate setup and stop. */
    public static void main(String[] args) {
        int exitCode = 0;
        try {
            if (args.length == 0) throw new IllegalArgumentException(usage());
            String operation = args[0];
            String body;
            if ("applyInput".equals(operation) || "applyOutput".equals(operation)) {
                if (args.length != 2) throw new IllegalArgumentException(usage());
                int deviceId = Integer.parseInt(args[1]);
                if (deviceId < 0) throw new IllegalArgumentException("Device ID must be non-negative");
                body = "{\"deviceId\":" + deviceId + "}";
            } else if ("ping".equals(operation) || "inspect".equals(operation)
                    || "restoreInput".equals(operation) || "restoreOutput".equals(operation)
                    || "restoreAll".equals(operation) || "stop".equals(operation)) {
                if (args.length != 1) throw new IllegalArgumentException(usage());
                body = "{}";
            } else {
                throw new IllegalArgumentException(usage());
            }
            String keyText = new String(
                    java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(RouteProtocol.KEY_PATH)),
                    java.nio.charset.StandardCharsets.UTF_8);
            String response = request(decodeKey(keyText), operation, body);
            System.out.println(response);
            if (!new JSONObject(response).optBoolean("ok", false)) exitCode = 1;
        } catch (Throwable error) {
            System.err.println(error.getClass().getSimpleName() + ": " + error.getMessage());
            exitCode = 1;
        }
        System.exit(exitCode);
    }

    private static String usage() {
        return "Usage: SystemRouteClient ping|inspect|restoreInput|restoreOutput|restoreAll|stop"
                + "|applyInput DEVICE_ID|applyOutput DEVICE_ID";
    }
}

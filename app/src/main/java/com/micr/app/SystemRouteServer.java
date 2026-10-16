package com.micr.app;

import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Process;
import android.system.Os;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shell-UID localhost server. All exposed operations are fixed and validated. */
public final class SystemRouteServer {
    private static final int[] CAPTURE_PRESETS = {
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.CAMCORDER,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_PERFORMANCE,
    };

    private final byte[] key;
    private final AudioPolicyBackend backend;
    private volatile boolean running = true;

    private SystemRouteServer(byte[] key) throws Throwable {
        this.key = key;
        this.backend = new AudioPolicyBackend();
    }

    public static void main(String[] args) {
        int exitCode = 0;
        try {
            if (Process.myUid() != 2000) throw new SecurityException("SystemRouteServer must run as shell UID 2000");
            String encoded = new String(
                    Files.readAllBytes(Paths.get(RouteProtocol.KEY_PATH)), StandardCharsets.UTF_8);
            byte[] key = SystemRouteClient.decodeKey(encoded);
            new SystemRouteServer(key).serve();
        } catch (Throwable error) {
            System.err.println("Micr route server: " + describe(error));
            exitCode = 1;
        }
        System.exit(exitCode);
    }

    private void serve() throws Exception {
        try (ServerSocket server = new ServerSocket(
                RouteProtocol.PORT, 8, InetAddress.getByName("127.0.0.1"))) {
            server.setReuseAddress(true);
            System.out.println("Micr route server ready uid=" + Process.myUid());
            while (running) {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(5000);
                    handle(socket);
                } catch (SecurityException denied) {
                    System.err.println("Micr route server rejected authentication");
                } catch (Throwable error) {
                    System.err.println("Micr route server request error: " + describe(error));
                }
            }
        }
    }

    private void handle(Socket socket) throws Exception {
        DataInputStream input = new DataInputStream(socket.getInputStream());
        DataOutputStream output = new DataOutputStream(socket.getOutputStream());
        byte[] clientNonce = RouteProtocol.readFrame(input);
        if (clientNonce.length != RouteProtocol.NONCE_BYTES) throw new SecurityException("Invalid client nonce");
        byte[] serverNonce = RouteProtocol.randomNonce();
        RouteProtocol.writeFrame(output, serverNonce);
        RouteProtocol.writeFrame(output, RouteProtocol.mac(key, "server", clientNonce, serverNonce));

        byte[] operationBytes = RouteProtocol.readFrame(input);
        byte[] bodyBytes = RouteProtocol.readFrame(input);
        byte[] suppliedProof = RouteProtocol.readFrame(input);
        if (suppliedProof.length != 32) throw new SecurityException("Invalid client proof length");
        byte[] expectedProof = RouteProtocol.mac(
                key, "client", clientNonce, serverNonce, operationBytes, bodyBytes);
        if (!RouteProtocol.constantTimeEquals(expectedProof, suppliedProof)) {
            throw new SecurityException("Invalid client proof");
        }
        String operation = new String(operationBytes, StandardCharsets.UTF_8);
        if (!isAllowedOperation(operation)) throw new SecurityException("Unknown operation");
        String bodyText = new String(bodyBytes, StandardCharsets.UTF_8);
        if (bodyText.length() > RouteProtocol.MAX_FRAME_BYTES) throw new SecurityException("Body too large");
        JSONObject body = new JSONObject(bodyText);

        String payload;
        try {
            payload = dispatch(operation, body).toString();
        } catch (Throwable error) {
            payload = new JSONObject()
                    .put("ok", false)
                    .put("error", describe(error))
                    .toString();
        }
        byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
        RouteProtocol.writeFrame(output, payloadBytes);
        RouteProtocol.writeFrame(output,
                RouteProtocol.mac(key, "response", clientNonce, serverNonce, payloadBytes));
    }

    private JSONObject dispatch(String operation, JSONObject body) throws Throwable {
        switch (operation) {
            case "ping":
                return new JSONObject().put("ok", true).put("uid", Process.myUid())
                        .put("fingerprint", Build.FINGERPRINT);
            case "inspect": return backend.inspect();
            case "applyInput": return backend.applyInput(requireNonNegativeId(body));
            case "applyOutput": return backend.applyOutput(requireNonNegativeId(body));
            case "restoreInput": return backend.restoreInput();
            case "restoreOutput": return backend.restoreOutput();
            case "restoreAll": return backend.restoreAll();
            case "stop": {
                JSONObject result;
                try { result = backend.restoreAll(); }
                catch (NoBaselineException noBaseline) {
                    result = new JSONObject().put("ok", true).put("restored", "none");
                }
                boolean restored = result.optBoolean("ok", false);
                if (restored) running = false;
                return result.put("stopped", restored);
            }
            default: throw new SecurityException("Operation not allowed");
        }
    }

    private static int requireNonNegativeId(JSONObject body) throws Exception {
        int id = body.getInt("deviceId");
        if (id < 0) throw new IllegalArgumentException("Invalid device ID");
        return id;
    }

    private static boolean isAllowedOperation(String operation) {
        return Arrays.asList("ping", "inspect", "applyInput", "applyOutput",
                "restoreInput", "restoreOutput", "restoreAll", "stop").contains(operation);
    }

    private static final class AudioPolicyBackend {
        private final Object service;
        private final Method getCapture;
        private final Method setCapture;
        private final Method clearCapture;
        private final Method getStrategy;
        private final Method setStrategy;
        private final Method clearStrategy;

        AudioPolicyBackend() throws Throwable {
            service = audioService();
            getCapture = requiredMethod(service, "getPreferredDevicesForCapturePreset", 1);
            setCapture = requiredMethod(service, "setPreferredDevicesForCapturePreset", 2);
            clearCapture = requiredMethod(service, "clearPreferredDevicesForCapturePreset", 1);
            getStrategy = optionalMethod(service, "getPreferredDevicesForStrategy", 1);
            setStrategy = optionalMethod(service, "setPreferredDevicesForStrategy", 2);
            Method clear = optionalMethod(service, "removePreferredDevicesForStrategy", 1);
            clearStrategy = clear != null ? clear : optionalMethod(service, "clearPreferredDevicesForStrategy", 1);
        }

        JSONObject inspect() throws Throwable {
            JSONObject result = new JSONObject().put("ok", true)
                    .put("ready", true)
                    .put("fingerprint", Build.FINGERPRINT)
                    .put("bootId", bootId());
            JSONArray inputs = new JSONArray();
            JSONArray outputs = new JSONArray();
            for (AudioDeviceInfo device : devices()) {
                if (device.isSource() && isUserEndpoint(device, true)) inputs.put(deviceJson(device));
                if (device.isSink() && isUserEndpoint(device, false)) outputs.put(deviceJson(device));
            }
            result.put("inputs", inputs).put("outputs", outputs);

            JSONObject presets = new JSONObject();
            JSONArray supported = new JSONArray();
            for (int preset : CAPTURE_PRESETS) {
                try {
                    presets.put(String.valueOf(preset), attributesJson(queryCapture(preset)));
                    supported.put(preset);
                } catch (Throwable error) {
                    presets.put(String.valueOf(preset), JSONObject.NULL);
                }
            }
            result.put("capturePresets", presets).put("supportedCapturePresets", supported);
            MediaStrategy media = findMediaStrategy();
            if (media != null && getStrategy != null) {
                result.put("mediaStrategy", new JSONObject()
                        .put("available", true)
                        .put("id", media.id)
                        .put("name", media.name)
                        .put("preferred", attributesJson(queryStrategy(media.id))));
            } else {
                result.put("mediaStrategy", new JSONObject().put("available", false));
            }
            result.put("baselineAvailable", validBaseline(readBaseline()) != null);
            return result;
        }

        JSONObject applyInput(int deviceId) throws Throwable {
            AudioDeviceInfo device = findDevice(deviceId, true);
            JSONObject baseline = ensureBaseline();
            JSONObject baselinePresets = baseline.getJSONObject("capturePresets");
            Map<Integer, List<?>> before = new LinkedHashMap<>();
            JSONArray results = new JSONArray();
            Object target = attributesFor(device);
            List<Object> requested = new ArrayList<>();
            requested.add(target);
            for (int preset : CAPTURE_PRESETS) {
                if (!baselinePresets.has(String.valueOf(preset))) {
                    results.put(new JSONObject().put("preset", preset).put("supported", false)
                            .put("error", "Not captured in the durable baseline"));
                    continue;
                }
                try {
                    before.put(preset, queryCapture(preset));
                } catch (Throwable error) {
                    results.put(new JSONObject().put("preset", preset).put("supported", false)
                            .put("error", describe(error)));
                }
            }
            if (before.isEmpty()) {
                return inspect().put("ok", false).put("error", "No supported capture presets were found")
                        .put("presetResults", results);
            }
            boolean failed = false;
            for (Map.Entry<Integer, List<?>> entry : before.entrySet()) {
                int preset = entry.getKey();
                JSONObject item = new JSONObject().put("preset", preset).put("supported", true);
                try {
                    Object setResult = invoke(setCapture, service, preset, requested);
                    List<?> readback = queryCapture(preset);
                    boolean verified = attributesEquivalent(readback, requested);
                    item.put("ok", resultAccepted(setResult) && verified)
                            .put("readback", attributesJson(readback));
                    if (!verified || !resultAccepted(setResult)) failed = true;
                } catch (Throwable error) {
                    item.put("ok", false).put("error", describe(error));
                    failed = true;
                }
                results.put(item);
                if (failed) break;
            }
            if (failed) {
                JSONArray rollback = rollbackCaptureMap(before);
                return inspect().put("ok", false).put("error", "Input policy was rolled back")
                        .put("presetResults", results).put("rolledBack", true)
                        .put("rollbackResults", rollback);
            }
            return inspect().put("ok", true).put("presetResults", results)
                    .put("baselineAvailable", baseline != null);
        }

        JSONObject applyOutput(int deviceId) throws Throwable {
            AudioDeviceInfo device = findDevice(deviceId, false);
            JSONObject baseline = ensureBaseline();
            MediaStrategy media = findMediaStrategy();
            if (media == null || getStrategy == null || setStrategy == null || clearStrategy == null) {
                throw new UnsupportedOperationException("Media output strategy is unavailable on this device");
            }
            JSONObject baselineMedia = baseline.optJSONObject("mediaStrategy");
            if (baselineMedia == null || !baselineMedia.optBoolean("available", false)) {
                throw new IllegalStateException(
                        "Media output was not captured in the durable baseline; restart the helper after resolving strategy discovery");
            }
            if (baselineMedia.getInt("id") != media.id) {
                throw new IllegalStateException("Media strategy changed after the durable baseline was captured");
            }
            List<?> before = queryStrategy(media.id);
            Object target = attributesFor(device);
            List<Object> requested = new ArrayList<>();
            requested.add(target);
            try {
                Object setResult = invoke(setStrategy, service, media.id, requested);
                List<?> readback = queryStrategy(media.id);
                boolean verified = resultAccepted(setResult) && attributesEquivalent(readback, requested);
                if (!verified) throw new IllegalStateException("Media strategy readback did not match");
                return inspect().put("ok", true).put("mediaResult", new JSONObject()
                        .put("strategy", media.name).put("readback", attributesJson(readback)));
            } catch (Throwable applyError) {
                JSONObject rollback = new JSONObject();
                try {
                    rollback.put("ok", restoreStrategy(media.id, before));
                } catch (Throwable restoreError) {
                    rollback.put("ok", false).put("error", describe(restoreError));
                }
                return inspect().put("ok", false)
                        .put("error", "Output policy failed: " + describe(applyError))
                        .put("rolledBack", true).put("rollbackResult", rollback);
            }
        }

        JSONObject restoreInput() throws Throwable {
            JSONObject baseline = requireBaseline();
            JSONObject input = baseline.getJSONObject("capturePresets");
            JSONArray results = new JSONArray();
            boolean ok = true;
            for (String key : keys(input)) {
                int preset = Integer.parseInt(key);
                JSONObject item = new JSONObject().put("preset", preset);
                try {
                    boolean restored = restoreCapture(preset, attributesFromJson(input.getJSONArray(key)));
                    item.put("ok", restored);
                    ok &= restored;
                } catch (Throwable error) {
                    item.put("ok", false).put("error", describe(error));
                    ok = false;
                }
                results.put(item);
            }
            return inspect().put("ok", ok).put("restored", "input").put("restoreResults", results)
                    .put("error", ok ? JSONObject.NULL : "Some microphone categories could not be restored");
        }

        JSONObject restoreOutput() throws Throwable {
            JSONObject baseline = requireBaseline();
            JSONObject media = baseline.optJSONObject("mediaStrategy");
            boolean ok = true;
            String error = null;
            if (media != null && media.optBoolean("available", false)) {
                try {
                    ok = restoreStrategy(media.getInt("id"), attributesFromJson(media.getJSONArray("preferred")));
                    if (!ok) error = "Media preference readback did not match the baseline";
                } catch (Throwable failure) {
                    ok = false;
                    error = describe(failure);
                }
            }
            return inspect().put("ok", ok).put("restored", "output")
                    .put("error", ok ? JSONObject.NULL : error);
        }

        JSONObject restoreAll() throws Throwable {
            JSONObject baseline = requireBaseline();
            JSONObject input = baseline.getJSONObject("capturePresets");
            JSONArray results = new JSONArray();
            boolean ok = true;
            for (String key : keys(input)) {
                int preset = Integer.parseInt(key);
                JSONObject item = new JSONObject().put("preset", preset);
                try {
                    boolean restored = restoreCapture(preset, attributesFromJson(input.getJSONArray(key)));
                    item.put("ok", restored); ok &= restored;
                } catch (Throwable error) {
                    item.put("ok", false).put("error", describe(error)); ok = false;
                }
                results.put(item);
            }
            JSONObject media = baseline.optJSONObject("mediaStrategy");
            if (media != null && media.optBoolean("available", false)) {
                JSONObject item = new JSONObject().put("strategy", media.getInt("id"));
                try {
                    boolean restored = restoreStrategy(media.getInt("id"), attributesFromJson(media.getJSONArray("preferred")));
                    item.put("ok", restored); ok &= restored;
                } catch (Throwable error) {
                    item.put("ok", false).put("error", describe(error)); ok = false;
                }
                results.put(item);
            }
            return inspect().put("ok", ok).put("restored", "all").put("restoreResults", results)
                    .put("error", ok ? JSONObject.NULL : "Some routing categories could not be restored");
        }

        private JSONObject ensureBaseline() throws Throwable {
            JSONObject existing = validBaseline(readBaseline());
            if (existing != null) return existing;
            JSONObject baseline = new JSONObject()
                    .put("schema", 1)
                    .put("bootId", bootId())
                    .put("fingerprint", Build.FINGERPRINT);
            JSONObject inputs = new JSONObject();
            for (int preset : CAPTURE_PRESETS) {
                try {
                    inputs.put(String.valueOf(preset), attributesJson(queryCapture(preset)));
                } catch (Throwable ignored) {
                    // Unsupported capture presets are not mutated and need no baseline entry.
                }
            }
            baseline.put("capturePresets", inputs);
            MediaStrategy media = findMediaStrategy();
            if (media != null && getStrategy != null) {
                baseline.put("mediaStrategy", new JSONObject().put("available", true)
                        .put("id", media.id).put("name", media.name)
                        .put("preferred", attributesJson(queryStrategy(media.id))));
            } else {
                baseline.put("mediaStrategy", new JSONObject().put("available", false));
            }
            writeBaseline(baseline);
            return baseline;
        }

        private JSONObject requireBaseline() throws Throwable {
            JSONObject baseline = validBaseline(readBaseline());
            if (baseline == null) throw new NoBaselineException();
            return baseline;
        }

        private JSONObject validBaseline(JSONObject baseline) throws Throwable {
            if (baseline == null || baseline.optInt("schema", 0) != 1) return null;
            if (!bootId().equals(baseline.optString("bootId"))) return null;
            if (!Build.FINGERPRINT.equals(baseline.optString("fingerprint"))) return null;
            return baseline;
        }

        private List<?> queryCapture(int preset) throws Throwable {
            return listCopy(invoke(getCapture, service, preset));
        }

        private List<?> queryStrategy(int strategyId) throws Throwable {
            return listCopy(invoke(getStrategy, service, strategyId));
        }

        private JSONArray rollbackCaptureMap(Map<Integer, List<?>> values) {
            JSONArray results = new JSONArray();
            for (Map.Entry<Integer, List<?>> entry : values.entrySet()) {
                JSONObject item = new JSONObject();
                try {
                    item.put("preset", entry.getKey());
                    item.put("ok", restoreCapture(entry.getKey(), entry.getValue()));
                } catch (Throwable error) {
                    try { item.put("ok", false).put("error", describe(error)); } catch (Throwable ignored) { }
                }
                results.put(item);
            }
            return results;
        }

        private boolean restoreCapture(int preset, List<?> values) throws Throwable {
            if (attributesEquivalent(queryCapture(preset), values)) return true;
            Object result = values.isEmpty() ? invoke(clearCapture, service, preset)
                    : invoke(setCapture, service, preset, values);
            return resultAccepted(result) && attributesEquivalent(queryCapture(preset), values);
        }

        private boolean restoreStrategy(int strategyId, List<?> values) throws Throwable {
            if (getStrategy == null) return false;
            if (attributesEquivalent(queryStrategy(strategyId), values)) return true;
            if ((values.isEmpty() && clearStrategy == null) || (!values.isEmpty() && setStrategy == null)) {
                return false;
            }
            Object result = values.isEmpty() ? invoke(clearStrategy, service, strategyId)
                    : invoke(setStrategy, service, strategyId, values);
            return resultAccepted(result) && attributesEquivalent(queryStrategy(strategyId), values);
        }

        private AudioDeviceInfo findDevice(int id, boolean source) throws Throwable {
            for (AudioDeviceInfo device : devices()) {
                if (device.getId() == id && (source ? device.isSource() : device.isSink())
                        && isUserEndpoint(device, source)) return device;
            }
            throw new IllegalArgumentException("Requested audio endpoint is no longer available");
        }

        private MediaStrategy findMediaStrategy() {
            try {
                AudioAttributes attributes = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA).build();
                for (Object strategy : strategyList()) {
                    Method supports = optionalMethod(strategy, "supportsAudioAttributes", 1);
                    if (supports != null && Boolean.TRUE.equals(invoke(supports, strategy, attributes))) {
                        return mediaStrategy(strategy);
                    }
                }
            } catch (Throwable ignored) { }
            try {
                Class<?> plural = Class.forName("android.media.audiopolicy.AudioProductStrategies");
                Constructor<?> constructor = plural.getDeclaredConstructor();
                constructor.setAccessible(true);
                Object strategies = constructor.newInstance();
                Method method = findCompatibleMethod(strategies.getClass(),
                        "getProductStrategyForAudioAttributes", AudioAttributes.class);
                if (method != null) {
                    Object strategy = invoke(method, strategies, new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA).build());
                    if (strategy != null) return mediaStrategy(strategy);
                }
            } catch (Throwable ignored) { }
            return null;
        }

        private List<Object> strategyList() throws Throwable {
            Method serviceNoArg = optionalMethod(service, "getAudioProductStrategies", 0);
            Method serviceBoolean = optionalMethod(service, "getAudioProductStrategies", 1);
            if (serviceNoArg != null || serviceBoolean != null) {
                Object raw = serviceNoArg != null
                        ? invoke(serviceNoArg, service)
                        : invoke(serviceBoolean, service, true);
                List<Object> result = new ArrayList<>();
                if (raw instanceof Iterable) for (Object item : (Iterable<?>) raw) result.add(item);
                if (!result.isEmpty()) return result;
            }
            Class<?> strategyClass = Class.forName("android.media.audiopolicy.AudioProductStrategy");
            Method method = optionalStaticMethod(strategyClass, "getAudioProductStrategies", 0);
            if (method == null) method = optionalStaticMethod(AudioManager.class, "getAudioProductStrategies", 0);
            if (method == null) return new ArrayList<>();
            Object raw = invoke(method, null);
            List<Object> result = new ArrayList<>();
            if (raw instanceof Iterable) for (Object item : (Iterable<?>) raw) result.add(item);
            return result;
        }

        private MediaStrategy mediaStrategy(Object strategy) throws Throwable {
            Method idMethod = optionalMethod(strategy, "getId", 0);
            if (idMethod == null) idMethod = optionalMethod(strategy, "getProductStrategyId", 0);
            Object id = invoke(idMethod, strategy);
            Object name = invokeOptional(strategy, "getName");
            if (!(id instanceof Integer)) throw new IllegalStateException("Media strategy has no ID");
            return new MediaStrategy((Integer) id, name == null ? "Media" : String.valueOf(name));
        }
    }

    private static final class MediaStrategy {
        final int id;
        final String name;
        MediaStrategy(int id, String name) { this.id = id; this.name = name; }
    }

    private static AudioDeviceInfo[] devices() throws Throwable {
        Method method = requiredStaticMethod(AudioManager.class, "getDevicesStatic", 1);
        Object result = invoke(method, null, AudioManager.GET_DEVICES_ALL);
        return (AudioDeviceInfo[]) result;
    }

    private static Object audioService() throws Throwable {
        Class<?> serviceManager = Class.forName("android.os.ServiceManager");
        Method getService = serviceManager.getDeclaredMethod("getService", String.class);
        getService.setAccessible(true);
        Object binder = getService.invoke(null, "audio");
        if (binder == null) throw new IllegalStateException("Audio service unavailable");
        Class<?> stub = Class.forName("android.media.IAudioService$Stub");
        Method asInterface = stub.getDeclaredMethod("asInterface", Class.forName("android.os.IBinder"));
        asInterface.setAccessible(true);
        return asInterface.invoke(null, binder);
    }

    private static JSONObject deviceJson(AudioDeviceInfo device) throws Exception {
        return new JSONObject().put("id", device.getId()).put("type", device.getType())
                .put("address", safeAddress(device)).put("product", String.valueOf(device.getProductName()))
                .put("source", device.isSource()).put("sink", device.isSink());
    }

    private static boolean isUserEndpoint(AudioDeviceInfo device, boolean input) {
        int type = device.getType();
        int[] common = {
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_LINE_ANALOG,
                AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_AUX_LINE,
                AudioDeviceInfo.TYPE_IP, AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC,
                AudioDeviceInfo.TYPE_HDMI_EARC, AudioDeviceInfo.TYPE_DOCK,
                AudioDeviceInfo.TYPE_DOCK_ANALOG, AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_MULTICHANNEL_GROUP,
        };
        if (contains(common, type)) return input ? device.isSource() : device.isSink();
        if (input) return device.isSource() && type == AudioDeviceInfo.TYPE_BUILTIN_MIC;
        int[] outputs = {
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HEARING_AID,
                AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST,
        };
        return device.isSink() && contains(outputs, type);
    }

    private static boolean contains(int[] values, int wanted) {
        for (int value : values) if (value == wanted) return true;
        return false;
    }

    private static Object attributesFor(AudioDeviceInfo device) throws Throwable {
        Class<?> type = Class.forName("android.media.AudioDeviceAttributes");
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            Class<?>[] parameters = constructor.getParameterTypes();
            if (parameters.length == 1 && parameters[0].isAssignableFrom(AudioDeviceInfo.class)) {
                constructor.setAccessible(true);
                return constructor.newInstance(device);
            }
        }
        throw new NoSuchMethodException("AudioDeviceAttributes(AudioDeviceInfo)");
    }

    private static Object attributesFor(int role, int type, String address) throws Throwable {
        Class<?> attributes = Class.forName("android.media.AudioDeviceAttributes");
        for (Constructor<?> constructor : attributes.getDeclaredConstructors()) {
            Class<?>[] parameters = constructor.getParameterTypes();
            if (parameters.length == 3 && parameters[0] == int.class
                    && parameters[1] == int.class && parameters[2] == String.class) {
                constructor.setAccessible(true);
                return constructor.newInstance(role, type, address);
            }
        }
        throw new NoSuchMethodException("AudioDeviceAttributes(int,int,String)");
    }

    private static JSONArray attributesJson(List<?> values) throws Exception {
        JSONArray array = new JSONArray();
        for (Object value : values) {
            array.put(new JSONObject().put("role", strictIntGetter(value, "getRole"))
                    .put("type", strictIntGetter(value, "getType"))
                    .put("address", strictStringGetter(value, "getAddress")));
        }
        return array;
    }

    private static List<Object> attributesFromJson(JSONArray values) throws Throwable {
        List<Object> result = new ArrayList<>();
        for (int i = 0; i < values.length(); i++) {
            JSONObject value = values.getJSONObject(i);
            result.add(attributesFor(value.getInt("role"), value.getInt("type"), value.getString("address")));
        }
        return result;
    }

    private static boolean containsAttributes(List<?> values, Object expected) {
        int type = intGetter(expected, "getType", -1);
        String address = stringGetter(expected, "getAddress");
        for (Object value : values) {
            if (intGetter(value, "getType", -2) == type
                    && address.equals(stringGetter(value, "getAddress"))) return true;
        }
        return false;
    }

    private static boolean attributesEquivalent(List<?> left, List<?> right) {
        if (left.size() != right.size()) return false;
        List<String> leftKeys = new ArrayList<>();
        List<String> rightKeys = new ArrayList<>();
        for (Object value : left) leftKeys.add(attributesKey(value));
        for (Object value : right) rightKeys.add(attributesKey(value));
        java.util.Collections.sort(leftKeys);
        java.util.Collections.sort(rightKeys);
        return leftKeys.equals(rightKeys);
    }

    private static String attributesKey(Object value) {
        return intGetter(value, "getRole", 0) + "|"
                + intGetter(value, "getType", 0) + "|"
                + stringGetter(value, "getAddress");
    }

    private static int intGetter(Object value, String name, int fallback) {
        try { return ((Number) invoke(optionalMethod(value, name, 0), value)).intValue(); }
        catch (Throwable ignored) { return fallback; }
    }

    private static int strictIntGetter(Object value, String name) throws Exception {
        try {
            Object result = invoke(optionalMethod(value, name, 0), value);
            if (!(result instanceof Number)) throw new IllegalStateException(name + " returned no number");
            return ((Number) result).intValue();
        } catch (Throwable error) {
            throw new Exception("Could not serialize audio attribute " + name, error);
        }
    }

    private static String strictStringGetter(Object value, String name) throws Exception {
        try {
            Object result = invoke(optionalMethod(value, name, 0), value);
            if (result == null) throw new IllegalStateException(name + " returned null");
            return String.valueOf(result);
        } catch (Throwable error) {
            throw new Exception("Could not serialize audio attribute " + name, error);
        }
    }

    private static String stringGetter(Object value, String name) {
        try {
            Object result = invoke(optionalMethod(value, name, 0), value);
            return result == null ? "" : String.valueOf(result);
        } catch (Throwable ignored) { return ""; }
    }

    private static String safeAddress(AudioDeviceInfo device) {
        try { return device.getAddress() == null ? "" : device.getAddress(); }
        catch (Throwable ignored) { return ""; }
    }

    private static List<?> listCopy(Object value) {
        if (value == null) return new ArrayList<>();
        if (value instanceof Collection) return new ArrayList<>((Collection<?>) value);
        throw new IllegalStateException("Expected a device collection");
    }

    private static boolean resultAccepted(Object value) {
        if (value == null) return true;
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof Number) return ((Number) value).intValue() == 0;
        return true;
    }

    private static JSONObject readBaseline() {
        try {
            File file = new File(RouteProtocol.BASELINE_PATH);
            if (!file.isFile()) return null;
            return new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        } catch (Throwable ignored) { return null; }
    }

    private static void writeBaseline(JSONObject baseline) throws Exception {
        File target = new File(RouteProtocol.BASELINE_PATH);
        File temp = new File(RouteProtocol.BASELINE_PATH + ".tmp");
        byte[] bytes = baseline.toString().getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream output = new FileOutputStream(temp)) {
            output.write(bytes);
            output.getFD().sync();
        }
        Os.chmod(temp.getAbsolutePath(), 0600);
        if (!temp.renameTo(target)) throw new IllegalStateException("Could not persist route baseline");
        Os.chmod(target.getAbsolutePath(), 0600);
    }

    private static String bootId() throws Exception {
        return new String(Files.readAllBytes(Paths.get("/proc/sys/kernel/random/boot_id")), StandardCharsets.UTF_8).trim();
    }

    private static List<String> keys(JSONObject object) {
        List<String> result = new ArrayList<>();
        java.util.Iterator<String> keys = object.keys();
        while (keys.hasNext()) result.add(keys.next());
        return result;
    }

    private static Method requiredMethod(Object receiver, String name, int count) throws Exception {
        Method method = optionalMethod(receiver, name, count);
        if (method == null) throw new NoSuchMethodException(name);
        return method;
    }

    private static Method requiredStaticMethod(Class<?> type, String name, int count) throws Exception {
        Method method = optionalStaticMethod(type, name, count);
        if (method == null) throw new NoSuchMethodException(name);
        return method;
    }

    private static Method optionalMethod(Object receiver, String name, int count) {
        return receiver == null ? null : optionalMethod(receiver.getClass(), name, count, false);
    }

    private static Method optionalStaticMethod(Class<?> type, String name, int count) {
        return optionalMethod(type, name, count, true);
    }

    private static Method optionalMethod(Class<?> start, String name, int count, boolean requireStatic) {
        for (Method method : start.getMethods()) {
            if (method.getName().equals(name) && method.getParameterTypes().length == count
                    && (!requireStatic || Modifier.isStatic(method.getModifiers()))) {
                try { method.setAccessible(true); return method; } catch (Throwable ignored) { }
            }
        }
        for (Class<?> type = start; type != null; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterTypes().length == count
                        && (!requireStatic || Modifier.isStatic(method.getModifiers()))) {
                    try { method.setAccessible(true); return method; } catch (Throwable ignored) { }
                }
            }
        }
        return null;
    }

    private static Method findCompatibleMethod(Class<?> start, String name, Class<?> argument) {
        for (Method method : start.getMethods()) {
            if (method.getName().equals(name) && method.getParameterTypes().length == 1
                    && method.getParameterTypes()[0].isAssignableFrom(argument)) {
                try { method.setAccessible(true); return method; } catch (Throwable ignored) { }
            }
        }
        return null;
    }

    private static Object invokeOptional(Object receiver, String name) {
        try {
            Method method = optionalMethod(receiver, name, 0);
            return method == null ? null : invoke(method, receiver);
        } catch (Throwable ignored) { return null; }
    }

    private static Object invoke(Method method, Object receiver, Object... arguments) throws Throwable {
        if (method == null) throw new NoSuchMethodException("Required reflected method missing");
        try { return method.invoke(receiver, arguments); }
        catch (InvocationTargetException error) { throw error.getTargetException(); }
    }

    private static String describe(Throwable error) {
        Throwable current = error;
        while (current instanceof InvocationTargetException
                && ((InvocationTargetException) current).getTargetException() != null) {
            current = ((InvocationTargetException) current).getTargetException();
        }
        return current.getClass().getSimpleName() + ": " + String.valueOf(current.getMessage());
    }

    private static final class NoBaselineException extends IllegalStateException {
        NoBaselineException() { super("No valid baseline exists for this boot"); }
    }
}

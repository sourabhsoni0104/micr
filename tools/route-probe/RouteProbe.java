package com.micr.probe;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Process;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Audio-route capability probe intended to run as Android's shell UID through app_process.
 * Inspect mode is read-only. Test modes make one bounded, verified preference change and restore the
 * exact prior state in both normal completion and a shutdown hook.
 */
public final class RouteProbe {
    private static final String PREFIX = "MICR_PROBE";

    private RouteProbe() {}

    public static void main(String[] args) {
        int exitCode = 0;
        try {
            if (args.length == 1 && "inspect".equals(args[0])) {
                inspect();
            } else if ((args.length == 2 || args.length == 3) && "test-input".equals(args[0])) {
                int deviceId = parseBoundedInt(args[1], "device ID", 0, Integer.MAX_VALUE);
                int seconds = args.length == 3 ? parseBoundedInt(args[2], "seconds", 1, 30) : 20;
                testInput(deviceId, seconds);
            } else if ((args.length == 2 || args.length == 3) && "test-output".equals(args[0])) {
                int deviceId = parseBoundedInt(args[1], "device ID", 0, Integer.MAX_VALUE);
                int seconds = args.length == 3 ? parseBoundedInt(args[2], "seconds", 1, 30) : 20;
                testOutput(deviceId, seconds);
            } else {
                System.err.println("Usage: RouteProbe inspect | test-input DEVICE_ID [seconds 1..30]"
                        + " | test-output DEVICE_ID [seconds 1..30]");
                exitCode = 2;
            }
        } catch (Throwable error) {
            line("fatal=" + describe(error));
            exitCode = 1;
        }
        System.out.flush();
        System.err.flush();
        System.exit(exitCode);
    }

    private static void inspect() {
        line("mode=inspect readOnly=true");
        line("android=" + Build.VERSION.RELEASE + " sdk=" + Build.VERSION.SDK_INT
                + " model=" + safe(Build.MANUFACTURER) + " " + safe(Build.MODEL));
        line("process uid=" + Process.myUid() + " pid=" + Process.myPid());

        Context context = null;
        AudioManager audioManager = null;
        Object audioService = obtainAudioService();
        try {
            context = obtainSystemContext();
            audioManager = context.getSystemService(AudioManager.class);
            line("audioManager=" + (audioManager == null ? "unavailable" : audioManager.getClass().getName()));
        } catch (Throwable error) {
            line("context error=" + describe(error));
        }

        if (context != null) {
            try {
                inspectPermission(context);
            } catch (Throwable error) {
                line("permission error=" + describe(error));
            }
        } else {
            line("permission=unavailable-without-context shellPackage=com.android.shell uid=" + Process.myUid());
        }

        try {
            if (audioManager != null) inspectDevices(audioManager.getDevices(AudioManager.GET_DEVICES_ALL));
            else inspectDevices(getDevicesStatic());
        } catch (Throwable error) {
            line("devices error=" + describe(error));
        }

        try {
            inspectPreferredMethods(AudioManager.class, "AudioManager");
            if (audioService != null) inspectPreferredMethods(audioService.getClass(), "IAudioService");
        } catch (Throwable error) {
            line("preferredApiMethods error=" + describe(error));
        }

        try {
            inspectCapturePresets(audioManager != null ? audioManager : audioService);
        } catch (Throwable error) {
            line("capturePresets error=" + describe(error));
        }
        try {
            inspectProductStrategies(audioManager, audioService);
        } catch (Throwable error) {
            line("productStrategies error=" + describe(error));
        }
        line("complete=true");
    }

    private static void testOutput(int deviceId, int seconds) throws Throwable {
        line("mode=test-output readOnly=false bounded=true deviceId=" + deviceId + " seconds=" + seconds);
        line("android=" + Build.VERSION.RELEASE + " sdk=" + Build.VERSION.SDK_INT
                + " model=" + safe(Build.MANUFACTURER) + " " + safe(Build.MODEL));
        line("process uid=" + Process.myUid() + " pid=" + Process.myPid());

        Object audioService = obtainAudioService();
        if (audioService == null) throw new IllegalStateException("IAudioService unavailable");
        AudioDeviceInfo selected = null;
        for (AudioDeviceInfo device : getDevicesStatic()) {
            if (device.getId() == deviceId && device.isSink()) {
                selected = device;
                break;
            }
        }
        if (selected == null) throw new IllegalArgumentException("No output device with ID " + deviceId);
        line("target id=" + selected.getId() + " type=" + selected.getType() + "(" + typeName(selected.getType()) + ")"
                + " address=" + quoted(callString(selected, "getAddress"))
                + " product=" + quoted(String.valueOf(selected.getProductName())));

        Object strategy = findMediaStrategy();
        Object strategyIdValue = invokeOptionalNoArgs(strategy, "getId");
        if (!(strategyIdValue instanceof Integer)) throw new IllegalStateException("MEDIA strategy has no integer ID");
        int strategyId = (Integer) strategyIdValue;
        line("mediaStrategy " + strategyIdentity(strategy));

        Method getMethod = findMethodByNameAndCount(audioService.getClass(),
                "getPreferredDevicesForStrategy", 1);
        Method setMethod = findMethodByNameAndCount(audioService.getClass(),
                "setPreferredDevicesForStrategy", 2);
        Method clearMethod = findMethodByNameAndCount(audioService.getClass(),
                "removePreferredDevicesForStrategy", 1);
        if (clearMethod == null) {
            clearMethod = findMethodByNameAndCount(audioService.getClass(),
                    "clearPreferredDevicesForStrategy", 1);
        }
        if (getMethod == null || setMethod == null || clearMethod == null) {
            throw new NoSuchMethodException("Required product-strategy preference methods are unavailable");
        }
        line("queryApi=" + methodSignature(getMethod));
        line("setApi=" + methodSignature(setMethod));
        line("clearApi=" + methodSignature(clearMethod));

        List<?> snapshot = immutableListCopy(invoke(getMethod, audioService, strategyId));
        Object attributes = createAudioDeviceAttributes(selected);
        List<Object> requested = new ArrayList<>();
        requested.add(attributes);
        line("snapshot strategy=" + strategyId + " preferred=" + formatValue(snapshot));
        line("request strategy=" + strategyId + " preferred=" + formatValue(requested));

        final Method restoreClearMethod = clearMethod;
        AtomicBoolean needsRestore = new AtomicBoolean(true);
        Runnable restore = () -> {
            if (!needsRestore.compareAndSet(true, false)) return;
            try {
                restoreStrategyPreference(audioService, setMethod, restoreClearMethod, strategyId, snapshot);
                Object restored = invoke(getMethod, audioService, strategyId);
                line("restore verified=" + formatValue(restored));
            } catch (Throwable error) {
                line("restore error=" + describe(error));
            }
        };
        Thread shutdownHook = new Thread(restore, "micr-output-route-restore");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        try {
            Object result = invoke(setMethod, audioService, strategyId, requested);
            Object readback = invoke(getMethod, audioService, strategyId);
            line("apply result=" + formatValue(result));
            line("apply readback=" + formatValue(readback));
            line("hold started seconds=" + seconds + " instruction=Run_Micr_with_Automatic_output_now");
            waitForDuration(seconds);
            line("hold complete=true");
        } finally {
            restore.run();
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
                // The hook is already running during VM shutdown.
            }
        }
        line("complete=true");
    }

    private static Object findMediaStrategy() throws Throwable {
        Class<?> strategyClass = Class.forName("android.media.audiopolicy.AudioProductStrategy");
        Method listMethod = findMethod(strategyClass, new String[]{"getAudioProductStrategies"});
        if (listMethod == null) throw new NoSuchMethodException("AudioProductStrategy.getAudioProductStrategies");
        Object raw = invoke(listMethod, null);
        if (!(raw instanceof Collection)) throw new IllegalStateException("Product strategies were not a collection");
        AudioAttributes media = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build();
        Object nameFallback = null;
        for (Object strategy : (Collection<?>) raw) {
            Object name = invokeOptionalNoArgs(strategy, "getName");
            if (name != null && "MEDIA".equalsIgnoreCase(String.valueOf(name))) nameFallback = strategy;
            Method supports = findMethod(strategy.getClass(), new String[]{"supportsAudioAttributes"}, AudioAttributes.class);
            if (supports != null && Boolean.TRUE.equals(invoke(supports, strategy, media))) return strategy;
        }
        if (nameFallback != null) return nameFallback;
        throw new IllegalStateException("No product strategy supports USAGE_MEDIA");
    }

    private static void testInput(int deviceId, int seconds) throws Throwable {
        line("mode=test-input readOnly=false bounded=true deviceId=" + deviceId + " seconds=" + seconds);
        line("android=" + Build.VERSION.RELEASE + " sdk=" + Build.VERSION.SDK_INT
                + " model=" + safe(Build.MANUFACTURER) + " " + safe(Build.MODEL));
        line("process uid=" + Process.myUid() + " pid=" + Process.myPid());

        Object audioService = obtainAudioService();
        if (audioService == null) throw new IllegalStateException("IAudioService unavailable");
        AudioDeviceInfo selected = null;
        for (AudioDeviceInfo device : getDevicesStatic()) {
            if (device.getId() == deviceId && device.isSource()) {
                selected = device;
                break;
            }
        }
        if (selected == null) throw new IllegalArgumentException("No input device with ID " + deviceId);
        line("target id=" + selected.getId() + " type=" + selected.getType() + "(" + typeName(selected.getType()) + ")"
                + " address=" + quoted(callString(selected, "getAddress"))
                + " product=" + quoted(String.valueOf(selected.getProductName())));

        Method getMethod = findMethodByNameAndCount(audioService.getClass(),
                "getPreferredDevicesForCapturePreset", 1);
        Method setMethod = findMethodByNameAndCount(audioService.getClass(),
                "setPreferredDevicesForCapturePreset", 2);
        Method clearMethod = findMethodByNameAndCount(audioService.getClass(),
                "clearPreferredDevicesForCapturePreset", 1);
        if (getMethod == null || setMethod == null || clearMethod == null) {
            throw new NoSuchMethodException("Required capture-preset preference methods are unavailable");
        }
        line("queryApi=" + methodSignature(getMethod));
        line("setApi=" + methodSignature(setMethod));
        line("clearApi=" + methodSignature(clearMethod));

        int preset = MediaRecorder.AudioSource.MIC;
        List<?> snapshot = immutableListCopy(invoke(getMethod, audioService, preset));
        Object attributes = createAudioDeviceAttributes(selected);
        List<Object> requested = new ArrayList<>();
        requested.add(attributes);
        line("snapshot source=1(MIC) preferred=" + formatValue(snapshot));
        line("request source=1(MIC) preferred=" + formatValue(requested));

        AtomicBoolean needsRestore = new AtomicBoolean(true);
        Runnable restore = () -> {
            if (!needsRestore.compareAndSet(true, false)) return;
            try {
                restoreCapturePreference(audioService, setMethod, clearMethod, preset, snapshot);
                Object restored = invoke(getMethod, audioService, preset);
                line("restore verified=" + formatValue(restored));
            } catch (Throwable error) {
                line("restore error=" + describe(error));
            }
        };
        Thread shutdownHook = new Thread(restore, "micr-route-restore");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        try {
            Object result = invoke(setMethod, audioService, preset, requested);
            Object readback = invoke(getMethod, audioService, preset);
            line("apply result=" + formatValue(result));
            line("apply readback=" + formatValue(readback));
            line("hold started seconds=" + seconds + " instruction=Run_Micr_with_Automatic_input_now");
            waitForDuration(seconds);
            line("hold complete=true");
        } finally {
            restore.run();
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
                // The hook is already running during VM shutdown.
            }
        }
        line("complete=true");
    }

    private static Context obtainSystemContext() throws Exception {
        Class<?> activityThreadClass = Class.forName("android.app.ActivityThread");
        Object activityThread = invokeStaticNoArgs(activityThreadClass, "currentActivityThread");
        if (activityThread == null) {
            activityThread = invokeStaticNoArgs(activityThreadClass, "systemMain");
        }
        if (activityThread == null) {
            throw new IllegalStateException("ActivityThread.systemMain returned null");
        }
        Method getSystemContext = activityThreadClass.getDeclaredMethod("getSystemContext");
        getSystemContext.setAccessible(true);
        Object result = getSystemContext.invoke(activityThread);
        if (!(result instanceof Context)) {
            throw new IllegalStateException("Could not obtain Android system context");
        }
        line("context=" + result.getClass().getName());
        return (Context) result;
    }

    private static void inspectPermission(Context context) {
        String permission = "android.permission.MODIFY_AUDIO_ROUTING";
        PackageManager pm = context.getPackageManager();
        int packageGrant = pm.checkPermission(permission, "com.android.shell");
        int uidGrant = context.checkPermission(permission, Process.myPid(), Process.myUid());
        String[] uidPackages = pm.getPackagesForUid(Process.myUid());
        line("permission " + permission
                + " package.com.android.shell=" + grantName(packageGrant)
                + " currentUid=" + grantName(uidGrant)
                + " uidPackages=" + Arrays.toString(uidPackages));
    }

    private static AudioDeviceInfo[] getDevicesStatic() throws Throwable {
        Method method = findMethod(AudioManager.class, new String[]{"getDevicesStatic"}, int.class);
        if (method == null) throw new NoSuchMethodException("AudioManager.getDevicesStatic(int)");
        Object result = invoke(method, null, AudioManager.GET_DEVICES_ALL);
        if (!(result instanceof AudioDeviceInfo[])) {
            throw new IllegalStateException("getDevicesStatic returned " + String.valueOf(result));
        }
        line("devicesApi=" + methodSignature(method));
        return (AudioDeviceInfo[]) result;
    }

    private static void inspectDevices(AudioDeviceInfo[] devices) {
        Arrays.sort(devices, Comparator
                .comparing((AudioDeviceInfo d) -> !d.isSource())
                .thenComparing(d -> !d.isSink())
                .thenComparingInt(AudioDeviceInfo::getType)
                .thenComparingInt(AudioDeviceInfo::getId));

        int inputCount = 0;
        int outputCount = 0;
        for (AudioDeviceInfo device : devices) {
            if (device.isSource()) inputCount++;
            if (device.isSink()) outputCount++;
        }
        line("devices total=" + devices.length + " inputs=" + inputCount + " outputs=" + outputCount);
        for (AudioDeviceInfo device : devices) {
            line("device id=" + device.getId()
                    + " type=" + device.getType() + "(" + typeName(device.getType()) + ")"
                    + " address=" + quoted(callString(device, "getAddress"))
                    + " product=" + quoted(String.valueOf(device.getProductName()))
                    + " source=" + device.isSource()
                    + " sink=" + device.isSink());
        }
    }

    private static void inspectPreferredMethods(Class<?> start, String ownerLabel) {
        Map<String, Method> interesting = new TreeMap<>();
        List<Class<?>> hierarchy = new ArrayList<>();
        for (Class<?> type = start; type != null; type = type.getSuperclass()) {
            hierarchy.add(type);
        }
        for (Class<?> type : hierarchy) {
            for (Method method : type.getDeclaredMethods()) {
                String lower = method.getName().toLowerCase(Locale.ROOT);
                if (lower.contains("preferred") && (lower.contains("capture") || lower.contains("strateg"))) {
                    interesting.put(methodSignature(method), method);
                }
            }
        }
        line("preferredApiMethods owner=" + ownerLabel + " count=" + interesting.size());
        for (String signature : interesting.keySet()) {
            line("method " + signature);
        }
    }

    private static void inspectCapturePresets(Object queryTarget) {
        Map<Integer, String> presets = new LinkedHashMap<>();
        presets.put(MediaRecorder.AudioSource.MIC, "MIC");
        presets.put(MediaRecorder.AudioSource.VOICE_RECOGNITION, "VOICE_RECOGNITION");
        presets.put(MediaRecorder.AudioSource.VOICE_COMMUNICATION, "VOICE_COMMUNICATION");
        presets.put(MediaRecorder.AudioSource.CAMCORDER, "CAMCORDER");
        presets.put(MediaRecorder.AudioSource.UNPROCESSED, "UNPROCESSED");
        presets.put(MediaRecorder.AudioSource.VOICE_PERFORMANCE, "VOICE_PERFORMANCE");

        if (queryTarget == null) {
            line("capturePreferredApi=unavailable no-query-target");
            return;
        }
        Method method = findMethod(queryTarget.getClass(),
                new String[]{"getPreferredDevicesForCapturePreset", "getPreferredDeviceForCapturePreset"},
                int.class);
        if (method == null) {
            line("capturePreferredApi=unavailable");
            return;
        }
        line("capturePreferredApi=" + methodSignature(method));
        for (Map.Entry<Integer, String> preset : presets.entrySet()) {
            try {
                Object value = invoke(method, queryTarget, preset.getKey());
                line("capturePreset source=" + preset.getKey() + "(" + preset.getValue() + ") preferred=" + formatValue(value));
            } catch (Throwable error) {
                line("capturePreset source=" + preset.getKey() + "(" + preset.getValue() + ") error=" + describe(error));
            }
        }
    }

    private static void inspectProductStrategies(AudioManager audioManager, Object audioService) {
        try {
            Class<?> strategyClass = Class.forName("android.media.audiopolicy.AudioProductStrategy");
            Method listMethod = findMethod(strategyClass,
                    new String[]{"getAudioProductStrategies"});
            if (listMethod == null) {
                line("productStrategies=api-unavailable");
                return;
            }
            Object raw = invoke(listMethod, null);
            Collection<?> strategies = raw instanceof Collection ? (Collection<?>) raw : new ArrayList<>();
            line("productStrategies count=" + strategies.size() + " api=" + methodSignature(listMethod));

            Method preferredMethod = audioManager == null ? null : findCompatibleSingleArgMethod(
                    audioManager.getClass(), "getPreferredDevicesForStrategy", strategyClass);
            if (preferredMethod == null && audioManager != null) {
                preferredMethod = findCompatibleSingleArgMethod(
                        audioManager.getClass(), "getPreferredDeviceForStrategy", strategyClass);
            }
            Method servicePreferredMethod = audioService == null ? null : findMethod(
                    audioService.getClass(),
                    new String[]{"getPreferredDevicesForStrategy", "getPreferredDeviceForStrategy"},
                    int.class);
            line("strategyPreferredApi=" + (preferredMethod == null ? "unavailable" : methodSignature(preferredMethod)));
            if (servicePreferredMethod != null) line("strategyPreferredServiceApi=" + methodSignature(servicePreferredMethod));
            for (Object strategy : strategies) {
                String identity = strategyIdentity(strategy);
                if (preferredMethod == null && servicePreferredMethod == null) {
                    line("strategy " + identity + " preferred=unavailable");
                    continue;
                }
                try {
                    Object preferred;
                    if (preferredMethod != null) {
                        preferred = invoke(preferredMethod, audioManager, strategy);
                    } else {
                        Object id = invokeOptionalNoArgs(strategy, "getId");
                        if (!(id instanceof Integer)) throw new IllegalStateException("Strategy has no integer ID");
                        preferred = invoke(servicePreferredMethod, audioService, id);
                    }
                    line("strategy " + identity + " preferred=" + formatValue(preferred));
                } catch (Throwable error) {
                    line("strategy " + identity + " error=" + describe(error));
                }
            }
        } catch (Throwable error) {
            line("productStrategies error=" + describe(error));
        }
    }

    private static String strategyIdentity(Object strategy) {
        List<String> fields = new ArrayList<>();
        Object id = invokeOptionalNoArgs(strategy, "getId");
        Object name = invokeOptionalNoArgs(strategy, "getName");
        if (id != null) fields.add("id=" + id);
        if (name != null) fields.add("name=" + quoted(String.valueOf(name)));
        fields.add("value=" + quoted(String.valueOf(strategy)));
        return String.join(" ", fields);
    }

    private static Object invokeStaticNoArgs(Class<?> type, String name) throws Exception {
        Method method = type.getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(null);
    }

    private static Method findMethod(Class<?> start, String[] names, Class<?>... parameterTypes) {
        for (Class<?> type = start; type != null; type = type.getSuperclass()) {
            for (String name : names) {
                try {
                    Method method = type.getDeclaredMethod(name, parameterTypes);
                    method.setAccessible(true);
                    return method;
                } catch (NoSuchMethodException ignored) {
                    // Continue up the hierarchy and through alternate platform method names.
                } catch (RuntimeException inaccessible) {
                    line("reflectionAccess method=" + name + " error=" + describe(inaccessible));
                }
            }
        }
        return null;
    }

    private static Method findCompatibleSingleArgMethod(Class<?> start, String name, Class<?> argumentType) {
        for (Class<?> type = start; type != null; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterTypes().length == 1
                        && method.getParameterTypes()[0].isAssignableFrom(argumentType)) {
                    try {
                        method.setAccessible(true);
                        return method;
                    } catch (RuntimeException inaccessible) {
                        line("reflectionAccess method=" + name + " error=" + describe(inaccessible));
                    }
                }
            }
        }
        return null;
    }

    private static Method findMethodByNameAndCount(Class<?> start, String name, int parameterCount) {
        for (Method method : start.getMethods()) {
            if (method.getName().equals(name) && method.getParameterTypes().length == parameterCount) {
                try {
                    method.setAccessible(true);
                    return method;
                } catch (RuntimeException ignored) {
                    // Try the declared hierarchy below.
                }
            }
        }
        for (Class<?> type = start; type != null; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (method.getName().equals(name) && method.getParameterTypes().length == parameterCount) {
                    try {
                        method.setAccessible(true);
                        return method;
                    } catch (RuntimeException inaccessible) {
                        line("reflectionAccess method=" + name + " error=" + describe(inaccessible));
                    }
                }
            }
        }
        return null;
    }

    private static Object createAudioDeviceAttributes(AudioDeviceInfo device) throws Throwable {
        Class<?> attributesClass = Class.forName("android.media.AudioDeviceAttributes");
        for (Constructor<?> constructor : attributesClass.getDeclaredConstructors()) {
            Class<?>[] parameters = constructor.getParameterTypes();
            if (parameters.length == 1 && parameters[0].isAssignableFrom(AudioDeviceInfo.class)) {
                constructor.setAccessible(true);
                return constructor.newInstance(device);
            }
        }

        int roleInput = 1;
        try {
            roleInput = attributesClass.getDeclaredField("ROLE_INPUT").getInt(null);
        } catch (ReflectiveOperationException ignored) {
            // ROLE_INPUT has been 1 on every platform exposing AudioDeviceAttributes.
        }
        for (Constructor<?> constructor : attributesClass.getDeclaredConstructors()) {
            Class<?>[] parameters = constructor.getParameterTypes();
            if (parameters.length == 3 && parameters[0] == int.class
                    && parameters[1] == int.class && parameters[2] == String.class) {
                constructor.setAccessible(true);
                return constructor.newInstance(roleInput, device.getType(), callString(device, "getAddress"));
            }
        }
        throw new NoSuchMethodException("No supported AudioDeviceAttributes constructor");
    }

    private static List<?> immutableListCopy(Object value) {
        if (value == null) return new ArrayList<>();
        if (value instanceof Collection) return new ArrayList<>((Collection<?>) value);
        throw new IllegalStateException("Expected preferred-device collection, got " + value.getClass().getName());
    }

    private static void restoreCapturePreference(
            Object audioService,
            Method setMethod,
            Method clearMethod,
            int preset,
            List<?> snapshot
    ) throws Throwable {
        if (snapshot.isEmpty()) invoke(clearMethod, audioService, preset);
        else invoke(setMethod, audioService, preset, snapshot);
    }

    private static void restoreStrategyPreference(
            Object audioService,
            Method setMethod,
            Method clearMethod,
            int strategyId,
            List<?> snapshot
    ) throws Throwable {
        if (snapshot.isEmpty()) invoke(clearMethod, audioService, strategyId);
        else invoke(setMethod, audioService, strategyId, snapshot);
    }

    private static void waitForDuration(int seconds) throws InterruptedException {
        long deadline = System.nanoTime() + seconds * 1_000_000_000L;
        while (System.nanoTime() < deadline) {
            long remainingMillis = (deadline - System.nanoTime()) / 1_000_000L;
            Thread.sleep(Math.min(1000L, Math.max(1L, remainingMillis)));
        }
    }

    private static int parseBoundedInt(String value, String label, int minimum, int maximum) {
        try {
            int result = Integer.parseInt(value);
            if (result < minimum || result > maximum) throw new NumberFormatException("out of range");
            return result;
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException(label + " must be between " + minimum + " and " + maximum);
        }
    }

    private static Object invoke(Method method, Object receiver, Object... args) throws Throwable {
        try {
            method.setAccessible(true);
            return method.invoke(receiver, args);
        } catch (InvocationTargetException error) {
            throw error.getTargetException();
        }
    }

    private static Object invokeOptionalNoArgs(Object receiver, String name) {
        try {
            Method method = findMethod(receiver.getClass(), new String[]{name});
            return method == null ? null : invoke(method, receiver);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String callString(Object receiver, String methodName) {
        Object value = invokeOptionalNoArgs(receiver, methodName);
        return value == null ? "" : String.valueOf(value);
    }

    private static String methodSignature(Method method) {
        StringBuilder result = new StringBuilder();
        result.append(Modifier.toString(method.getModifiers())).append(' ')
                .append(method.getReturnType().getTypeName()).append(' ')
                .append(method.getDeclaringClass().getName()).append('.')
                .append(method.getName()).append('(');
        Class<?>[] parameters = method.getParameterTypes();
        for (int index = 0; index < parameters.length; index++) {
            if (index > 0) result.append(", ");
            result.append(parameters[index].getTypeName());
        }
        return result.append(')').toString().trim();
    }

    private static String formatValue(Object value) {
        if (value == null) return "null";
        if (value.getClass().isArray()) {
            if (value instanceof Object[]) return Arrays.deepToString((Object[]) value);
        }
        return String.valueOf(value);
    }

    private static String describe(Throwable error) {
        Throwable unwrapped = error;
        while (unwrapped instanceof InvocationTargetException
                && ((InvocationTargetException) unwrapped).getTargetException() != null) {
            unwrapped = ((InvocationTargetException) unwrapped).getTargetException();
        }
        return unwrapped.getClass().getName() + ": " + safe(unwrapped.getMessage());
    }

    private static String grantName(int value) {
        return value == PackageManager.PERMISSION_GRANTED ? "GRANTED" : "DENIED(" + value + ")";
    }

    private static String quoted(String value) {
        return "\"" + safe(value).replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\n', ' ').replace('\r', ' ');
    }

    private static void line(String message) {
        System.out.println(PREFIX + " " + message);
    }

    private static Object obtainAudioService() {
        try {
            Class<?> serviceManager = Class.forName("android.os.ServiceManager");
            Method getService = serviceManager.getDeclaredMethod("getService", String.class);
            getService.setAccessible(true);
            Object binder = getService.invoke(null, Context.AUDIO_SERVICE);
            line("audioBinderFallback present=" + (binder != null)
                    + " class=" + (binder == null ? "null" : binder.getClass().getName()));
            if (binder == null) return null;
            Class<?> stub = Class.forName("android.media.IAudioService$Stub");
            Method asInterface = stub.getDeclaredMethod("asInterface", Class.forName("android.os.IBinder"));
            asInterface.setAccessible(true);
            Object service = asInterface.invoke(null, binder);
            line("audioService=" + (service == null ? "null" : service.getClass().getName()));
            return service;
        } catch (Throwable error) {
            line("audioBinderFallback error=" + describe(error));
            return null;
        }
    }

    private static String typeName(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_UNKNOWN: return "UNKNOWN";
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE: return "BUILTIN_EARPIECE";
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER: return "BUILTIN_SPEAKER";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return "WIRED_HEADSET";
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES: return "WIRED_HEADPHONES";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: return "BLUETOOTH_SCO";
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP: return "BLUETOOTH_A2DP";
            case AudioDeviceInfo.TYPE_HDMI: return "HDMI";
            case AudioDeviceInfo.TYPE_DOCK: return "DOCK";
            case AudioDeviceInfo.TYPE_USB_ACCESSORY: return "USB_ACCESSORY";
            case AudioDeviceInfo.TYPE_USB_DEVICE: return "USB_DEVICE";
            case AudioDeviceInfo.TYPE_USB_HEADSET: return "USB_HEADSET";
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: return "BUILTIN_MIC";
            case AudioDeviceInfo.TYPE_FM_TUNER: return "FM_TUNER";
            case AudioDeviceInfo.TYPE_TV_TUNER: return "TV_TUNER";
            case AudioDeviceInfo.TYPE_TELEPHONY: return "TELEPHONY";
            case AudioDeviceInfo.TYPE_AUX_LINE: return "AUX_LINE";
            case AudioDeviceInfo.TYPE_IP: return "IP";
            case AudioDeviceInfo.TYPE_BUS: return "BUS";
            case AudioDeviceInfo.TYPE_HEARING_AID: return "HEARING_AID";
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE: return "BUILTIN_SPEAKER_SAFE";
            case AudioDeviceInfo.TYPE_REMOTE_SUBMIX: return "REMOTE_SUBMIX";
            case AudioDeviceInfo.TYPE_BLE_HEADSET: return "BLE_HEADSET";
            case AudioDeviceInfo.TYPE_BLE_SPEAKER: return "BLE_SPEAKER";
            case AudioDeviceInfo.TYPE_HDMI_ARC: return "HDMI_ARC";
            case AudioDeviceInfo.TYPE_HDMI_EARC: return "HDMI_EARC";
            case AudioDeviceInfo.TYPE_BLE_BROADCAST: return "BLE_BROADCAST";
            case AudioDeviceInfo.TYPE_DOCK_ANALOG: return "DOCK_ANALOG";
            case AudioDeviceInfo.TYPE_LINE_ANALOG: return "LINE_ANALOG";
            case AudioDeviceInfo.TYPE_LINE_DIGITAL: return "LINE_DIGITAL";
            case AudioDeviceInfo.TYPE_MULTICHANNEL_GROUP: return "MULTICHANNEL_GROUP";
            default: return "TYPE_" + type;
        }
    }
}

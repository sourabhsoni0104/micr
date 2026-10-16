# Micr

Micr is a native Android utility for choosing system-default microphone and media-output routes, then verifying them with a short recording, live microphone level, recorded-clip playback, and speaker test tone.

Micr requires Android 10 (API 29) or newer.

## How system routing works

Android does not expose system audio-policy controls to an ordinary app. Micr therefore includes a narrow route helper that is started from a USB-debugging session and runs as Android's `shell` user. The app and helper mutually authenticate over localhost before every request. The helper only exposes route inspection, input/media-output preference changes, baseline restoration, and shutdown.

These are Android system defaults and apply across apps that follow Android routing. Apps that explicitly choose their own route may override them. Phone calls, alarms, and emergency audio remain under Android and device-firmware control. Output selection applies to the media strategy (music, video, and games), not call or ringtone routing.

The verification recorder and player always use Android's automatic route so they can show whether the system policy took effect. Their **Actual input** and **Actual output** labels report the route Android supplied while the stream was active.

## Features

- Enumerates physical input and output endpoints and distinguishes built-in microphones by exposed address such as Bottom and Back.
- Applies a microphone preference to supported common capture categories and a speaker/headset preference to the media strategy.
- Snapshots the existing audio policy once per boot before the first mutation and restores that exact baseline on request.
- Reports the helper's queried policy after every operation; it does not show a route as applied when the helper is unavailable or Android rejects the change.
- Records up to 10 seconds of mono PCM audio with a live RMS/dBFS meter.
- Keeps recorded audio in app memory only, with no analytics or external network access. The authenticated localhost bridge stores only its private key and per-boot routing baseline.
- Plays the clip or an 850 ms low-volume test tone through Android's current media route.
- Stops and releases capture, playback, and audio focus when the app leaves the foreground or audio focus is interrupted.
- Requests microphone permission when recording starts. On Android 12+, Nearby devices permission is optional until Bluetooth names/routing are needed.

## Build

Requirements: JDK 17 and Android SDK Platform 36 with Build Tools 36.x.

```bash
export JAVA_HOME=/path/to/jdk-17
printf 'sdk.dir=/path/to/Android/sdk\n' > local.properties
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## USB setup

The included setup script requires a debuggable Micr build because it reads the app's private authentication key with `run-as`. Enable USB debugging, authorize the computer, build the APK, and run:

```bash
./tools/enable-system-routing.sh --serial DEVICE_SERIAL --apk app/build/outputs/apk/debug/app-debug.apk
```

An explicit device serial is required, so the script never silently chooses an emulator or another attached phone. It installs the supplied APK, opens Micr once to create its private key, starts the authenticated helper, and verifies the connection. Run setup again after every device reboot. Passing a new `--apk` restores the saved policy and restarts an existing helper with the installed code.

To restore the exact pre-Micr policy baseline and stop the helper:

```bash
./tools/enable-system-routing.sh --serial DEVICE_SERIAL --stop
```

If the app was reinstalled and an old helper still owns the localhost port with a different key, reboot the phone and run setup again. No root access, Shizuku installation, internet connection, or persistent background Android service is used.

If Gradle cannot run its cached AAPT2 binary because of local Desktop-folder access restrictions, point that build invocation at the SDK copy without adding a machine-specific project setting:

```bash
./gradlew -Pandroid.aapt2FromMavenOverride="$ANDROID_SDK_ROOT/build-tools/36.1.0/aapt2" assembleDebug
```

Adjust the Build Tools version in the path if needed.

Run unit tests with:

```bash
./gradlew testDebugUnitTest
```

## Verification

- The final debug build, all 14 unit tests, and Android lint completed successfully; lint reported zero errors.
- An Android 36.1 emulator verified launch without microphone permission, denial and retry/grant handling, explicit built-in microphone recording, the 10-second automatic stop, recorded-clip playback through the built-in speaker, actual-route labels, and foreground-exit cancellation.
- The production helper on an Android 36.1 emulator verified media-output apply/readback, all six supported microphone-category apply/readback, exact seven-category baseline restoration, and two consecutive successful idempotent restores. Applying one side left the other side unchanged.
- A Samsung Android 16 phone verified all six microphone categories switching between its address-distinct Back and Bottom microphones with successful policy readback. Changing the preference while Micr's automatic recorder was active rerouted that same recording stream from Back to Bottom, and the app reported the Bottom route.
- The same phone verified media playback through both its built-in speaker and phone earpiece. Policy state and Micr's **Actual output** label followed speaker-to-earpiece-to-speaker changes.
- Two consecutive physical-device restores returned all six microphone categories and the media strategy exactly to their initial automatic state.
- No fatal application exception occurred during those checks.
- No external USB or Bluetooth audio device was connected during verification, so routing to those endpoint types remains untested.

## Device validation

Use a physical Android 10+ device; emulator audio routing is limited.

1. Run USB setup and confirm the header changes from **USB SETUP** to **READY**.
2. Connect wired, USB, or Bluetooth audio and confirm both system endpoint lists update.
3. Choose an input, grant microphone permission, record speech, and verify the live meter and **Actual input** label.
4. Choose a media output, play the recorded clip, and verify **Actual output**. Also run **Test tone**.
5. Disconnect a preferred endpoint and confirm Micr reports it as unavailable rather than silently claiming Automatic.
6. Use **Restore all system defaults**, repeat it to verify idempotence, then confirm the displayed policy matches the pre-change baseline.
7. Start recording or playback, put Micr in the background, and confirm audio stops.

Bluetooth profiles are controlled by Android and device firmware. A Bluetooth headset can expose separate playback profiles, and Android may temporarily choose a call-quality profile when its microphone is active.

## System-route capability probe

`tools/route-probe.sh` is a developer diagnostic. Its `inspect` mode runs through `app_process` as Android's shell user and reports the shell routing permission, exposed audio endpoints, capture-preset preferences, and audio product strategies without changing routes. Device actions require an explicit ADB serial:

```bash
./tools/route-probe.sh --serial DEVICE_SERIAL inspect
```

The helper requires JDK 17, Android SDK Platform 36, Build Tools with `d8`, USB debugging authorization, and `adb` on `PATH`. Its generated probe JAR stays under the ignored `build/route-probe/` directory. Set `MICR_PROBE_BUILD_DIR` (for example, to a directory under `/tmp`) when the project directory is read-only or restricted.

To compile the probe without contacting ADB or a device, run `./tools/route-probe.sh build`.

After reviewing `inspect` output, developers can temporarily test a reported input ID:

```bash
./tools/route-probe.sh --serial DEVICE_SERIAL test-input INPUT_DEVICE_ID 20
```

This snapshots the shell audio policy for the standard `MIC` capture source, applies the requested input for at most 30 seconds, and restores the snapshot in a `finally` block and shutdown hook. Keep the terminal connected until the restore verification is printed. This is a diagnostic proof path, not an app feature.

The equivalent bounded test for the audio product strategy supporting `USAGE_MEDIA` is:

```bash
./tools/route-probe.sh --serial DEVICE_SERIAL test-output OUTPUT_DEVICE_ID 20
```

After USB setup, developers can also inspect or exercise the production helper through its authenticated, fixed command-line surface:

```bash
adb -s DEVICE_SERIAL shell 'CLASSPATH=$(pm path com.micr.app | sed s/package://) app_process /system/bin com.micr.app.SystemRouteClient inspect'
adb -s DEVICE_SERIAL shell 'CLASSPATH=$(pm path com.micr.app | sed s/package://) app_process /system/bin com.micr.app.SystemRouteClient applyInput INPUT_DEVICE_ID'
adb -s DEVICE_SERIAL shell 'CLASSPATH=$(pm path com.micr.app | sed s/package://) app_process /system/bin com.micr.app.SystemRouteClient restoreAll'
```

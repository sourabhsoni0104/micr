# Micr

Find out which microphone and speaker on your Android phone sounds best, and set it as the
default for your apps.

<p>
  <img src="docs/images/listening.png" width="270" alt="Micr listening through the bottom microphone, with a live waveform">
  <img src="docs/images/compare.png" width="270" alt="Two microphones compared: the bottom one is clear, the back one has audible background">
</p>

- **Compare microphones.** Record the same sentence through each one. Micr plays them back side by side,
  measures how far your voice stands above the background, and says which did better.
- **Test speakers.** Play a tone on the left, the right or both, through any speaker or headset.
- **See the real route.** Micr always names the microphone or speaker Android actually used.
- **Change the default for every app.** This part needs a one-time USB setup after each restart.

Testing and comparing need no setup. Micr requires Android 10 (API 29) or newer.

## How system routing works

Android does not expose system audio-policy controls to an ordinary app. Micr therefore includes a narrow route helper that is started from a USB-debugging session and runs as Android's `shell` user. The app and helper mutually authenticate over localhost before every request. The helper only exposes route inspection, input/media-output preference changes, baseline restoration, and shutdown.

These are Android system defaults and apply across apps that follow Android routing. Apps that explicitly choose their own route may override them. Phone calls, alarms, and emergency audio remain under Android and device-firmware control. Output selection applies to the media strategy (music, video, and games), not call or ringtone routing.

With **Phone default** selected, the recorder and player use Android's automatic route, so they show whether the system policy took effect. Picking a device in a test affects only that test, and every launch starts back on the phone default.

## Features

- Enumerates physical input and output endpoints and distinguishes built-in microphones by exposed address such as Bottom and Back.
- Applies a microphone preference to supported common capture categories and a speaker/headset preference to the media strategy.
- Snapshots the existing audio policy once per boot before the first mutation and restores that exact baseline on request.
- Reports the helper's queried policy after every operation; it does not show a route as applied when the helper is unavailable or Android rejects the change.
- Records up to 10 seconds of mono PCM audio with a live waveform, and keeps the last clip from each of up to four microphones.
- Reports the loudest and quietest fifths of each clip as voice and background, and flags distortion. These are levels relative to full scale, not calibrated sound pressure.
- Keeps recorded audio in app memory only, with no analytics or external network access. The authenticated localhost bridge stores only its private key and per-boot routing baseline.
- Plays a clip, or an 850 ms low-volume tone on the left, right or both channels. A phone with one speaker mixes both channels into it.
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

Run the interface tests on an emulator or a connected phone with `./gradlew connectedDebugAndroidTest`.

## Verification

- The debug build, all unit tests, the three interface tests, and Android lint completed successfully.
- Recording, the left tone, USB setup, and applying and restoring a phone-wide microphone were run again on an Android 36.1 emulator with version 1.1. The physical-phone checks below were made with version 1.0.
- An Android 36.1 emulator verified launch without microphone permission, denial and retry/grant handling, explicit built-in microphone recording, the 10-second automatic stop, recorded-clip playback through the built-in speaker, actual-route labels, and foreground-exit cancellation.
- The production helper on an Android 36.1 emulator verified media-output apply/readback, all six supported microphone-category apply/readback, exact seven-category baseline restoration, and two consecutive successful idempotent restores. Applying one side left the other side unchanged.
- A Samsung Android 16 phone verified all six microphone categories switching between its address-distinct Back and Bottom microphones with successful policy readback. Changing the preference while Micr's automatic recorder was active rerouted that same recording stream from Back to Bottom, and the app reported the Bottom route.
- The same phone verified media playback through both its built-in speaker and phone earpiece. Policy state and Micr's output label followed speaker-to-earpiece-to-speaker changes.
- Two consecutive physical-device restores returned all six microphone categories and the media strategy exactly to their initial automatic state.
- No fatal application exception occurred during those checks.
- No external USB or Bluetooth audio device was connected during verification, so routing to those endpoint types remains untested.

## Device validation

Use a physical Android 10+ device; emulator audio routing is limited.

1. Run USB setup and confirm **Change it for every app** lists your microphones and speakers.
2. Connect wired, USB, or Bluetooth audio and confirm both system endpoint lists update.
3. Choose an input, grant microphone permission, record speech, and verify the waveform and the microphone named above it.
4. Choose a media output, play the recorded clip, and verify the speaker it names. Also play **Left** and **Right**.
5. Disconnect a preferred endpoint and confirm Micr reports it as unavailable rather than silently claiming Automatic.
6. Use **Put everything back**, repeat it to verify idempotence, then confirm the displayed policy matches the pre-change baseline.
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

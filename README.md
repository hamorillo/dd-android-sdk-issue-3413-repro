# dd-sdk-android #3413 — minimal reproducer

This is a minimal Android Studio project intended to investigate
<https://github.com/DataDog/dd-sdk-android/issues/3413>. It mirrors the setup
shared in the issue:

- `com.datadoghq:dd-sdk-android-core:3.9.1` and
  `com.datadoghq:dd-sdk-android-trace:3.9.1` from Maven Central.
- The exact `TraceSpan` wrapper from the issue
  ([`app/src/main/java/com/example/repro/TraceSpan.kt`](app/src/main/java/com/example/repro/TraceSpan.kt)),
  including `ignoreActiveSpan()`.
- The same Datadog initialisation
  ([`app/src/main/java/com/example/repro/ReproApp.kt`](app/src/main/java/com/example/repro/ReproApp.kt)):
  ```kotlin
  Datadog.initialize(this, configuration, TrackingConsent.GRANTED)
  Trace.enable(TraceConfiguration.Builder().build())
  GlobalDatadogTracer.registerIfAbsent(DatadogTracing.newTracerBuilder().build())
  ```
- `android:allowBackup="false"` so install/uninstall does not restore prior
  state via Android Auto Backup.

On every cold start the app generates 7 unparented spans, prints both
`traceId.toLong()` and `traceId.toHexString()` for each, and finishes them.
There is no network upload — we only inspect locally-generated trace IDs in
logcat. The fake client token is enough to satisfy `Datadog.initialize`.

In addition, on every cold start the app prints a small block of
**RNG diagnostics** (lines tagged with `RNG …`) before any spans are created.
These help us narrow down which random-number-generation surface is
producing the deterministic IDs you've been observing. The block is
emitted twice per launch — once from `Application.attachBaseContext()`
(earliest reachable point) and once from `Application.onCreate()` before the
Datadog SDK is initialised — and contains:

- `Build` — device manufacturer, model, fingerprint, Android version, etc.
- `Providers` — the registered `java.security.Provider` chain (JCA).
- `TLR.static` — the static `seeder` and `probeGenerator` of
  `java.util.concurrent.ThreadLocalRandom` (read via reflection).
- `Thread.before` / `Thread.after` — the per-thread RNG fields on
  `java.lang.Thread`, before and after `ThreadLocalRandom.current()` runs.
- `TLR.nextLong` — five raw `ThreadLocalRandom.current().nextLong()` values.
- `Random()` — five `new java.util.Random().nextLong()` values.
- `Random(42)` — five `new java.util.Random(42L).nextLong()` values
  (positive control: must be byte-identical across all runs and devices).
- `SecureRandom()` and (on API ≥ 26) `SecureRandom.strong` — five
  `nextLong()` values plus the algorithm/provider names.

Reflection accesses are wrapped in `try/catch`; any block that fails on
your device is logged as `… exception=<ClassName: message>` and the rest
continue. None of this requires network access.

## Requirements

- Android Studio (any recent version) **or** a JDK 17 + Android SDK with
  `platforms;android-34` and `build-tools;34.0.0+`.
- A connected device or emulator.
- `adb` on your PATH (or `$ANDROID_HOME/platform-tools/adb`).
- A `local.properties` file at the repo root pointing to your Android SDK,
  e.g. `sdk.dir=/Users/you/Library/Android/sdk` (Android Studio creates this
  automatically when you open the project).

## How to run

```bash
# 1. Build the debug APK
./gradlew :app:assembleDebug

# 2. Install onto your device
adb install -r app/build/outputs/apk/debug/app-debug.apk

# 3. Run three cold launches and capture the trace IDs
./run-three-launches.sh <some-tag> [device-serial]
#   <some-tag>      — folder name under logs/
#   [device-serial] — optional, defaults to emulator-5554
```

`run-three-launches.sh` force-stops the app between launches, clears the
logcat buffer, then dumps the `TraceIDRepro` tag into
`logs/<tag>/run-{1,2,3}.log`. At the end it prints whether any trace IDs
repeated across the three runs.

## What we'd like you to share back

Please run on **each device** where you've observed the issue and send back:

1. The contents of `logs/<tag>/run-{1,2,3}.log` for each device.
2. The output of the "Repetition check" section the script prints.
3. Device manufacturer/model, Android OS version, and whether the device is
   managed by an MDM / has any custom security or instrumentation profile.

## Project layout

```
.
├── app/
│   ├── build.gradle.kts                ← pinned to dd-sdk-android 3.9.1
│   └── src/main/
│       ├── AndroidManifest.xml         ← allowBackup="false"
│       └── java/com/example/repro/
│           ├── ReproApp.kt
│           ├── MainActivity.kt
│           └── TraceSpan.kt            ← verbatim copy of the customer's wrapper
├── run-three-launches.sh
└── README.md
```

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

## Workaround: forcing the `SECURE_RANDOM` strategy on 3.9.1

If the diagnostics show that `ThreadLocalRandom` is producing deterministic
output on your device but `SecureRandom` is healthy, you can opt the SDK
into the `SECURE_RANDOM` ID-generation strategy. This is what
[PR #3379](https://github.com/DataDog/dd-sdk-android/pull/3379) makes the
default — but at the time of writing that PR is on `develop` only and is
**not** in any released SDK version (3.9.1 included). You can still pick
up the same behaviour today on 3.9.1 because the strategy itself ships in
the artifact; it's just gated behind a Kotlin `internal` API.

In `ReproApp.kt`, flip the toggle:

```kotlin
private const val USE_SECURE_RANDOM_STRATEGY = true
```

This causes the app to call `setTraceId128BitGenerationEnabled(true)` on the
tracer builder via reflection. In SDK 3.9.1 that method is implemented as a
single line that delegates to
`setCustomIdGenerationStrategy(IdGenerationStrategy.fromName("SECURE_RANDOM", true))`
(see `DatadogTracerBuilderAdapter.kt:89-90` at the `3.9.1` tag), so the
result is the same as if `SECURE_RANDOM` were the default. Because the
function is `internal`, the Kotlin compiler emits it with a mangled name
suffixed by the module's name; for the published artifact that is
`…$dd_sdk_android_trace_release`. The reproducer reflects on that mangled
name explicitly. Failures in the reflection are logged but do not crash
the app.

Things to be aware of:

- This is a **stop-gap workaround**, not a long-term fix. The recommended
  end state is to upgrade to a released SDK version that contains PR #3379
  once it ships.
- In production apps with R8 / ProGuard enabled, the mangled method name
  will be obfuscated and the reflection call will fail. Add a `-keep`
  rule for `com.datadog.android.trace.internal.DatadogTracerBuilderAdapter`
  (or a more targeted rule on the specific method name) if you apply
  this workaround in your own app.
- After flipping the toggle, rebuild (`./gradlew :app:assembleDebug`),
  reinstall, and re-run `./run-three-launches.sh <tag>`. Pick a different
  `<tag>` than for the baseline run so you can compare the two side by
  side.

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

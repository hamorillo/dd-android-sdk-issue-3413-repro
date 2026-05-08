/*
 * Reproducer for https://github.com/DataDog/dd-sdk-android/issues/3413.
 *
 * Initialises Datadog with the same minimal setup reported in the issue:
 *   - TraceConfiguration.Builder().build()
 *   - DatadogTracing.newTracerBuilder().build()
 *
 * No real client token is used — the test only inspects locally-generated
 * trace IDs printed via `Log.d`, no network upload is needed.
 *
 * Set [USE_SECURE_RANDOM_STRATEGY] to `true` to opt the SDK into the
 * `SECURE_RANDOM` IdGenerationStrategy via reflection on a Kotlin `internal`
 * method.  See the README and [enableSecureRandomStrategy] for context.
 */
package com.example.repro

import android.app.Application
import android.content.Context
import android.util.Log
import com.datadog.android.Datadog
import com.datadog.android.DatadogSite
import com.datadog.android.core.configuration.Configuration
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.trace.DatadogTracing
import com.datadog.android.trace.GlobalDatadogTracer
import com.datadog.android.trace.Trace
import com.datadog.android.trace.TraceConfiguration

/**
 * Workaround toggle for issue #3413.  When `false` (default) the SDK uses its
 * default ID-generation strategy on 3.9.1 — `RANDOM`, backed by
 * `java.util.concurrent.ThreadLocalRandom`.  When `true`, we use reflection to
 * call the (Kotlin-`internal`) `setTraceId128BitGenerationEnabled(true)` on
 * the tracer builder, which in 3.9.1 internally switches the strategy to
 * `SECURE_RANDOM`.  Use this when investigating devices where
 * `ThreadLocalRandom` produces deterministic output.
 */
private const val USE_SECURE_RANDOM_STRATEGY = false

class ReproApp : Application() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Earliest reachable JVM-side hook in the application lifecycle. Snapshot
        // the device's RNG state here, before any framework / SDK init may
        // perturb it. See RngDiagnostic.kt for what each line means.
        RngDiagnostic.dump(stage = "attach")
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(
            TraceSpan.TAG,
            "=== ReproApp.onCreate START pid=${android.os.Process.myPid()} " +
                "secureRandom=$USE_SECURE_RANDOM_STRATEGY ===",
        )
        // Re-snapshot AFTER the framework has fully initialised but BEFORE the
        // Datadog SDK is brought up, so any state changes we observe here are
        // from the Android framework rather than from the SDK.
        RngDiagnostic.dump(stage = "onCreate-pre-sdk")

        val configuration = Configuration.Builder(
            clientToken = "FAKE_CLIENT_TOKEN_FOR_LOCAL_REPRO",
            env = "repro",
            variant = "",
            service = "trace-id-repro",
        )
            .useSite(DatadogSite.US1)
            .setCrashReportsEnabled(false)
            .build()

        Datadog.initialize(this, configuration, TrackingConsent.GRANTED)

        val traceConfig = TraceConfiguration.Builder().build()
        Trace.enable(traceConfig)

        val tracerBuilder = DatadogTracing.newTracerBuilder()
        if (USE_SECURE_RANDOM_STRATEGY) {
            enableSecureRandomStrategy(tracerBuilder)
        }
        GlobalDatadogTracer.registerIfAbsent(tracerBuilder.build())

        Log.d(TraceSpan.TAG, "=== ReproApp.onCreate END ===")
    }

    /**
     * Calls the Kotlin-`internal` method `setTraceId128BitGenerationEnabled(true)`
     * on the tracer builder via reflection.  In SDK 3.9.1 this method is
     * implemented as a single line that delegates to
     * `setCustomIdGenerationStrategy(IdGenerationStrategy.fromName("SECURE_RANDOM", true))`
     * (see `DatadogTracerBuilderAdapter.kt:89-90` at the 3.9.1 tag).  Because
     * the function is Kotlin `internal`, the Kotlin compiler emits it with a
     * mangled name suffixed by the module's name; for the published artifact
     * that is `…$dd_sdk_android_trace_release`.
     *
     * This is a stop-gap workaround for issue #3413 on devices where
     * `ThreadLocalRandom` produces deterministic output.  PR #3379 makes
     * `SECURE_RANDOM` the default but is not yet in any released SDK version,
     * so the customer's only options on 3.9.1 are this reflection call or
     * direct reflection on `setCustomIdGenerationStrategy`.
     *
     * NOTE: in production apps with R8/ProGuard enabled, the mangled method
     * name will be obfuscated and the reflection call will fail.  Add
     * `-keepclassmembers class com.datadog.android.trace.internal.DatadogTracerBuilderAdapter { *; }`
     * (or a more targeted rule) to keep the method name.
     */
    private fun enableSecureRandomStrategy(builder: Any) {
        val mangled = "setTraceId128BitGenerationEnabled\$dd_sdk_android_trace_release"
        try {
            val method = builder.javaClass.getMethod(mangled, java.lang.Boolean.TYPE)
            method.invoke(builder, true)
            Log.d(TraceSpan.TAG, "RNG SECURE_RANDOM strategy enabled via reflection ($mangled)")
        } catch (t: Throwable) {
            Log.e(TraceSpan.TAG, "RNG SECURE_RANDOM strategy could NOT be enabled via reflection ($mangled)", t)
        }
    }
}

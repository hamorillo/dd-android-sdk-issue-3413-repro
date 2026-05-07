/*
 * Reproducer for https://github.com/DataDog/dd-sdk-android/issues/3413.
 *
 * Initialises Datadog with the same minimal setup reported in the issue:
 *   - TraceConfiguration.Builder().build()
 *   - DatadogTracing.newTracerBuilder().build()
 *
 * No real client token is used — the test only inspects locally-generated
 * trace IDs printed via `Log.d`, no network upload is needed.
 */
package com.example.repro

import android.app.Application
import android.util.Log
import com.datadog.android.Datadog
import com.datadog.android.DatadogSite
import com.datadog.android.core.configuration.Configuration
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.trace.DatadogTracing
import com.datadog.android.trace.GlobalDatadogTracer
import com.datadog.android.trace.Trace
import com.datadog.android.trace.TraceConfiguration

class ReproApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Log.d(TraceSpan.TAG, "=== ReproApp.onCreate START pid=${android.os.Process.myPid()} ===")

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
        GlobalDatadogTracer.registerIfAbsent(DatadogTracing.newTracerBuilder().build())

        Log.d(TraceSpan.TAG, "=== ReproApp.onCreate END ===")
    }
}

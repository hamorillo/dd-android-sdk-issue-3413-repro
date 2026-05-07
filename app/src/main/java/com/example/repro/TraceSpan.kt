/*
 * Reproducer for https://github.com/DataDog/dd-sdk-android/issues/3413.
 *
 * This wrapper mirrors the snippet shared in the issue.  The only difference
 * from the verbatim code is that we log via Log.d (tag "TraceIDRepro") with
 * extra context fields so the cold-launch comparison is easy to script.
 */
package com.example.repro

import android.util.Log
import com.datadog.android.trace.GlobalDatadogTracer
import com.datadog.android.trace.api.span.DatadogSpan

class TraceSpan internal constructor(
    internal val span: DatadogSpan,
) {
    constructor(
        name: String,
        parent: TraceSpan?,
    ) : this(
        GlobalDatadogTracer.get().buildSpan(name).apply {
            ignoreActiveSpan()
            if (parent != null) {
                withParentSpan(parent.span)
            }
        }.start().also {
            Log.d(
                TAG,
                "name=$name " +
                    "trace_id_long=${it.traceId.toLong()} " +
                    "trace_id_hex=${it.traceId.toHexString()} " +
                    "span_id=${it.context().spanId} " +
                    "wall_clock_ms=${System.currentTimeMillis()} " +
                    "nano_time=${System.nanoTime()}",
            )
        },
    )

    companion object {
        const val TAG = "TraceIDRepro"
    }
}

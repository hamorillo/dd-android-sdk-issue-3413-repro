/*
 * Reproducer for https://github.com/DataDog/dd-sdk-android/issues/3413
 *
 * On every cold start we generate a fixed number of "first" spans with no
 * parent, mirroring the customer's screenshot which shows the same sequence
 * of trace IDs across launches.
 */
package com.example.repro

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.d(TraceSpan.TAG, "=== MainActivity.onCreate START launch_ts=${System.currentTimeMillis()} ===")

        // Generate 7 unparented spans (matches the count visible in the
        // customer's screenshot of three launches each producing the same
        // sequence). No `parent` argument => no active-scope inheritance,
        // and `ignoreActiveSpan()` is also set inside the wrapper.
        val spans = List(SPAN_COUNT) { i ->
            TraceSpan(name = "op-$i", parent = null)
        }

        // Finish the spans cleanly so they could in principle be flushed.
        spans.forEach { it.span.finish() }

        Log.d(TraceSpan.TAG, "=== MainActivity.onCreate END ===")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        root.addView(
            TextView(this).apply {
                text = "Generated $SPAN_COUNT spans on this launch.\n" +
                    "Use `adb logcat -s ${TraceSpan.TAG}:* -d` to read trace IDs."
            },
        )
        root.addView(
            Button(this).apply {
                text = "Generate one more span"
                setOnClickListener {
                    TraceSpan(name = "manual-press", parent = null).span.finish()
                }
            },
        )
        setContentView(root)
    }

    companion object {
        private const val SPAN_COUNT = 7
    }
}

/*
 * Diagnostics for https://github.com/DataDog/dd-sdk-android/issues/3413.
 *
 * Logs (under tag "TraceIDRepro", prefix "RNG <stage>") a snapshot of the
 * device's random-number-generation state at a given lifecycle stage. Used to
 * narrow down which surface (ThreadLocalRandom, java.util.Random,
 * SecureRandom, JCA provider chain, …) is responsible for the deterministic
 * trace IDs reported in the issue.
 *
 * All diagnostics are wrapped in try/catch so a failure in one block doesn't
 * suppress the others. A failure to read a private field is logged as its own
 * diagnostic line — knowing that a particular reflection lookup fails on the
 * customer's device is itself useful information.
 */
package com.example.repro

import android.os.Build
import android.util.Log
import java.security.SecureRandom
import java.security.Security
import java.util.Random
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

object RngDiagnostic {

    private const val TAG = TraceSpan.TAG

    /**
     * Run all diagnostic blocks and emit a chunk of `RNG <stage> …` lines.
     *
     * Call from `Application.attachBaseContext()` (earliest reachable) and
     * again from `Application.onCreate()` so we can compare pre- and post-
     * framework-init state.
     */
    fun dump(stage: String) {
        Log.d(TAG, "RNG $stage ===== begin =====")
        // 5 — Build fingerprint first so the rest is contextualised by device.
        runDiagnostic(stage, "Build") {
            "manufacturer=${Build.MANUFACTURER}" +
                " model=${Build.MODEL}" +
                " fingerprint=${Build.FINGERPRINT}" +
                " sdk=${Build.VERSION.SDK_INT}" +
                " release=${Build.VERSION.RELEASE}" +
                " bootloader=${Build.BOOTLOADER}" +
                " hardware=${Build.HARDWARE}" +
                " product=${Build.PRODUCT}"
        }
        // 4 — JCA provider chain.
        runDiagnostic(stage, "Providers") {
            Security.getProviders().joinToString(separator = ", ") { p ->
                // Provider.getVersionStr() is API 31+; fall back to .version (double).
                "${p.name} v${p.version}"
            }
        }
        // 6 — TLR static state. Android's libcore implementation differs from
        // OpenJDK's: the static fields may be named differently or absent. We
        // attempt the OpenJDK names first, then enumerate ALL declared static
        // fields so we always get *something* useful per device.
        runDiagnostic(stage, "TLR.static") {
            val tlr = ThreadLocalRandom::class.java
            val openJdkAttempt = readStaticIfPresent(tlr, "seeder")?.let { seeder ->
                val probe = readStaticIfPresent(tlr, "probeGenerator")
                "seeder=$seeder probeGenerator=$probe (openjdk-style)"
            }
            // On Android the OpenJDK static fields aren't present; list the
            // RNG-related declared fields instead (filtering out serialization
            // boilerplate). If the device has a custom ThreadLocalRandom
            // implementation, anything unusual will surface here.
            openJdkAttempt ?: run {
                val rngFields = tlr.declaredFields.filter { f ->
                    val n = f.name.lowercase()
                    "seed" in n || "random" in n || "probe" in n || "generator" in n
                }
                if (rngFields.isEmpty()) {
                    "(no OpenJDK-style static fields visible — Android libcore implementation)"
                } else {
                    rngFields.joinToString(",") { f ->
                        f.isAccessible = true
                        val v = runCatching {
                            if (java.lang.reflect.Modifier.isStatic(f.modifiers)) f.get(null) else "(instance)"
                        }.getOrElse { "ERR" }
                        "${f.name}:${f.type.simpleName}=$v"
                    }
                }
            }
        }
        // 1 — Per-thread seed before / after current(). On OpenJDK this is on
        // java.lang.Thread; on Android's libcore the fields live elsewhere
        // (typically a ThreadLocal in ThreadLocalRandom or in
        // java.util.concurrent.ThreadLocalRandom$ThreadLocalRandomState).
        runDiagnostic(stage, "Thread.fields") {
            // First-time enumeration of Thread fields whose names suggest random state.
            val t = Thread.currentThread()
            val matching = Thread::class.java.declaredFields
                .filter { it.name.contains("andom", ignoreCase = true) }
            if (matching.isEmpty()) {
                "(no Random-related fields on java.lang.Thread on this device)"
            } else {
                matching.joinToString(",") { f ->
                    f.isAccessible = true
                    val v = runCatching { f.get(t)?.toString() }.getOrElse { "ERR" }
                    "${f.name}:${f.type.simpleName}=$v"
                }
            }
        }
        runDiagnostic(stage, "Thread.before") {
            val t = Thread.currentThread()
            readThreadRandomState(t)
        }
        // Trigger ThreadLocalRandom initialisation on this thread.
        try { ThreadLocalRandom.current() } catch (t: Throwable) {
            Log.e(TAG, "RNG $stage TLR.current() exception", t)
        }
        runDiagnostic(stage, "Thread.after") {
            val t = Thread.currentThread()
            readThreadRandomState(t)
        }
        // 2 — Comparable nextLong outputs.
        runDiagnostic(stage, "TLR.nextLong") {
            val tlr = ThreadLocalRandom.current()
            (1..5).map { tlr.nextLong() }.joinToString(",")
        }
        runDiagnostic(stage, "Random()") {
            val r = Random()
            (1..5).map { r.nextLong() }.joinToString(",")
        }
        runDiagnostic(stage, "Random(42)") {
            // Positive control: must be byte-identical across all runs and devices.
            // OpenJDK reference: -1170105035, -1058259395, 651526864, ...
            val r = Random(42L)
            (1..5).map { r.nextLong() }.joinToString(",")
        }
        // 3 — SecureRandom outputs.
        runDiagnostic(stage, "SecureRandom()") {
            val sr = SecureRandom()
            "algorithm=${sr.algorithm} provider=${sr.provider.name} " +
                "values=${(1..5).map { sr.nextLong() }.joinToString(",")}"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runDiagnostic(stage, "SecureRandom.strong") {
                val sr = SecureRandom.getInstanceStrong()
                "algorithm=${sr.algorithm} provider=${sr.provider.name} " +
                    "values=${(1..5).map { sr.nextLong() }.joinToString(",")}"
            }
        }
        Log.d(TAG, "RNG $stage ===== end =====")
    }

    private inline fun runDiagnostic(stage: String, name: String, block: () -> String) {
        try {
            Log.d(TAG, "RNG $stage $name ${block()}")
        } catch (t: Throwable) {
            Log.d(TAG, "RNG $stage $name exception=${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /**
     * Read a static field on the given class, returning null if absent.
     * Returns the field's stringified value (handles AtomicLong/AtomicInteger).
     */
    private fun readStaticIfPresent(klass: Class<*>, name: String): String? {
        return try {
            val f = klass.getDeclaredField(name).apply { isAccessible = true }
            when (val v = f.get(null)) {
                is AtomicLong -> v.get().toString()
                is AtomicInteger -> v.get().toString()
                null -> "null"
                else -> v.toString()
            }
        } catch (_: NoSuchFieldException) {
            null
        }
    }

    /**
     * Read whatever per-thread random state we can find on the current device.
     * Tries OpenJDK names first; falls back to enumerating any Random-shaped
     * fields found on java.lang.Thread.
     */
    private fun readThreadRandomState(t: Thread): String {
        val openJdkSeed = runCatching {
            val f = Thread::class.java.getDeclaredField("threadLocalRandomSeed").apply { isAccessible = true }
            f.getLong(t)
        }.getOrNull()
        if (openJdkSeed != null) {
            val probe = runCatching {
                Thread::class.java.getDeclaredField("threadLocalRandomProbe").apply { isAccessible = true }.getInt(t)
            }.getOrNull()
            val secondary = runCatching {
                Thread::class.java.getDeclaredField("threadLocalRandomSecondarySeed").apply { isAccessible = true }.getInt(t)
            }.getOrNull()
            return "seed=$openJdkSeed probe=$probe secondary=$secondary (openjdk-style)"
        }
        // Android libcore: enumerate any field whose name looks RNG-related.
        val candidates = Thread::class.java.declaredFields
            .filter { it.name.contains("andom", ignoreCase = true) || it.name.contains("seed", ignoreCase = true) }
        if (candidates.isEmpty()) return "(no RNG-related fields found on java.lang.Thread)"
        return candidates.joinToString(",") { f ->
            f.isAccessible = true
            val v = runCatching { f.get(t)?.toString() }.getOrElse { "ERR" }
            "${f.name}=$v"
        }
    }
}

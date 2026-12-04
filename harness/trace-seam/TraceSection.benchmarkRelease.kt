// Path: src/benchmarkRelease/kotlin/com/example/core/perf/TraceSection.kt
package com.example.core.perf

import androidx.tracing.trace
import androidx.tracing.traceAsync

/**
 * Real tracing, compiled ONLY into the profiling variant. The shipping variants get the no-op from
 * `src/tracingOff`, so `androidx.tracing` never reaches a release APK.
 *
 * Placement rules (correctness, not style):
 * - Put a section INSIDE `withContext(...)`, around the synchronous work. `trace` is a begin/end
 *   pair on ONE thread; around a suspending call it closes on whichever thread resumed.
 * - For a span that suspends, use `traceSectionAsync` with a stable cookie (an enum ordinal).
 */
inline fun <T> traceSection(name: String, crossinline block: () -> T): T = trace(name) { block() }

suspend fun <T> traceSectionAsync(name: String, cookie: Int, block: suspend () -> T): T =
    traceAsync(name, cookie, block)

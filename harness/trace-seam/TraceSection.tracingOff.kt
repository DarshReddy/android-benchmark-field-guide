// Path: src/tracingOff/kotlin/com/example/core/perf/TraceSection.kt
package com.example.core.perf

/**
 * No-op tracing, compiled into every variant EXCEPT the profiling one. `inline`, so a release build
 * keeps the block's body and nothing else: no lambda object, no label, no call.
 *
 * `androidx.tracing` is NOT a dependency of these variants. That is the point: a shipping build
 * cannot enter a trace section because it has nothing to enter it with.
 */
inline fun <T> traceSection(name: String, crossinline block: () -> T): T = block()

/**
 * Suspend counterpart. A suspending block cannot use a begin/end pair: it would open the slice on
 * one thread and close it on whichever thread the continuation resumed on.
 */
suspend fun <T> traceSectionAsync(name: String, cookie: Int, block: suspend () -> T): T = block()

// `crossinline` on BOTH sides of the seam on purpose: without it a non-local `return` from inside a
// section compiles here and fails only in the profiling variant.

package com.example.core.perf

/**
 * Every Perfetto slice name the app emits, in one place, in `main` (not in a variant source set).
 *
 * The benchmark module reads these back through `TraceSectionMetric(TraceSections.X)`. That
 * sharing IS the anti-drift mechanism: both sides reference one symbol, so a rename breaks the
 * benchmark's compile. A string typed twice can drift; a constant cannot.
 *
 * `androidx.tracing` caps a section name at 127 characters and replaces `|`, newline and NUL with a
 * space, so keep these short and plain.
 */
object TraceSections {
    const val READER_LOAD = "Reader.load"
    const val READER_PARSE = "Reader.parse"

    val SYNC_STEPS = listOf("run", "profile", "catalog", "content", "background")

    /** One async span per sync step per run. Async because the page loop suspends. */
    fun syncStep(name: String): String = "StartupSync.$name"
}

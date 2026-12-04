# Trace sections that never ship

Hand-written `trace { }` sections are useful in a profiling build and wrong in a store build.
This seam keeps both true. Each file below sits at the path in its name, inside every module that
emits a section.

| File | Goes to | Compiled into |
|---|---|---|
| `TraceSections.kt` | `src/main/kotlin/.../perf/` | every variant (names only, no tracing dependency) |
| `TraceSection.tracingOff.kt` | `src/tracingOff/kotlin/.../perf/TraceSection.kt` | `debug` + `release` |
| `TraceSection.benchmarkRelease.kt` | `src/benchmarkRelease/kotlin/.../perf/TraceSection.kt` | `benchmarkRelease` only |
| `build-snippets.gradle.kts` | the module's and the app's `build.gradle.kts` | — |

Three rules keep it from rotting:

1. **Names cannot drift.** The slice names live in `main` and the benchmark module reads them
   back through `TraceSectionMetric`. Rename one and the build breaks on both sides.
2. **Compile the profiling variant in CI** (`:app:compileBenchmarkReleaseSources` and the
   benchmark module's `compileBenchmarkReleaseKotlin`). Nothing else compiles the real side.
3. **Signatures match**, `crossinline` on both sides. Without it a non-local `return` compiles in
   debug and fails only in the profiling build.

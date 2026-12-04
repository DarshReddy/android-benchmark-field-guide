# Android Benchmark Field Guide

How we benchmarked a production Jetpack Compose app on four real Android phones with
Macrobenchmark and Perfetto: the harness, the traps, the findings and the numbers.

**Read it here:** https://darshreddy.github.io/android-benchmark-field-guide/

## What is inside

- `index.html` — the guide.
- `harness/Benchmarks.kt` — four journeys (startup, list fling, reader deep link, bottom sheet)
  that keep a signed-in session alive (`CompilationMode.Ignore` + a compile-state label).
- `harness/bench.sh` — one-command runner: sets each compile state, runs `am instrument`, pulls
  traces, prints a summary.
- `harness/bench_summary.py` — instrument logs → `results.json` + a Markdown table.
- `harness/rails_energy.py` — energy per journey from the power rails inside the traces.
- `harness/trace-seam/` — trace sections that exist in the profiling build and can never ship.

The code uses `com.example.*` ids. Change the ids, UI anchors and deep link to match your app.

## License

The code in `harness/` is under the MIT license (see `LICENSE`).

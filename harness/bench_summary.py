#!/usr/bin/env python3
"""Turns the `am instrument` logs a tools/bench.sh run leaves in its output folder into
results.json plus a Markdown summary (printed). Compile states become columns, so one run with
`--state both` reads as the before/after the baseline profile buys.

Usage: bench_summary.py <run-dir> [<run-dir> ...]   (several dirs are merged, later ones win)
"""
import json
import re
import sys
from pathlib import Path

TEST_RE = re.compile(r"INSTRUMENTATION_STATUS: test=(\w+)\[([^\]]+)\]")
FAIL_RE = re.compile(r"test=(\w+)\[([^\]]+)\]\nINSTRUMENTATION_STATUS_CODE: -2")
METRIC_RE = re.compile(r"^\s+(\S+)\s+((?:\[?(?:min|median|max|P50|P90|P95|P99)\s+[\d,.-]+\]?(?:\([^)]*\))?,?\s*)+)$")
STAT_RE = re.compile(r"(min|median|max|P50|P90|P95|P99)\s+([\d,.-]+)")

# What the summary table shows, in order: (test, metric, stat, label)
ROWS = [
    ("cold", "timeToInitialDisplayMs", "median", "cold TTID"),
    ("cold", "timeToFullDisplayMs", "median", "cold TTFD"),
    ("cold", "StartupSync.runFirstMs", "median", "cold startup sync"),
    ("cold", "memoryRssAnonMaxKb", "median", "cold RSS anon (KB)"),
    ("warm", "timeToInitialDisplayMs", "median", "warm TTID"),
    ("warm", "timeToFullDisplayMs", "median", "warm TTFD"),
    ("home", "frameOverrunMs", "P50", "Home fling overrun P50"),
    ("home", "frameOverrunMs", "P90", "Home fling overrun P90"),
    ("home", "frameOverrunMs", "P99", "Home fling overrun P99"),
    ("library", "frameOverrunMs", "P50", "Library fling overrun P50"),
    ("library", "frameOverrunMs", "P90", "Library fling overrun P90"),
    ("library", "frameOverrunMs", "P99", "Library fling overrun P99"),
    ("openAndRead", "Reader.loadFirstMs", "median", "reader load"),
    ("openAndRead", "Reader.parseFirstMs", "median", "reader parse"),
    ("openAndRead", "frameOverrunMs", "P50", "reader overrun P50"),
    ("openAndRead", "frameOverrunMs", "P90", "reader overrun P90"),
    ("openAndRead", "frameOverrunMs", "P99", "reader overrun P99"),
    ("openAndRead", "frameDurationCpuMs", "P99", "reader frame CPU P99"),
    ("openAndPage", "frameOverrunMs", "P50", "quiz sheet overrun P50"),
    ("openAndPage", "frameOverrunMs", "P90", "quiz sheet overrun P90"),
    ("openAndPage", "frameOverrunMs", "P99", "quiz sheet overrun P99"),
    ("openAndPage", "frameDurationCpuMs", "P99", "quiz sheet frame CPU P99"),
]


def parse(run_dirs):
    out = {}
    for run_dir in run_dirs:
        for log in sorted(Path(run_dir).glob("pass-*.log")):
            text = log.read_text(errors="replace")
            cur = None
            for line in text.splitlines():
                m = TEST_RE.match(line)
                if m:
                    cur = (m.group(1), m.group(2))
                    continue
                m = METRIC_RE.match(line)
                if m and cur:
                    stats = {k: float(v.replace(",", "")) for k, v in STAT_RE.findall(m.group(2))}
                    out.setdefault(cur[1], {}).setdefault(cur[0], {})[m.group(1)] = stats
            for m in FAIL_RE.finditer(text):
                out.setdefault(m.group(2), {}).setdefault(m.group(1), {})["FAILED"] = True
    return out


def fmt(v):
    if v is None:
        return "—"
    return f"{v:,.1f}" if abs(v) < 1000 else f"{v:,.0f}"


STATE_ORDER = {"verify": 0, "speed-profile": 1}


def summary(results):
    states = sorted(results, key=lambda s: (STATE_ORDER.get(s, 9), s))
    lines = ["| metric | " + " | ".join(states) + " |", "|---|" + "---:|" * len(states)]
    for test, metric, stat, label in ROWS:
        vals = []
        for st in states:
            t = results.get(st, {}).get(test, {})
            vals.append("FAILED" if t.get("FAILED") and metric not in t else fmt(t.get(metric, {}).get(stat)))
        if all(v == "—" for v in vals):
            continue
        lines.append(f"| {label} | " + " | ".join(vals) + " |")
    # Power rails are opt-in and device-dependent, so whatever energy/power metrics exist are listed.
    power_metrics = sorted({m for tests in results.values() for t in tests.values() for m in t if re.match(r"^(energy|power)", m)})
    for test in ("cold", "warm", "home", "library", "openAndRead"):
        for metric in power_metrics:
            vals = [fmt(results.get(st, {}).get(test, {}).get(metric, {}).get("median")) for st in states]
            if any(v != "—" for v in vals):
                lines.append(f"| {test} {metric} | " + " | ".join(vals) + " |")
    failed = [f"{t}[{st}]" for st, tests in results.items() for t, m in tests.items() if m.get("FAILED")]
    if failed:
        lines += ["", "Failed: " + ", ".join(failed)]
    return "\n".join(lines)


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        sys.exit(2)
    results = parse(sys.argv[1:])
    Path(sys.argv[-1], "results.json").write_text(json.dumps(results, indent=1))
    print(summary(results))


if __name__ == "__main__":
    main()

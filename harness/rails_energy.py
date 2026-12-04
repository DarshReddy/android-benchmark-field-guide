#!/usr/bin/env python3
"""Energy per journey from the ODPM power-rail counters inside a run's Perfetto traces.

Macrobenchmark's PowerMetric records the rails (`android.power` data source) but, on user builds
whose sysfs the shell user cannot read, reports no numbers. The counters are still in every trace:
cumulative micro-watt-seconds per rail, so the energy an iteration spent is last − first sample.
This prints the median over iterations, per test and compile state, for the rails that matter to an
app plus the total of all rails.

Usage: rails_energy.py <run-dir>            (needs ./trace_processor at the repo root)
"""
import json
import re
import statistics
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TP = ROOT / "trace_processor"
GROUPS = {
    "cpu": ("power.rails.cpu.big", "power.rails.cpu.mid", "power.rails.cpu.little"),
    "gpu": ("power.rails.gpu",),
    "display": ("power.rails.display",),
    "memory": ("power.rails.ddr.a", "power.rails.ddr.b", "power.rails.ddr.c", "power.rails.memory.interface"),
}
QUERY = (
    "SELECT t.name, MAX(c.value) - MIN(c.value) AS uws, (MAX(c.ts) - MIN(c.ts)) / 1e9 AS secs "
    "FROM counter_track t JOIN counter c ON c.track_id = t.id "
    "WHERE t.name GLOB 'power.rails.*' GROUP BY t.name;"
)
NAME_RE = re.compile(r"^(\w+?)_(\w+?)_([\w-]+?)__iter(\d+)_")


def rails_of(trace: Path):
    out = subprocess.run([str(TP), "--query-string", QUERY, str(trace)], capture_output=True, text=True).stdout
    rails, secs = {}, 0.0
    for line in out.splitlines()[1:]:
        parts = line.strip().split(",")
        if len(parts) != 3 or not parts[0].startswith('"'):
            continue
        rails[parts[0].strip('"')] = float(parts[1])
        secs = float(parts[2])
    return rails, secs


def main():
    if len(sys.argv) != 2 or not TP.exists():
        print(__doc__)
        sys.exit(2)
    run = Path(sys.argv[1])
    per_test = {}  # (state, test) -> list of {group: uws, ..., secs}
    for trace in sorted(run.glob("traces/*/*.perfetto-trace")):
        m = NAME_RE.match(trace.name)
        if not m:
            continue
        cls, test, state, _ = m.groups()
        rails, secs = rails_of(trace)
        if not rails:
            continue
        row = {g: sum(rails.get(r, 0.0) for r in names) for g, names in GROUPS.items()}
        row["total"] = sum(rails.values())
        row["secs"] = secs
        per_test.setdefault((state, test), []).append(row)
    if not per_test:
        print("no power rails in these traces")
        return
    results = {}
    lines = ["| journey | state | trace window | cpu | gpu | display | memory | total (mWs) | avg power (mW) |", "|---|---|---:|---:|---:|---:|---:|---:|---:|"]
    for (state, test), rows in sorted(per_test.items()):
        med = {k: statistics.median(r[k] for r in rows) for k in rows[0]}
        results[f"{test}[{state}]"] = med
        mws = {k: med[k] / 1000 for k in ("cpu", "gpu", "display", "memory", "total")}
        avg_mw = med["total"] / 1000 / med["secs"] if med["secs"] else 0
        lines.append(
            f"| {test} | {state} | {med['secs']:.1f} s | {mws['cpu']:,.0f} | {mws['gpu']:,.0f} | {mws['display']:,.0f} | "
            f"{mws['memory']:,.0f} | {mws['total']:,.0f} | {avg_mw:,.0f} |"
        )
    lines.append("")
    lines.append("Energy is the median over iterations of (last − first) cumulative rail sample inside each trace, so it covers the whole traced window (launch + journey + idle wait), not the journey alone. Compare states and builds, not absolute joules.")
    (run / "energy.json").write_text(json.dumps(results, indent=1))
    print("\n".join(lines))


if __name__ == "__main__":
    main()

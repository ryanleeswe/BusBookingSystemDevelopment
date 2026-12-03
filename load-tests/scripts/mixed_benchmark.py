"""Repeat the mixed workload against an isolated, pre-seeded test environment."""

import argparse
import csv
import subprocess
import sys
from pathlib import Path


def run_locust(args, seconds, prefix):
    command = [
        sys.executable, "-m", "locust", "-f",
        str(Path(__file__).with_name("mixed_locust.py")),
        "--host", args.host, "--headless",
        "-u", str(args.users), "-r", str(args.spawn_rate),
        "-t", f"{seconds}s", "--reset-stats", "--stop-timeout", "35",
        "--csv", str(prefix), "--csv-full-history", "--only-summary",
    ]
    return subprocess.run(command).returncode


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", required=True, help="URL of the isolated test service")
    parser.add_argument("--output", required=True, type=Path, help="New results directory")
    parser.add_argument("--users", type=int, default=8)
    parser.add_argument("--spawn-rate", type=int, default=4)
    parser.add_argument("--warmup", type=int, default=30)
    parser.add_argument("--duration", type=int, default=120)
    parser.add_argument("--runs", type=int, default=3)
    args = parser.parse_args()
    if min(args.users, args.spawn_rate, args.warmup, args.duration, args.runs) <= 0:
        parser.error("Counts and durations must be positive")
    if min(args.warmup, args.duration) * args.spawn_rate <= args.users:
        parser.error("Each phase must last longer than ramp-up")
    args.output.mkdir(parents=True, exist_ok=False)

    failed = False
    rows = []
    for run in range(1, args.runs + 1):
        if run_locust(args, args.warmup, args.output / f"run-{run}-warmup"):
            sys.exit(f"Warm-up failed in run {run}. Check the isolated fixture before retrying.")
        prefix = args.output / f"run-{run}"
        failed |= run_locust(args, args.duration, prefix) != 0
        stats_file = prefix.with_name(f"{prefix.name}_stats.csv")
        with stats_file.open(newline="", encoding="utf-8") as source:
            for row in csv.DictReader(source):
                rows.append({
                    "run": run, "method": row["Type"], "endpoint": row["Name"],
                    "requests": row["Request Count"], "failures": row["Failure Count"],
                    "rps": row["Requests/s"], "p95_ms": row["95%"], "p99_ms": row["99%"],
                })
        if failed:
            break
    with (args.output / "summary.csv").open("w", newline="", encoding="utf-8") as output:
        writer = csv.DictWriter(output, fieldnames=rows[0].keys())
        writer.writeheader()
        writer.writerows(rows)
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())

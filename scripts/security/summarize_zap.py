#!/usr/bin/env python3
"""Print a compact alert summary from a ZAP JSON report."""

from __future__ import annotations

import argparse
import json
from collections import Counter
from pathlib import Path


RISK_LEVELS = ((3, "High"), (2, "Medium"), (1, "Low"), (0, "Informational"))


def summarize(report: dict) -> tuple[Counter, list[dict]]:
    counts: Counter = Counter()
    alerts: list[dict] = []
    for site in report.get("site", []):
        for alert in site.get("alerts", []):
            try:
                risk_code = int(alert.get("riskcode", 0))
            except (TypeError, ValueError):
                risk_code = 0
            risk = next((label for code, label in RISK_LEVELS if code == risk_code), "Informational")
            counts[risk] += 1
            instances = alert.get("instances", [])
            urls = alert.get("url") or ", ".join(
                dict.fromkeys(instance.get("uri", "") for instance in instances if instance.get("uri"))
            )
            alerts.append(
                {
                    "risk": risk,
                    "name": alert.get("name", "Unnamed alert"),
                    "url": urls,
                    "instances": len(instances),
                }
            )
    return counts, alerts


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("report", type=Path)
    parser.add_argument("--github-summary", type=Path)
    args = parser.parse_args()

    if not args.report.exists():
        message = f"ZAP report not found at `{args.report}`; the scan may have failed before producing output."
        print(message)
        if args.github_summary:
            args.github_summary.write_text(f"## ZAP passive scan\n\n{message}\n", encoding="utf-8")
        return 0

    report = json.loads(args.report.read_text(encoding="utf-8"))
    counts, alerts = summarize(report)
    lines = ["## ZAP passive scan", "", "| Risk | Alerts |", "|---|---:|"]
    for _, label in RISK_LEVELS:
        lines.append(f"| {label} | {counts[label]} |")
    lines.extend(["", f"Total alert entries: **{len(alerts)}**."])
    if alerts:
        lines.extend(["", "| Risk | Alert | Instances | URL(s) |", "|---|---|---:|---|"])
        for alert in alerts:
            url = alert["url"].replace("|", "%7C")
            name = alert["name"].replace("|", "\\|")
            lines.append(f"| {alert['risk']} | {name} | {alert['instances']} | {url} |")
    output = "\n".join(lines)
    print(output)
    if args.github_summary:
        with args.github_summary.open("a", encoding="utf-8") as summary_file:
            summary_file.write(output + "\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

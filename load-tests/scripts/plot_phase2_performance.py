"""Export charts from Phase 1 replay and expanded-load CSVs."""

import argparse
import csv
from math import ceil
from pathlib import Path
from textwrap import fill

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.ticker import FuncFormatter, MaxNLocator


COLORS = ("#386CB0", "#158371", "#AE572F", "#7558A0", "#9A3474", "#8B730D")
MARKERS = ("o", "s", "^", "D", "v", "P")
TEXT = "#152731"
SUBTLE = "#526370"
REPLAY_METRICS = {
    "rps": ("Thông lượng", "Request/giây"),
    "p95_ms": ("Độ trễ p95", "ms"),
    "p99_ms": ("Độ trễ p99", "ms"),
    "java_cpu_avg_pct": ("CPU trung bình của Java", "% của một lõi logic"),
    "java_rss_max_mib": ("RSS đỉnh của Java", "MiB"),
    "error_pct": ("Tỷ lệ lỗi", "% request"),
}
ENDPOINTS = {
    "GET /api/trips [filtered]": "Tìm chuyến có bộ lọc",
    "GET /api/trips": "Xem danh sách chuyến",
    "GET /api/trips/{id}": "Xem chi tiết chuyến",
    "POST /api/bookings": "Đặt vé",
    "GET /api/users/me/bookings": "Xem lịch sử đặt vé",
    "DELETE /api/bookings/{id}": "Hủy vé",
}


def read_csv(path):
    with path.open(newline="", encoding="utf-8-sig") as source:
        return list(csv.DictReader(source))


def read_replay(path, filename, metrics):
    data = []
    for row in read_csv(path / filename):
        rss = row.get("java_rss_max_mib") or row.get("java_rss_max_mb") or row.get("java_ram_max_mb")
        row["java_rss_max_mib"] = rss
        data.append({"users": int(row["users"]), **{metric: float(row[metric]) for metric in metrics}})
    if not data or len({row["users"] for row in data}) != len(data):
        raise ValueError(f"Expected one data row per load level in {path / filename}")
    return sorted(data, key=lambda row: row["users"])


def number(value, _position=None):
    return f"{value:.2f}".rstrip("0").rstrip(".").replace(".", ",")


def style_axis(axis, title, unit):
    axis.set_title(title, loc="left", fontweight="bold", pad=12)
    axis.set_ylabel(unit)
    axis.set_ylim(0, axis.get_ylim()[1] * 1.12)
    axis.yaxis.set_major_formatter(FuncFormatter(number))
    axis.yaxis.set_major_locator(MaxNLocator(5))
    axis.grid(axis="y", color="#DDE5EA", linewidth=0.8)
    axis.set_axisbelow(True)
    for edge in ("top", "right", "left"):
        axis.spines[edge].set_visible(False)
    axis.spines["bottom"].set_color("#B8C7D0")
    axis.tick_params(axis="both", length=0, pad=6)


def header(figure, title, caption):
    figure.text(0.09, 0.96, title, va="top", fontsize=19, fontweight="bold", color=TEXT)
    figure.text(0.09, 0.901, fill(caption, width=110), va="top", color=SUBTLE, fontsize=9.5, linespacing=1.4)


def legend(figure, axes, labels, *, top=0.82, columns=3):
    figure.legend(axes, [fill(label, width=26) for label in labels], loc="upper left",
                  bbox_to_anchor=(0.083, top), frameon=False, ncols=min(columns, len(labels)),
                  columnspacing=2.2, handlelength=2.5, fontsize=9)


def line(axis, levels, values, index, linestyle="-"):
    color = COLORS[index % len(COLORS)]
    marker = MARKERS[index % len(MARKERS)]
    plotted, = axis.plot(levels, values, color=color, marker=marker, linestyle=linestyle,
                         linewidth=2.1, markersize=6)
    return plotted


def save(figure, path):
    figure.savefig(path, dpi=180, facecolor="white")
    plt.close(figure)
    print(path)


def plot_get(series, caption, output):
    metrics = ("rps", "p95_ms", "java_cpu_avg_pct", "java_rss_max_mib")
    figure, axes = plt.subplots(2, 2, figsize=(10.8, 7.6))
    top = 0.745 - 0.055 * (ceil(len(series) / 3) - 1)
    figure.subplots_adjust(left=0.1, right=0.97, bottom=0.1, top=top, wspace=0.29, hspace=0.61)
    header(figure, "Tải đọc chuyến • GET /api/trips", caption)
    labels = [label for label, _ in series]
    levels = sorted({row["users"] for _, rows in series for row in rows})
    for position, (axis, metric) in enumerate(zip(axes.flat, metrics)):
        handles = [line(axis, [row["users"] for row in rows], [row[metric] for row in rows], index,
                        linestyle="--" if index > 0 and index % 2 == 0 else "-")
                   for index, (_, rows) in enumerate(series)]
        style_axis(axis, *REPLAY_METRICS[metric])
        axis.set_xticks(levels)
        axis.set_xlabel("Người dùng ảo đồng thời")
        if position == 0:
            legend(figure, handles, labels, top=0.825)
    save(figure, output / "compare-get.png")


def plot_booking(series, caption, output):
    figure, axes = plt.subplots(2, 3, figsize=(12, 7.6))
    top = 0.745 - 0.055 * (ceil(len(series) / 3) - 1)
    figure.subplots_adjust(left=0.09, right=0.98, bottom=0.08, top=top, wspace=0.36, hspace=0.57)
    levels = sorted({row["users"] for _, row in series})
    level_label = f" • {levels[0]} người dùng ảo" if len(levels) == 1 else ""
    header(figure, f"Tải đặt vé • POST /api/bookings{level_label}", caption)
    labels = [label if len(levels) == 1 else f"{label} ({row['users']} người dùng ảo)" for label, row in series]
    for position, (axis, (metric, title_and_unit)) in enumerate(zip(axes.flat, REPLAY_METRICS.items())):
        values = [row[metric] for _, row in series]
        bars = axis.bar(range(len(series)), values, width=0.55,
                        color=[COLORS[index % len(COLORS)] for index in range(len(series))])
        style_axis(axis, *title_and_unit)
        axis.set_xticks([])
        axis.set_ylim(0, max(values) * 1.26 if max(values) > 0 else 0.5)
        axis.bar_label(bars, labels=[number(value) for value in values], padding=5, fontsize=9, color=TEXT)
        if position == 0:
            legend(figure, list(bars), labels, top=0.825)
    save(figure, output / "compare-booking.png")


def plot_expanded(path, output):
    if path.is_dir():
        path = path / "summary.csv"
    rows = read_csv(path)
    totals = sorted((row for row in rows if row["endpoint"] == "Aggregated"), key=lambda row: int(row["users"]))
    if not totals:
        raise ValueError(f"No aggregated load rows in {path}")
    figure, axes = plt.subplots(2, 2, figsize=(11.5, 8.8))
    figure.subplots_adjust(left=0.09, right=0.97, bottom=0.15, top=0.8, wspace=0.27, hspace=0.65)
    header(figure, "Tải tăng • phiên đặt vé hỗn hợp",
           "Mỗi mức đo cùng kịch bản Pha 2. RPS tổng tính cả lỗi và phản hồi hết ghế.")
    levels = [int(row["users"]) for row in totals]
    axis_metrics = (
        ("Thông lượng", "Request/giây", (("rps", "RPS tổng"), ("successful_rps", "RPS thành công"))),
        ("Độ trễ toàn bộ yêu cầu", "ms", (("p95_ms", "p95"), ("p99_ms", "p99"))),
        ("Lỗi và xung đột ghế", "Yêu cầu", (("failures", "Lỗi"), ("seat_conflicts", "Hết ghế"))),
    )
    for axis, (title, unit, metrics) in zip(axes.flat, axis_metrics):
        for index, (metric, label) in enumerate(metrics):
            handles = line(axis, levels, [float(row[metric]) for row in totals], index,
                           linestyle="--" if index else "-")
            handles.set_label(label)
        style_axis(axis, title, unit)
        axis.legend(frameon=False, loc="upper left", fontsize=8.5, ncols=2)
    counts_axis = axes.flat[2]
    counts_axis.set_ylim(0, max(1, counts_axis.get_ylim()[1]))
    counts_axis.yaxis.set_major_locator(MaxNLocator(5, integer=True))
    axis = axes.flat[3]
    endpoint_handles, endpoint_labels = [], []
    for index, (endpoint, label) in enumerate(ENDPOINTS.items()):
        values = {int(row["users"]): float(row["p95_ms"]) for row in rows
                  if row["endpoint"] == endpoint and row["p95_ms"]}
        if values:
            endpoint_handles.append(line(axis, levels, [values.get(level, float("nan")) for level in levels], index))
            endpoint_labels.append(label)
    style_axis(axis, "Độ trễ p95 theo thao tác", "ms")
    if endpoint_handles:
        legend(figure, endpoint_handles, endpoint_labels, top=0.086)
    for axis in axes.flat:
        axis.set_xticks(levels)
        axis.set_xlabel("Người dùng ảo đồng thời")
    save(figure, output / "expanded-workload.png")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--replay", metavar="LABEL=DIRECTORY", action="append", default=[])
    parser.add_argument("--expanded", metavar="DIRECTORY_OR_CSV", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--note", default="Màu sắc theo nguồn số liệu trong chú giải. Đọc chênh lệch theo môi trường và cấu hình đo.",
                        help="Caption describing the environments and comparison")
    args = parser.parse_args()
    if not args.replay and not args.expanded:
        parser.error("Provide at least one --replay or --expanded source")
    replays = []
    for value in args.replay:
        label, separator, path = value.partition("=")
        if not separator or not label.strip() or not path.strip():
            parser.error("Use --replay 'LABEL=DIRECTORY'")
        replays.append((label.strip(), Path(path)))
    plt.rcParams.update({"font.family": "DejaVu Sans", "font.size": 10, "text.color": TEXT,
                         "axes.labelcolor": TEXT, "axes.titlecolor": TEXT,
                         "xtick.color": SUBTLE, "ytick.color": SUBTLE})
    args.output.mkdir(parents=True, exist_ok=True)
    if replays:
        get_metrics = ("rps", "p95_ms", "java_cpu_avg_pct", "java_rss_max_mib")
        get_series = [(label, read_replay(path, "baseline_summary.csv", get_metrics)) for label, path in replays]
        booking_series = [(label, row) for label, path in replays
                          for row in read_replay(path, "booking_summary.csv", REPLAY_METRICS)]
        plot_get(get_series, args.note, args.output)
        plot_booking(booking_series, args.note, args.output)
    if args.expanded:
        plot_expanded(args.expanded, args.output)


if __name__ == "__main__":
    main()

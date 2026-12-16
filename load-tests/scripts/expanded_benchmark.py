"""Measure an expanded booking workload on a dedicated, empty benchmark database."""

import argparse
import csv
import json
import math
import os
import random
import secrets
import sys
import time
from collections import Counter
from datetime import datetime, time as clock_time, timedelta, timezone
from importlib.metadata import version
from pathlib import Path
from statistics import mean
from uuid import uuid4
from zoneinfo import ZoneInfo

# Locust initializes gevent before importing the HTTP or database clients.
from locust import HttpUser, between, task
from locust.env import Environment

import bcrypt
import gevent
import psycopg
import psutil
import requests
from gevent.event import Event


SEAT_CAPACITY = 36
TASK_WEIGHTS = {
    "search by route and date": 12,
    "list trips": 3,
    "view trip details": 8,
    "create booking": 4,
    "view booking history": 2,
    "cancel a previous booking": 1,
}
TRACKED_ENDPOINTS = (
    "GET /api/trips [filtered]", "GET /api/trips", "GET /api/trips/{id}",
    "POST /api/bookings", "GET /api/users/me/bookings", "DELETE /api/bookings/{id}",
)


def seed_fixture(connection, users):
    password = "Bench!" + secrets.token_urlsafe(18)
    password_hash = bcrypt.hashpw(password.encode(), bcrypt.gensalt(rounds=10)).decode()
    first_day = datetime.now(ZoneInfo("Asia/Ho_Chi_Minh")).date() + timedelta(days=1)
    emails = [f"loadtest-{index:02d}@example.invalid" for index in range(1, users + 1)]
    groups = []
    with connection.transaction():
        if connection.execute("""
            SELECT EXISTS (SELECT 1 FROM users) OR EXISTS (SELECT 1 FROM trips)
                OR EXISTS (SELECT 1 FROM bookings) OR EXISTS (SELECT 1 FROM bus_operators)
        """).fetchone()[0]:
            raise ValueError("Use a fresh benchmark database initialized by Flyway")
        with connection.cursor() as cursor:
            cursor.executemany("""
                INSERT INTO users (full_name, email, password, phone, role_id, email_verified)
                SELECT 'Benchmark User', %s, %s, '0901234567', id, true
                FROM roles WHERE name = 'USER'
            """, [(email, password_hash) for email in emails])
        operator = connection.execute("""
            INSERT INTO bus_operators (name, address, phone, email, status)
            VALUES ('Benchmark Bus', 'Ha Noi', '0901234567', 'operator@example.invalid', 'ACTIVE')
            RETURNING id
        """).fetchone()[0]
        stops = dict(connection.execute("""
            INSERT INTO locations (name, province, address) VALUES
                ('My Dinh', 'Ha Noi', 'Pham Hung'), ('Hai Phong', 'Hai Phong', 'Duong 5'),
                ('Ninh Binh', 'Ninh Binh', 'Tran Hung Dao'), ('Thanh Hoa', 'Thanh Hoa', 'Le Loi')
            RETURNING name, id
        """).fetchall())
        destinations = [("Hai Phong", 120, 180000), ("Ninh Binh", 130, 190000),
                        ("Thanh Hoa", 180, 230000)]
        for index, (destination, minutes, price) in enumerate(destinations):
            route = connection.execute("""
                INSERT INTO routes (origin_id, destination_id, estimated_duration_minutes, status)
                VALUES (%s, %s, %s, 'ACTIVE') RETURNING id
            """, (stops["My Dinh"], stops[destination], minutes)).fetchone()[0]
            vehicles = [connection.execute("""
                INSERT INTO vehicles (operator_id, license_plate, vehicle_type, seat_capacity, status)
                VALUES (%s, %s, 'BUS', %s, 'ACTIVE') RETURNING id
            """, (operator, f"BENCH-{index}-{bus}", SEAT_CAPACITY)).fetchone()[0]
                for bus in range(2)]
            for day_offset in range(4):
                day = first_day + timedelta(days=day_offset)
                ids = [row[0] for row in connection.execute("""
                    INSERT INTO trips (route_id, vehicle_id, departure_time, arrival_time,
                                       price, available_seats, status)
                    SELECT %s, CASE WHEN number %% 2 = 0 THEN %s ELSE %s END,
                           %s + number * interval '2 hours',
                           %s + number * interval '2 hours' + %s * interval '1 minute',
                           %s, %s, 'SCHEDULED'
                    FROM generate_series(0, 5) AS number RETURNING id
                """, (route, *vehicles, datetime.combine(day, clock_time(6)),
                      datetime.combine(day, clock_time(6)), minutes, price, SEAT_CAPACITY)).fetchall()]
                groups.append(({"originId": stops["My Dinh"], "destinationId": stops[destination],
                                "departureDate": day.isoformat()}, ids))
    return emails, password, groups


def get_tokens(host, emails, password, groups):
    with requests.Session() as client:
        client.trust_env = False
        params, trips = groups[0]
        response = client.get(f"{host}/api/trips", params=params, timeout=15)
        response.raise_for_status()
        if {trip["id"] for trip in response.json()} != set(trips):
            raise ValueError("The backend did not return the seeded trips for the first route and day")
        tokens = []
        for email in emails:
            response = client.post(f"{host}/api/auth/login", json={"email": email, "password": password},
                                   timeout=15)
            if response.status_code != 200:
                raise ValueError(f"Test login returned {response.status_code} after {len(tokens)} logins. "
                                 "Check the isolated backend and its login setup limit.")
            tokens.append(response.json()["token"])
    return tokens


class ExpandedBookingUser(HttpUser):
    wait_time = between(0.3, 0.7)

    def on_start(self):
        self.headers = {"Authorization": f"Bearer {next(self.environment.fixture_tokens)}"}
        self.rng = random.Random(next(self.environment.fixture_seeds))
        self.visible = self.rng.choice(self.environment.trip_groups)[1]
        self.bookings = []

    @task(TASK_WEIGHTS["search by route and date"])
    def search(self):
        params, self.visible = self.rng.choice(self.environment.trip_groups)
        self.get("/api/trips", TRACKED_ENDPOINTS[0], params=params)

    @task(TASK_WEIGHTS["list trips"])
    def list_trips(self):
        self.get("/api/trips", TRACKED_ENDPOINTS[1])

    @task(TASK_WEIGHTS["view trip details"])
    def trip_detail(self):
        self.get(f"/api/trips/{self.rng.choice(self.visible)}", TRACKED_ENDPOINTS[2])

    @task(TASK_WEIGHTS["create booking"])
    def book(self):
        with self.client.post(
            "/api/bookings", name=TRACKED_ENDPOINTS[3],
            headers={**self.headers, "Idempotency-Key": str(uuid4())},
            json={"tripId": self.rng.choice(self.visible), "passengerName": "Load Test",
                  "passengerPhone": "0901234567", "quantity": 1},
            timeout=15, catch_response=True,
        ) as response:
            if response.status_code == 0:
                return
            if response.status_code == 409:
                try:
                    error = response.json().get("error")
                except (ValueError, AttributeError):
                    error = None
                if error == "INSUFFICIENT_SEATS":
                    response.request_meta["name"] += " [409 INSUFFICIENT_SEATS]"
                    response.success()
                    return
            if response.status_code != 201:
                response.failure(f"Expected 201, received {response.status_code}")
                return
            try:
                booking = response.json()
                booking_id = booking["id"]
                if type(booking_id) is not int or booking_id <= 0 or booking["status"] != "CONFIRMED":
                    raise ValueError("Invalid booking")
            except (ValueError, TypeError, KeyError):
                response.failure("Booking response missing a confirmed booking ID")
                return
            self.bookings.append(booking_id)

    @task(TASK_WEIGHTS["view booking history"])
    def history(self):
        self.get("/api/users/me/bookings", TRACKED_ENDPOINTS[4], headers=self.headers)

    def get(self, path, name, **kwargs):
        with self.client.get(path, name=name, timeout=15, catch_response=True, **kwargs) as response:
            if response.status_code not in (0, 200):
                response.failure(f"Expected 200, received {response.status_code}")

    @task(TASK_WEIGHTS["cancel a previous booking"])
    def cancel(self):
        if not self.bookings:
            self.history()
            return
        booking_id = self.bookings[-1]
        with self.client.delete(f"/api/bookings/{booking_id}", name=TRACKED_ENDPOINTS[5],
                                headers=self.headers, timeout=15, catch_response=True) as response:
            if response.status_code == 0:
                return
            try:
                cancelled = response.status_code == 200 and response.json()["status"] == "CANCELLED"
            except (ValueError, KeyError, TypeError):
                cancelled = False
            if cancelled:
                self.bookings.pop()
            else:
                response.failure(f"Expected 200 and CANCELLED, received {response.status_code}")


def seat_check(connection, trip_ids):
    fields = ("trips", "imbalanced_trips", "confirmed_bookings", "cancelled_bookings", "confirmed_seats")
    counts = connection.execute("""
        SELECT count(*), count(*) FILTER (WHERE t.available_seats + b.seats <> v.seat_capacity),
               coalesce(sum(b.confirmed), 0)::int, coalesce(sum(b.cancelled), 0)::int,
               coalesce(sum(b.seats), 0)::int
        FROM trips t JOIN vehicles v ON v.id = t.vehicle_id
        CROSS JOIN LATERAL (
            SELECT count(*) FILTER (WHERE status = 'CONFIRMED') AS confirmed,
                   count(*) FILTER (WHERE status = 'CANCELLED') AS cancelled,
                   coalesce(sum(quantity) FILTER (WHERE status = 'CONFIRMED'), 0) AS seats
            FROM bookings WHERE trip_id = t.id
        ) b WHERE t.id = ANY(%s)
    """, (trip_ids,)).fetchone()
    return dict(zip(fields, counts, strict=True))


def clear_booking_fixture(connection, trip_ids):
    # ISOLATED fixture only. The booking FKs also remove corresponding outbox and replay records.
    with connection.transaction():
        connection.execute("DELETE FROM bookings WHERE trip_id = ANY(%s)", (trip_ids,))
        connection.execute("UPDATE trips SET available_seats = %s WHERE id = ANY(%s)", (SEAT_CAPACITY, trip_ids))


def sample_resources(dsn, java, started, rows):
    with psycopg.connect(dsn, autocommit=True) as connection:
        if java:
            java.cpu_percent(interval=None)
        while True:
            gevent.sleep(1)
            elapsed = time.perf_counter() - started
            connections, locks = connection.execute("""
                SELECT count(*), count(*) FILTER (WHERE wait_event_type = 'Lock')
                FROM pg_stat_activity WHERE datname = current_database() AND pid <> pg_backend_pid()
            """).fetchone()
            rows.append({
                "elapsed_s": round(elapsed, 3),
                "java_cpu_pct": java.cpu_percent(interval=None) if java else "",
                "java_rss_mib": round(java.memory_info().rss / 2**20, 3) if java else "",
                "db_connections": connections,
                "db_waiting_on_locks": locks,
            })


def run_tier(args, host, dsn, users, tokens, groups):
    random.seed(args.seed + users)
    environment = Environment(user_classes=[ExpandedBookingUser], host=host, stop_timeout=17)
    environment.fixture_tokens = iter(tokens[:users])
    environment.fixture_seeds = iter(range(args.seed, args.seed + users))
    environment.trip_groups = groups
    runner = environment.create_local_runner()
    spawned = Event()
    window_start = float("inf")
    samples = []

    @environment.events.spawning_complete.add_listener
    def on_spawn(user_count, **kwargs):
        spawned.set()

    @environment.events.request.add_listener
    def on_request(name, response_time, response, exception, start_time, **kwargs):
        if window_start <= start_time < window_start + args.duration:
            samples.append({
                "elapsed_s": round(start_time - window_start, 6), "endpoint": name,
                "status": response.status_code if response is not None else 0,
                "latency_ms": round(response_time, 3), "failed": int(exception is not None),
                "failure_type": type(exception).__name__ if exception is not None else "",
            })

    task_errors = []

    @environment.events.user_error.add_listener
    def on_user_error(user_instance, exception, tb, **kwargs):
        task_errors.append(type(exception).__name__)

    java = psutil.Process(args.java_pid) if args.java_pid else None
    resources = []
    try:
        runner.start(users, spawn_rate=args.spawn_rate)
        if not spawned.wait(timeout=15 + users / args.spawn_rate):
            raise RuntimeError("Locust did not reach the requested users")
        gevent.sleep(args.warmup)
        resource_start = time.perf_counter()
        window_start = time.time()
        monitor = gevent.spawn(sample_resources, dsn, java, resource_start, resources)
        try:
            gevent.sleep(args.duration)
        finally:
            monitor.kill()
        if monitor.exception:
            raise monitor.exception
    finally:
        runner.quit()
    return samples, resources, Counter(task_errors), window_start


def percentile(values, fraction):
    return values[math.ceil(len(values) * fraction) - 1] if values else ""


def summarize(samples, users, duration):
    names = ("Aggregated", *TRACKED_ENDPOINTS)
    for name in names:
        selected = samples if name == "Aggregated" else [r for r in samples if r["endpoint"].split(" [409")[0] == name]
        latencies = sorted(row["latency_ms"] for row in selected)
        failures = sum(row["failed"] for row in selected)
        full = sum("[409 INSUFFICIENT_SEATS]" in row["endpoint"] for row in selected)
        yield {"users": users, "endpoint": name, "requests": len(selected), "failures": failures,
               "seat_conflicts": full, "rps": round(len(selected) / duration, 3),
               "successful_rps": round((len(selected) - failures - full) / duration, 3),
               "error_pct": round(100 * failures / len(selected), 4) if selected else "",
               "avg_ms": round(mean(latencies), 3) if latencies else "", "p50_ms": percentile(latencies, .5),
               "p95_ms": percentile(latencies, .95), "p99_ms": percentile(latencies, .99)}


def write_csv(path, rows, fields=None):
    with path.open("w", newline="", encoding="utf-8") as destination:
        writer = csv.DictWriter(destination, fieldnames=fields or rows[0].keys())
        writer.writeheader()
        writer.writerows(rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", required=True, help="Direct URL of the isolated backend")
    parser.add_argument("--output", required=True, type=Path, help="New results directory")
    parser.add_argument("--users", nargs="+", type=int, default=[20, 40, 60])
    parser.add_argument("--spawn-rate", type=int, default=10)
    parser.add_argument("--warmup", type=int, default=20, help="Seconds after all users spawn")
    parser.add_argument("--duration", type=int, default=60, help="Measured seconds per level")
    parser.add_argument("--java-pid", type=int, help="Optional Java process PID for CPU/RSS sampling")
    parser.add_argument("--seed", type=int, default=1205)
    args = parser.parse_args()
    if min(*args.users, args.spawn_rate, args.warmup, args.duration) <= 0 or len(set(args.users)) != len(args.users):
        parser.error("Users, spawn rate and durations must be positive. Use distinct user counts.")
    dsn = os.environ.get("BUSBOOKING_BENCH_DSN")
    if not dsn:
        parser.error("Set BUSBOOKING_BENCH_DSN to the new isolated benchmark database")
    host = args.host.rstrip("/")
    args.output.mkdir(parents=True, exist_ok=False)
    summaries, audits, windows = [], [], []
    failed = False
    with psycopg.connect(dsn, autocommit=True) as connection:
        emails, password, groups = seed_fixture(connection, max(args.users))
        tokens = get_tokens(host, emails, password, groups)
        trip_ids = [trip_id for _, ids in groups for trip_id in ids]
        manifest = {"levels": args.users, "duration_seconds": args.duration, "warmup_seconds": args.warmup,
                    "spawn_rate": args.spawn_rate, "wait_time_seconds": [0.3, 0.7], "task_weights": TASK_WEIGHTS,
                    "trip_count": len(trip_ids), "search_groups": [params for params, _ in groups],
                    "seats_per_trip": SEAT_CAPACITY, "total_fixture_accounts": len(emails),
                    "seed": args.seed, "host": host, "windows": windows,
                    "locust_version": version("locust"), "psutil_version": version("psutil"),
                    "postgres_server_version": connection.info.server_version, "python_version": sys.version}
        for index, users in enumerate(args.users):
            print(f"Running {users} VU at {args.spawn_rate} VU/s, {args.warmup}s warm-up, {args.duration}s measured",
                  flush=True)
            prefix = args.output / f"u{users}"
            samples, resources, task_errors, started = run_tier(args, host, dsn, users, tokens, groups)
            audit = seat_check(connection, trip_ids)
            audits.append({"users": users, **audit})
            summaries.extend(summarize(samples, users, args.duration))
            windows.append({"users": users, "started_at_utc": datetime.fromtimestamp(started, timezone.utc).isoformat(),
                            "uncaught_user_errors": dict(task_errors)})
            write_csv(prefix.with_name(prefix.name + "_requests.csv"), samples,
                      ("elapsed_s", "endpoint", "status", "latency_ms", "failed", "failure_type"))
            write_csv(prefix.with_name(prefix.name + "_resources.csv"), resources,
                      ("elapsed_s", "java_cpu_pct", "java_rss_mib", "db_connections", "db_waiting_on_locks"))
            write_csv(args.output / "summary.csv", summaries)
            write_csv(args.output / "seat-check.csv", audits)
            (args.output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
            failed |= (not samples or bool(task_errors) or any(row["failed"] for row in samples)
                       or audit["trips"] != len(trip_ids) or audit["imbalanced_trips"] != 0)
            if index + 1 < len(args.users):
                clear_booking_fixture(connection, trip_ids)
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())

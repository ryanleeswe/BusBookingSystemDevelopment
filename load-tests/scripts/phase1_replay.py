"""Replay the original read and booking workloads against one executable JAR."""

import argparse
import base64
import csv
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import secrets
from statistics import mean
import subprocess
import sys
import time
from urllib.parse import urlsplit

import psutil
import requests


SCRIPTS = Path(__file__).resolve().parent
LEVELS = (1, 5, 10, 20)
TRIP_ID = 3
JVM_ARGS = ('-Xms256m', '-Xmx1024m', '-Duser.timezone=UTC')
HISTORICAL_JAR_SHA256 = '64da53747b23a455d370e9385d333f16a59dc49bb17944bda664f5e249e734ee'


def psql_command(args):
    if args.db_container:
        return ['docker', 'exec', '-i', '-e', 'PGPASSWORD', '-e', 'PGCLIENTENCODING',
                args.db_container, 'psql', '-h', '127.0.0.1', '-p', '5432']
    return ['psql', '-h', '127.0.0.1', '-p', str(args.db_port)]


def psql(args, password, sql, *, single_transaction=False):
    command = psql_command(args) + ['-X', '-qAt', '-v', 'ON_ERROR_STOP=1', '-w',
                                   '-U', args.db_user, '-d', args.db_name, '-f', '-']
    if single_transaction:
        command.append('-1')
    return subprocess.run(command, input=sql, encoding='utf-8', capture_output=True,
                          env={**os.environ, 'PGPASSWORD': password, 'PGCLIENTENCODING': 'UTF8'},
                          check=True).stdout.strip()


def run_http(session, method, url, status, **kwargs):
    response = session.request(method, url, timeout=15, **kwargs)
    if response.status_code != status:
        raise RuntimeError(f'{method} {url}: expected {status}, got {response.status_code}')
    return response


def wait_for_backend(session, backend, url):
    end = time.monotonic() + 150
    while backend.poll() is None and time.monotonic() < end:
        try:
            if session.get(url + '/api/trips', timeout=2).status_code == 200:
                return
        except requests.RequestException:
            pass
        time.sleep(2)
    raise RuntimeError('Backend readiness failed. See backend.log in the output directory.')


def booking_token(session, url, mailpit_url):
    email = f'loadtest-{secrets.token_hex(6)}@example.com'
    password = 'LoadTestA1!' + secrets.token_urlsafe(12)
    run_http(session, 'POST', url + '/api/auth/register', 201, json={
        'fullName': 'Kaggle Load Test', 'email': email, 'password': password, 'phone': '0901234567',
    })
    for _ in range(30):
        mail = session.get(mailpit_url + '/view/latest.txt', params={'query': f'to:{email}'}, timeout=5)
        if mail.ok:
            codes = re.findall(r'^Mã xác minh email của bạn:\s*(\d{6})\s*$', mail.text, re.MULTILINE)
            if len(codes) == 1:
                break
        time.sleep(1)
    else:
        raise RuntimeError('Mailpit did not receive one six-digit OTP for the test user.')
    run_http(session, 'POST', url + '/api/auth/verify-email', 204, json={'email': email, 'code': codes[0]})
    response = run_http(session, 'POST', url + '/api/auth/login', 200, json={'email': email, 'password': password})
    token = response.json()['token']
    account = run_http(session, 'GET', url + '/api/auth/me', 200, headers={'Authorization': f'Bearer {token}'})
    if account.json().get('role') != 'USER':
        raise RuntimeError('The account for the booking workload must have the USER role.')
    return token


def create_booking_trips(args, password, count, start_days, spacing):
    return json.loads(psql(args, password, f"""
        WITH template AS (
            SELECT t.route_id, t.vehicle_id, t.price, v.seat_capacity
            FROM trips t
            JOIN vehicles v ON v.id = t.vehicle_id
            JOIN routes r ON r.id = t.route_id
            WHERE t.status = 'SCHEDULED' AND v.status = 'ACTIVE' AND r.status = 'ACTIVE'
              AND v.seat_capacity = 4
            ORDER BY t.id LIMIT 1
        ), created AS (
            INSERT INTO trips (route_id, vehicle_id, departure_time, arrival_time,
                               price, available_seats, status)
            SELECT t.route_id, t.vehicle_id,
                   CURRENT_TIMESTAMP + INTERVAL '{start_days} days' + g.n * INTERVAL '{spacing}',
                   CURRENT_TIMESTAMP + INTERVAL '{start_days} days' + g.n * INTERVAL '{spacing}'
                       + INTERVAL '4 hours',
                   t.price, t.seat_capacity, 'SCHEDULED'
            FROM template t CROSS JOIN generate_series(1, {count}) g(n)
            RETURNING id
        )
        SELECT COALESCE(json_agg(id ORDER BY id), '[]'::json) FROM created;
    """))


def seat_check(args, password, trip_ids):
    ids = ','.join(str(int(trip_id)) for trip_id in trip_ids)
    checked, mismatched, confirmed = psql(args, password, f"""
        SELECT count(*), count(*) FILTER (WHERE available_seats + confirmed <> seat_capacity),
               COALESCE(sum(confirmed), 0)
        FROM trips t JOIN vehicles v ON v.id = t.vehicle_id
        CROSS JOIN LATERAL (
            SELECT COALESCE(sum(quantity), 0) AS confirmed
            FROM bookings WHERE trip_id = t.id AND status = 'CONFIRMED'
        ) booking_totals
        WHERE t.id = ANY(ARRAY[{ids}]::bigint[]);
    """).split('|')
    return dict(checked=int(checked), mismatched=int(mismatched), confirmed=int(confirmed))


def write_csv(path, rows):
    with path.open('w', newline='', encoding='utf-8') as output:
        writer = csv.DictWriter(output, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def read_java_process(backend):
    process = psutil.Process(backend.pid)
    # Windows' Java shortcut can spawn the actual JVM in a child process.
    java_children = [child for child in process.children(recursive=True)
                     if child.name().lower() in ('java', 'java.exe')]
    return java_children[-1] if java_children else process


def locust_run(args, url, java_process, name, script, users, variables):
    prefix = args.output / name
    command = [sys.executable, '-m', 'locust', '-f', str(SCRIPTS / script), '--headless',
               '--host', url, '-u', str(users), '-r', str(min(users, 5)), '-t', f'{args.duration_seconds}s',
               '--csv', str(prefix), '--only-summary', '--stop-timeout', '5']
    if name == 'booking_u20':
        java_process.cpu_percent(interval=None)
    started = time.monotonic()
    samples = []
    print(f'{name}: {users} users, {args.duration_seconds}s', flush=True)
    with prefix.with_suffix('.console.log').open('w', encoding='utf-8') as log:
        with subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT,
                              env={**os.environ, **variables}) as client:
            if name != 'booking_u20':
                java_process.cpu_percent(interval=None)
            while client.poll() is None:
                samples.append(dict(elapsed_s=time.monotonic() - started,
                                    java_cpu_pct=java_process.cpu_percent(interval=None),
                                    java_rss_mib=java_process.memory_info().rss / 1024**2))
                time.sleep(1)
    if not samples or not (args.output / f'{name}_stats.csv').is_file():
        raise RuntimeError(f'{name} did not produce load statistics. See {name}.console.log.')
    write_csv(args.output / f'{name}_resources.csv', samples)
    with (args.output / f'{name}_stats.csv').open(newline='', encoding='utf-8') as handle:
        stats = next(row for row in csv.DictReader(handle) if row['Name'].lower() == 'aggregated')
    count = int(stats['Request Count'])
    failures = int(stats['Failure Count'])
    if not count:
        raise RuntimeError(f'{name} recorded no requests. See {name}.console.log.')
    return dict(workload=name, users=users, duration_seconds=args.duration_seconds, requests=count,
                failures=failures, error_pct=100 * failures / count, rps=float(stats['Requests/s']),
                avg_ms=float(stats['Average Response Time']), p50_ms=float(stats['50%']),
                p95_ms=float(stats['95%']), p99_ms=float(stats['99%']),
                java_cpu_avg_pct=mean(sample['java_cpu_pct'] for sample in samples),
                java_rss_max_mib=max(sample['java_rss_mib'] for sample in samples), exit_code=client.returncode)


def sha256(path):
    with path.open('rb') as handle:
        return hashlib.file_digest(handle, 'sha256').hexdigest()


def version(command):
    result = subprocess.run(command, capture_output=True, text=True, check=True)
    return (result.stdout or result.stderr).splitlines()[0].strip()


def capture_manifest(args, password):
    cpuinfo = Path('/proc/cpuinfo')
    cpu_model = platform.processor()
    if cpuinfo.is_file():
        cpu_model = next((line.partition(':')[2].strip() for line in cpuinfo.read_text().splitlines()
                          if line.startswith('model name')), cpu_model)
    affinity = getattr(os, 'sched_getaffinity', None)
    cpu_quota = Path('/sys/fs/cgroup/cpu.max')
    jar_digest = sha256(args.jar)
    pg_settings = psql(args, password, """
        SELECT name || '|' || current_setting(name)
        FROM unnest(ARRAY['server_version', 'max_connections', 'shared_buffers', 'TimeZone',
                          'synchronous_commit', 'fsync']) AS settings(name)
        UNION ALL SELECT 'lc_collate|' || datcollate FROM pg_database WHERE datname = current_database()
        UNION ALL SELECT 'lc_ctype|' || datctype FROM pg_database WHERE datname = current_database();
    """)
    return dict(
        timestamp_utc=datetime.now(timezone.utc).isoformat(), platform=platform.platform(), cpu_model=cpu_model,
        logical_cpus=psutil.cpu_count(), process_affinity_cpus=len(affinity(0)) if affinity else None,
        cpu_quota=cpu_quota.read_text().strip() if cpu_quota.is_file() else None,
        ram_total_gib=round(psutil.virtual_memory().total / 1024**3, 2),
        jar_filename=args.jar.name, jar_sha256=jar_digest, historical_jar_match=jar_digest == HISTORICAL_JAR_SHA256,
        seed_filename=args.seed.name, seed_sha256=sha256(args.seed),
        script_sha256={name: sha256(SCRIPTS / name) for name in
                       ('phase1_replay.py', 'get_trip_locust.py', 'post_booking_locust.py')},
        java_version=version([args.java, '-version']), jvm_args=JVM_ARGS, profile='dev',
        postgres_client_version=version(psql_command(args) + ['--version']),
        postgres_settings=dict(line.split('|', 1) for line in pg_settings.splitlines()),
        python_version=platform.python_version(), psutil_version=psutil.__version__, requests_version=requests.__version__,
        locust_version=version([sys.executable, '-m', 'locust', '--version']),
        get_users=LEVELS, post_users=20, duration_seconds=args.duration_seconds, spawn_rate_rule='min(users, 5)',
        stop_timeout_seconds=5, wait_time_seconds=[0.2, 0.6], get_detail_id=TRIP_ID,
        preliminary_booking_trips=200, measured_booking_trips=1000, seats_per_trip=4,
        get_task_weights={'list': 3, 'detail': 1}, stats_cutoff='Locust *_stats.csv snapshot, including ramp-up',
        resources='Java process only, psutil ~1s, mean per-core CPU %, maximum RSS in MiB',
        postgres_placement='Docker container' if args.db_container else 'native psql',
    )


def run_replay(args, password):
    args.output.mkdir(parents=True, exist_ok=False)
    if psql(args, password, "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public';") != '0':
        raise RuntimeError('Use a freshly created benchmark database with an empty public schema.')
    manifest = capture_manifest(args, password)
    (args.output / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
    url = f'http://127.0.0.1:{args.api_port}'
    jdbc_url = f'jdbc:postgresql://127.0.0.1:{args.db_port}/{args.db_name}'
    with requests.Session() as session:
        session.trust_env = False
        run_http(session, 'GET', args.mailpit_url + '/api/v1/messages', 200)
        app_env = {**os.environ,
                   'SPRING_PROFILES_ACTIVE': 'dev', 'SERVER_PORT': str(args.api_port),
                   'SERVER_ADDRESS': '127.0.0.1', 'SPRING_DATASOURCE_URL': jdbc_url,
                   'SPRING_DATASOURCE_USERNAME': args.db_user, 'SPRING_DATASOURCE_PASSWORD': password,
                   'DB_URL': jdbc_url, 'DB_USERNAME': args.db_user, 'DB_PASSWORD': password,
                   'SPRING_FLYWAY_ENABLED': 'true', 'SPRING_JPA_HIBERNATE_DDL_AUTO': 'validate',
                   'JWT_SECRET': base64.b64encode(secrets.token_bytes(48)).decode(),
                   'EMAIL_OTP_SECRET': base64.b64encode(secrets.token_bytes(48)).decode(),
                   'BOOTSTRAP_SUPER_ADMIN_ENABLED': 'false', 'SMTP_HOST': '127.0.0.1',
                   'SMTP_PORT': str(args.smtp_port), 'SPRING_MAIL_HOST': '127.0.0.1',
                   'SPRING_MAIL_PORT': str(args.smtp_port)}
        with (args.output / 'backend.log').open('w', encoding='utf-8') as log:
            backend = subprocess.Popen([args.java, *JVM_ARGS, '-jar', str(args.jar.resolve())],
                                       env=app_env, stdout=log, stderr=subprocess.STDOUT)
            java_process = None
            try:
                wait_for_backend(session, backend, url)
                java_process = read_java_process(backend)
                psql(args, password, args.seed.read_text(encoding='utf-8'), single_transaction=True)
                observed = run_http(session, 'GET', url + '/api/trips', 200).json()
                detail_url = f'{url}/api/trips/{TRIP_ID}'
                detail = run_http(session, 'GET', detail_url, 200).json()
                if not isinstance(observed, list) or {trip['id'] for trip in observed} != {1, 2, 3, 4, 5}:
                    raise RuntimeError('GET list did not return the five historical fixture trips.')
                if detail['status'] != 'CANCELLED':
                    raise RuntimeError('Historical detail trip 3 must have status CANCELLED.')
                run_http(session, 'GET', detail_url, 200)
                reads = [locust_run(args, url, java_process, f'read_u{users}', 'get_trip_locust.py', users,
                                    {'BUSBOOKING_TRIP_ID': str(TRIP_ID)}) for users in LEVELS]
                write_csv(args.output / 'baseline_summary.csv', reads)
                token = booking_token(session, url, args.mailpit_url)
                preliminary = create_booking_trips(args, password, 200, 30, '1 day')
                if preliminary != list(range(6, 206)):
                    raise RuntimeError('Incorrect IDs for the 200 preliminary trips.')
                run_http(session, 'GET', f'{url}/api/trips/{preliminary[0]}', 200)
                measured = create_booking_trips(args, password, 1000, 40, '5 hours')
                if measured != list(range(206, 1206)):
                    raise RuntimeError('Incorrect IDs for the 1,000 measured booking trips.')
                booking = locust_run(args, url, java_process, 'booking_u20', 'post_booking_locust.py', 20,
                                     {'BUSBOOKING_TEST_JWT': token, 'BUSBOOKING_BOOKING_TRIP_IDS': json.dumps(measured)})
                write_csv(args.output / 'booking_summary.csv', [booking])
                balance = seat_check(args, password, measured)
                (args.output / 'seat-check.json').write_text(json.dumps(balance, indent=2) + '\n', encoding='utf-8')
                if any(row['exit_code'] for row in [*reads, booking]) or balance['mismatched'] or balance['checked'] != 1000:
                    raise RuntimeError('Load or seat reconciliation failed. See output directory for evidence.')
            finally:
                if java_process is not None and java_process.pid != backend.pid and java_process.is_running():
                    java_process.terminate()
                if backend.poll() is None:
                    backend.terminate()
                    try:
                        backend.wait(timeout=20)
                    except subprocess.TimeoutExpired:
                        backend.kill()
                        backend.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--seed', default=SCRIPTS.parent / 'datasets/busbooking_seed.sql', type=Path)
    parser.add_argument('--db-name', required=True)
    parser.add_argument('--db-user', required=True)
    parser.add_argument('--db-port', default=5432, type=int)
    parser.add_argument('--db-container', help='Use psql inside this PostgreSQL container on its port 5432.')
    parser.add_argument('--api-port', default=8085, type=int)
    parser.add_argument('--smtp-port', default=1025, type=int)
    parser.add_argument('--mailpit-url', default='http://127.0.0.1:8025')
    parser.add_argument('--java', default='java')
    parser.add_argument('--duration-seconds', default=60, type=int, help='Use the default 60 for measured runs.')
    args = parser.parse_args()
    mailbox = urlsplit(args.mailpit_url)
    if mailbox.scheme != 'http' or mailbox.hostname != '127.0.0.1' or mailbox.username:
        parser.error('--mailpit-url must point to the local test Mailpit via http://127.0.0.1.')
    if not args.jar.is_file() or not args.seed.is_file() or args.duration_seconds <= 0:
        parser.error('Provide an existing JAR and seed file, and a positive duration.')
    password = os.environ.get('DB_PASSWORD')
    if not password:
        parser.error('Set DB_PASSWORD for the isolated benchmark database.')
    try:
        run_replay(args, password)
    except subprocess.CalledProcessError as exc:
        parser.exit(1, f'Command exited {exc.returncode}: {exc.stderr or exc.cmd}\n')


if __name__ == '__main__':
    main()

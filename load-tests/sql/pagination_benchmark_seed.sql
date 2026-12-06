-- Synthetic, deterministic fixture for PostgreSQL pagination benchmarks.
-- Apply only to a fresh test database after Flyway migrations V1-V16.
-- No real customer, booking, or personal data is used.

BEGIN;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM trips)
       OR EXISTS (SELECT 1 FROM routes)
       OR EXISTS (SELECT 1 FROM vehicles)
       OR EXISTS (SELECT 1 FROM locations)
       OR EXISTS (SELECT 1 FROM bus_operators) THEN
        RAISE EXCEPTION 'Pagination benchmark fixture requires empty catalog and trips tables';
    END IF;
END;
$$;

INSERT INTO locations (name, province, address)
SELECT format('Origin %s', lpad(n::text, 3, '0')),
       'Benchmark Origin Province',
       format('Origin address %s', n)
FROM generate_series(1, 30) AS n;

INSERT INTO locations (name, province, address)
SELECT format('Destination %s', lpad(n::text, 3, '0')),
       'Benchmark Destination Province',
       format('Destination address %s', n)
FROM generate_series(1, 30) AS n;

INSERT INTO bus_operators (name, address, phone, email, status)
SELECT format('Benchmark Operator %s', lpad(n::text, 3, '0')),
       format('Operator address %s', n),
       '09' || lpad(n::text, 8, '0'),
       format('benchmark-operator-%s@example.test', n),
       'ACTIVE'
FROM generate_series(1, 10) AS n;

INSERT INTO vehicles (operator_id, license_plate, vehicle_type, seat_capacity, status)
SELECT operator.id,
       '51B' || lpad(n::text, 5, '0'),
       'Sleeper bus',
       44,
       'ACTIVE'
FROM generate_series(1, 100) AS vehicle_seq(n)
JOIN bus_operators operator
  ON operator.name = format(
      'Benchmark Operator %s',
      lpad((1 + ((vehicle_seq.n - 1) % 10))::text, 3, '0')
  );

INSERT INTO routes (origin_id, destination_id, estimated_duration_minutes, status)
SELECT origin.id,
       destination.id,
       240 + ((origin_seq.seq + destination_seq.seq) % 360),
       'ACTIVE'
FROM generate_series(1, 30) AS origin_seq(seq)
JOIN locations origin ON origin.name = format('Origin %s', lpad(origin_seq.seq::text, 3, '0'))
CROSS JOIN generate_series(1, 30) AS destination_seq(seq)
JOIN locations destination
  ON destination.name = format('Destination %s', lpad(destination_seq.seq::text, 3, '0'));

WITH route_map AS (
    SELECT id, row_number() OVER (ORDER BY id) AS sequence_number
    FROM routes
),
vehicle_map AS (
    SELECT id, row_number() OVER (ORDER BY id) AS sequence_number
    FROM vehicles
)
INSERT INTO trips (
    route_id, vehicle_id, departure_time, arrival_time,
    price, available_seats, status
)
SELECT route_map.id,
       vehicle_map.id,
       timestamp '2026-01-01 00:00:00'
           + (((n - 1) * 37) % 365) * interval '1 day'
           + (((n - 1) * 17) % 24) * interval '1 hour',
       timestamp '2026-01-01 00:00:00'
           + (((n - 1) * 37) % 365) * interval '1 day'
           + (((n - 1) * 17) % 24) * interval '1 hour'
           + interval '4 hours',
       200000 + (n % 50000),
       44,
       CASE
           WHEN n % 100 < 75 THEN 'SCHEDULED'
           WHEN n % 100 < 85 THEN 'IN_PROGRESS'
           WHEN n % 100 < 95 THEN 'COMPLETED'
           ELSE 'CANCELLED'
       END
FROM generate_series(1, 100000) AS trip_seq(n)
JOIN route_map
  ON route_map.sequence_number = 1 + ((trip_seq.n - 1) % 900)
JOIN vehicle_map
  ON vehicle_map.sequence_number = 1 + ((trip_seq.n * 17) % 100);

ANALYZE locations;
ANALYZE bus_operators;
ANALYZE vehicles;
ANALYZE routes;
ANALYZE trips;

COMMIT;

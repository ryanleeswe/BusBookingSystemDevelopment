ALTER TABLE bookings
    ADD COLUMN expires_at TIMESTAMP,
    ADD COLUMN refund_amount NUMERIC(12, 2) NOT NULL DEFAULT 0,
    ADD COLUMN idempotency_key VARCHAR(128),
    ADD COLUMN request_fingerprint VARCHAR(64);

ALTER TABLE bookings DROP CONSTRAINT ck_bookings_status;
ALTER TABLE bookings ADD CONSTRAINT ck_bookings_status
    CHECK (status IN ('PENDING', 'CONFIRMED', 'CANCELLED', 'EXPIRED'));

CREATE UNIQUE INDEX uk_bookings_user_idempotency_key
    ON bookings (user_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

CREATE INDEX idx_bookings_pending_expiry
    ON bookings (expires_at, id)
    WHERE status = 'PENDING';

CREATE TABLE trip_seats (
    trip_id BIGINT NOT NULL,
    seat_no INTEGER NOT NULL,
    booking_id BIGINT NOT NULL,
    CONSTRAINT pk_trip_seats PRIMARY KEY (trip_id, seat_no),
    CONSTRAINT uk_trip_seats_booking_seat UNIQUE (booking_id, seat_no),
    CONSTRAINT fk_trip_seats_trip FOREIGN KEY (trip_id) REFERENCES trips(id) ON DELETE CASCADE,
    CONSTRAINT fk_trip_seats_booking FOREIGN KEY (booking_id) REFERENCES bookings(id) ON DELETE CASCADE,
    CONSTRAINT ck_trip_seats_positive CHECK (seat_no > 0)
);

CREATE INDEX idx_trip_seats_booking ON trip_seats (booking_id);

-- Preserve the existing confirmed reservations as occupied seats during the transition.
WITH ordered_bookings AS (
    SELECT b.id AS booking_id,
           b.trip_id,
           b.quantity,
           COALESCE(SUM(b.quantity) OVER (
               PARTITION BY b.trip_id ORDER BY b.booked_at, b.id
               ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING
           ), 0)::INTEGER + 1 AS first_seat
    FROM bookings b
    WHERE b.status = 'CONFIRMED'
)
INSERT INTO trip_seats (trip_id, seat_no, booking_id)
SELECT ob.trip_id, ob.first_seat + series.seat_offset, ob.booking_id
FROM ordered_bookings ob
CROSS JOIN LATERAL generate_series(0, ob.quantity - 1) AS series(seat_offset);

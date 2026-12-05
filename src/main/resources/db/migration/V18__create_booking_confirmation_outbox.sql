CREATE TABLE booking_confirmation_outbox (
    booking_id BIGINT PRIMARY KEY REFERENCES bookings(id) ON DELETE CASCADE,
    booking_code VARCHAR(30) NOT NULL,
    user_id BIGINT NOT NULL,
    recipient VARCHAR(100) NOT NULL,
    available_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    attempt BIGINT NOT NULL DEFAULT 0
);

CREATE INDEX booking_confirmation_outbox_ready_idx
    ON booking_confirmation_outbox (available_at, booking_id);

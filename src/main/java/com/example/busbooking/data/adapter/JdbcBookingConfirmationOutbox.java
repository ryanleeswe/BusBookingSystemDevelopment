package com.example.busbooking.data.adapter;

import com.example.busbooking.business.port.notification.BookingConfirmationOutbox;
import com.example.busbooking.domain.event.BookingConfirmed;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Repository
public class JdbcBookingConfirmationOutbox implements BookingConfirmationOutbox {
    private final JdbcTemplate jdbc;

    public JdbcBookingConfirmationOutbox(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(BookingConfirmed event) {
        jdbc.update("""
                INSERT INTO booking_confirmation_outbox (booking_id, booking_code, user_id, recipient)
                VALUES (?, ?, ?, (SELECT email FROM users WHERE id = ?))
                """, event.bookingId(), event.bookingCode(), event.userId(), event.userId());
    }

    @Transactional
    public Optional<Delivery> claimNext() {
        // Commit the lease before calling SMTP. Another worker can reclaim it after a crash.
        return jdbc.query("""
                WITH next_event AS (
                    SELECT booking_id FROM booking_confirmation_outbox
                    WHERE available_at <= now()
                    ORDER BY available_at, booking_id
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE booking_confirmation_outbox AS outbox
                SET available_at = now() + interval '2 minutes', attempt = outbox.attempt + 1
                FROM next_event
                WHERE outbox.booking_id = next_event.booking_id
                RETURNING outbox.booking_id, outbox.booking_code, outbox.user_id,
                          outbox.recipient, outbox.attempt
                """, (row, index) -> new Delivery(
                new BookingConfirmed(row.getLong("booking_id"), row.getString("booking_code"), row.getLong("user_id")),
                row.getString("recipient"), row.getLong("attempt"))).stream().findFirst();
    }

    public void complete(Delivery delivery) {
        jdbc.update("DELETE FROM booking_confirmation_outbox WHERE booking_id = ? AND attempt = ?",
                delivery.event().bookingId(), delivery.attempt());
    }

    public record Delivery(BookingConfirmed event, String recipient, long attempt) {
    }
}

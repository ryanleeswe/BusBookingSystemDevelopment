package com.example.busbooking.notification;

import com.example.busbooking.data.adapter.JdbcBookingConfirmationOutbox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.MailException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "booking.outbox.enabled", matchIfMissing = true)
public class BookingConfirmationDispatcher {
    private static final Logger log = LoggerFactory.getLogger(BookingConfirmationDispatcher.class);

    private final JdbcBookingConfirmationOutbox outbox;
    private final BookingConfirmationEmailListener listener;

    public BookingConfirmationDispatcher(JdbcBookingConfirmationOutbox outbox,
                                         BookingConfirmationEmailListener listener) {
        this.outbox = outbox;
        this.listener = listener;
    }

    @Scheduled(fixedDelayString = "${booking.outbox.poll-delay-ms:1000}")
    public void dispatch() {
        for (int index = 0; index < 20; index++) {
            var next = outbox.claimNext();
            if (next.isEmpty()) {
                return;
            }

            var delivery = next.get();
            try {
                listener.onBookingConfirmed(delivery.event(), delivery.recipient());
            } catch (MailException failure) {
                // The event becomes eligible again when the lease expires.
                log.warn("Booking confirmation mail failed for booking {} (attempt {}, {})",
                        delivery.event().bookingId(), delivery.attempt(), failure.getClass().getSimpleName());
                continue;
            }
            outbox.complete(delivery);
        }
    }
}

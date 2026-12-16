package com.example.busbooking.business;

import com.example.busbooking.business.service.StandardBookingCancellationPolicy;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StandardBookingCancellationPolicyTest {
    private final StandardBookingCancellationPolicy policy = new StandardBookingCancellationPolicy();
    private final BigDecimal amount = new BigDecimal("100.00");
    private final LocalDateTime now = LocalDateTime.of(2026, 12, 16, 10, 0);

    @Test
    void appliesRefundPercentAtPolicyBoundaries() {
        assertEquals(new BigDecimal("100.00"),
                policy.refundFor(amount, now.plusHours(24), now));
        assertEquals(new BigDecimal("50.00"),
                policy.refundFor(amount, now.plusHours(6), now));
        assertEquals(new BigDecimal("0.00"),
                policy.refundFor(amount, now.plusHours(5), now));
    }

    @Test
    void rejectsCancellationAtOrAfterDeparture() {
        assertThrows(IllegalStateException.class,
                () -> policy.refundFor(amount, now, now));
        assertThrows(IllegalStateException.class,
                () -> policy.refundFor(amount, now.minusMinutes(1), now));
    }
}

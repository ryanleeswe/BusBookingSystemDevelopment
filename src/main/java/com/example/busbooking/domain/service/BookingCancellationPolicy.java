package com.example.busbooking.domain.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;

/** Cancellation rules: >=24h returns 100%, 6-24h returns 50%, under 6h returns 0%. */
public class BookingCancellationPolicy {
    public BigDecimal refundFor(BigDecimal totalAmount, LocalDateTime departureTime, LocalDateTime now) {
        if (!now.isBefore(departureTime)) {
            throw new IllegalStateException("A booking cannot be cancelled after departure");
        }
        long minutes = java.time.Duration.between(now, departureTime).toMinutes();
        BigDecimal ratio = minutes >= 24 * 60 ? BigDecimal.ONE
                : minutes >= 6 * 60 ? new BigDecimal("0.50") : BigDecimal.ZERO;
        return totalAmount.multiply(ratio).setScale(2, RoundingMode.HALF_UP);
    }
}

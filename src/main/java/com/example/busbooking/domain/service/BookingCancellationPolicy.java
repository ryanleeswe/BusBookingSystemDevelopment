package com.example.busbooking.domain.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public interface BookingCancellationPolicy {
    BigDecimal refundFor(BigDecimal totalAmount, LocalDateTime departureTime, LocalDateTime now);
}

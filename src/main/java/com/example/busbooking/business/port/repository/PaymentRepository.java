package com.example.busbooking.business.port.repository;

import com.example.busbooking.domain.model.Payment;
import java.math.BigDecimal;
import java.util.Optional;

public interface PaymentRepository {
    Payment save(Payment payment);
    Payment update(Payment payment);
    Optional<Payment> findById(Long id);
    Optional<Payment> findByBookingIdAndIdempotencyKey(Long bookingId, String idempotencyKey);
    Optional<Payment> findActiveByBookingId(Long bookingId);
    void refundForBooking(Long bookingId, BigDecimal amount);
}

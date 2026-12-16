package com.example.busbooking.domain.model;

import com.example.busbooking.domain.enums.PaymentStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;

public record Payment(Long id, Long bookingId, String provider, String providerReference,
                      String idempotencyKey, BigDecimal amount, BigDecimal refundedAmount,
                      PaymentStatus status, LocalDateTime createdAt) {
    public Payment complete(boolean success) {
        if (status != PaymentStatus.PENDING) throw new IllegalStateException("Payment is already completed");
        return new Payment(id, bookingId, provider, providerReference, idempotencyKey, amount,
                refundedAmount, success ? PaymentStatus.SUCCEEDED : PaymentStatus.FAILED, createdAt);
    }

    public Payment refund(BigDecimal refund) {
        if (status != PaymentStatus.SUCCEEDED && status != PaymentStatus.PARTIALLY_REFUNDED) return this;
        if (refund == null || refund.signum() <= 0) return this;
        BigDecimal totalRefund = refundedAmount.add(refund);
        if (totalRefund.compareTo(amount) > 0) throw new IllegalArgumentException("Refund exceeds payment amount");
        PaymentStatus next = totalRefund.compareTo(amount) == 0
                ? PaymentStatus.REFUNDED : PaymentStatus.PARTIALLY_REFUNDED;
        return new Payment(id, bookingId, provider, providerReference, idempotencyKey, amount,
                totalRefund, next, createdAt);
    }
}

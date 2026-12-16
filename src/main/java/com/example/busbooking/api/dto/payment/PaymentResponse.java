package com.example.busbooking.api.dto.payment;

import com.example.busbooking.domain.enums.PaymentStatus;
import java.math.BigDecimal;
import java.time.LocalDateTime;

public record PaymentResponse(Long id, Long bookingId, String provider, String providerReference,
                              BigDecimal amount, BigDecimal refundedAmount, PaymentStatus status,
                              LocalDateTime createdAt) {}

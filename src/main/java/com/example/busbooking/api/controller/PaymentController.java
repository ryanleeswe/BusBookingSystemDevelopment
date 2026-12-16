package com.example.busbooking.api.controller;

import com.example.busbooking.api.dto.payment.PaymentResponse;
import com.example.busbooking.api.dto.payment.SimulatedPaymentCallbackRequest;
import com.example.busbooking.business.service.PaymentService;
import com.example.busbooking.domain.exception.ForbiddenOperationException;
import com.example.busbooking.domain.model.Payment;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@SecurityRequirement(name = "bearerAuth")
public class PaymentController {
    private final PaymentService payments;

    public PaymentController(PaymentService payments) { this.payments = payments; }

    @PostMapping("/bookings/{bookingId}/payments")
    @Operation(summary = "Start a simulated payment for an owned pending booking")
    public ResponseEntity<PaymentResponse> start(@PathVariable Long bookingId,
            @RequestHeader("Idempotency-Key") String idempotencyKey, Authentication authentication) {
        return ResponseEntity.status(201).body(toResponse(
                payments.start(userId(authentication), bookingId, idempotencyKey)));
    }

    @PostMapping("/payments/{paymentId}/simulate-callback")
    @Operation(summary = "Demo only: simulate a payment provider success or failure callback")
    public PaymentResponse simulateCallback(@PathVariable Long paymentId,
            @Valid @RequestBody SimulatedPaymentCallbackRequest request, Authentication authentication) {
        return toResponse(payments.simulateCallback(userId(authentication), paymentId, request.outcome()));
    }

    @GetMapping("/payments/{paymentId}")
    public PaymentResponse get(@PathVariable Long paymentId, Authentication authentication) {
        return toResponse(payments.get(userId(authentication), paymentId));
    }

    private PaymentResponse toResponse(Payment payment) {
        return new PaymentResponse(payment.id(), payment.bookingId(), payment.provider(), payment.providerReference(),
                payment.amount(), payment.refundedAmount(), payment.status(), payment.createdAt());
    }

    private Long userId(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new ForbiddenOperationException("Authentication is required");
        }
        try {
            return Long.valueOf(authentication.getName());
        } catch (NumberFormatException ex) {
            throw new ForbiddenOperationException("Authenticated principal must contain a numeric user id");
        }
    }
}

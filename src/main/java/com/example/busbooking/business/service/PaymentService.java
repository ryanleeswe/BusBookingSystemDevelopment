package com.example.busbooking.business.service;

import com.example.busbooking.business.port.payment.PaymentProvider;
import com.example.busbooking.business.port.repository.BookingRepository;
import com.example.busbooking.business.port.repository.PaymentRepository;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.enums.PaymentStatus;
import com.example.busbooking.domain.enums.SimulatedPaymentOutcome;
import com.example.busbooking.domain.exception.ForbiddenOperationException;
import com.example.busbooking.domain.exception.BusinessException;
import com.example.busbooking.domain.exception.PaymentConflictException;
import com.example.busbooking.domain.exception.ResourceNotFoundException;
import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.Payment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Value;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.regex.Pattern;

@Service
public class PaymentService {
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:~-]{1,128}");
    private final BookingRepository bookings;
    private final PaymentRepository payments;
    private final PaymentProvider provider;
    private final BookingService bookingService;
    private final boolean simulationEnabled;

    public PaymentService(BookingRepository bookings, PaymentRepository payments, PaymentProvider provider,
                          BookingService bookingService,
                          @Value("${payments.simulation.enabled:false}") boolean simulationEnabled) {
        this.bookings = bookings;
        this.payments = payments;
        this.provider = provider;
        this.bookingService = bookingService;
        this.simulationEnabled = simulationEnabled;
    }

    @Transactional
    public Payment start(Long userId, Long bookingId, String idempotencyKey) {
        requireSimulationEnabled();
        if (idempotencyKey == null || !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            throw new BusinessException("Idempotency-Key must be 1-128 safe characters");
        }
        Booking booking = lockedBooking(bookingId);
        verifyOwner(userId, booking);
        Optional<Payment> prior = payments.findByBookingIdAndIdempotencyKey(bookingId, idempotencyKey);
        if (prior.isPresent()) return prior.get();
        if (booking.getStatus() != BookingStatus.PENDING || booking.getExpiresAt() == null
                || !LocalDateTime.now().isBefore(booking.getExpiresAt())) {
            throw new PaymentConflictException("Only a live pending booking can start payment");
        }
        if (payments.findActiveByBookingId(bookingId).isPresent()) {
            throw new PaymentConflictException("This booking already has an active payment");
        }
        return payments.save(new Payment(null, bookingId, provider.code(), provider.createReference(),
                idempotencyKey, booking.getTotalAmount(), BigDecimal.ZERO.setScale(2),
                PaymentStatus.PENDING, LocalDateTime.now()));
    }

    @Transactional
    public Payment simulateCallback(Long userId, Long paymentId, SimulatedPaymentOutcome outcome) {
        requireSimulationEnabled();
        Payment initial = payments.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found with id: " + paymentId));
        Booking booking = lockedBooking(initial.bookingId());
        verifyOwner(userId, booking);
        Payment payment = payments.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found with id: " + paymentId));

        if (payment.status() != PaymentStatus.PENDING) {
            if (matchesOutcome(payment.status(), outcome)) return payment;
            throw new PaymentConflictException("Payment already reached a different final outcome");
        }
        boolean succeeded = provider.processSimulatedCallback(outcome);
        if (succeeded) {
            if (booking.getStatus() != BookingStatus.PENDING) {
                throw new PaymentConflictException("Booking is no longer awaiting payment");
            }
            bookingService.confirm(userId, false, booking.getId());
        }
        return payments.update(payment.complete(succeeded));
    }

    @Transactional(readOnly = true)
    public Payment get(Long userId, Long paymentId) {
        Payment payment = payments.findById(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found with id: " + paymentId));
        Booking booking = bookings.findById(payment.bookingId())
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found with id: " + payment.bookingId()));
        verifyOwner(userId, booking);
        return payment;
    }

    private Booking lockedBooking(Long bookingId) {
        return bookings.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found with id: " + bookingId));
    }

    private void verifyOwner(Long userId, Booking booking) {
        if (!booking.getUserId().equals(userId)) throw new ForbiddenOperationException("You do not own this booking");
    }

    private boolean matchesOutcome(PaymentStatus status, SimulatedPaymentOutcome outcome) {
        return outcome == SimulatedPaymentOutcome.SUCCESS
                ? status == PaymentStatus.SUCCEEDED || status == PaymentStatus.PARTIALLY_REFUNDED || status == PaymentStatus.REFUNDED
                : status == PaymentStatus.FAILED;
    }

    private void requireSimulationEnabled() {
        if (!simulationEnabled) throw new PaymentConflictException("Simulated payments are disabled");
    }
}

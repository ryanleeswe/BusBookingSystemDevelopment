package com.example.busbooking.domain.model;

import com.example.busbooking.domain.enums.BookingStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public class Booking {
    private final Long id;
    private final String bookingCode;
    private final Long userId;
    private final Long tripId;
    private final String passengerName;
    private final String passengerPhone;
    private final int quantity;
    private final BigDecimal unitPrice;
    private final BigDecimal totalAmount;
    private final BookingStatus status;
    private final LocalDateTime bookedAt;
    private final LocalDateTime expiresAt;
    private final BigDecimal refundAmount;
    private final String idempotencyKey;
    private final String requestFingerprint;
    private final List<Integer> seatNumbers;

    public Booking(Long id, String bookingCode, Long userId, Long tripId,
                   String passengerName, String passengerPhone, int quantity,
                   BigDecimal unitPrice, BigDecimal totalAmount,
                   BookingStatus status, LocalDateTime bookedAt) {
        this(id, bookingCode, userId, tripId, passengerName, passengerPhone, quantity, unitPrice,
                totalAmount, status, bookedAt, null, BigDecimal.ZERO, null, null, List.of());
    }

    public Booking(Long id, String bookingCode, Long userId, Long tripId,
                   String passengerName, String passengerPhone, int quantity,
                   BigDecimal unitPrice, BigDecimal totalAmount, BookingStatus status,
                   LocalDateTime bookedAt, LocalDateTime expiresAt, BigDecimal refundAmount,
                   String idempotencyKey, String requestFingerprint, List<Integer> seatNumbers) {
        this.id = id;
        this.bookingCode = bookingCode;
        this.userId = userId;
        this.tripId = tripId;
        this.passengerName = passengerName;
        this.passengerPhone = passengerPhone;
        this.quantity = quantity;
        this.unitPrice = unitPrice;
        this.totalAmount = totalAmount;
        this.status = status;
        this.bookedAt = bookedAt;
        this.expiresAt = expiresAt;
        this.refundAmount = refundAmount == null ? BigDecimal.ZERO : refundAmount;
        this.idempotencyKey = idempotencyKey;
        this.requestFingerprint = requestFingerprint;
        this.seatNumbers = seatNumbers == null ? List.of() : List.copyOf(seatNumbers);
    }

    public Long getId() { return id; }
    public String getBookingCode() { return bookingCode; }
    public Long getUserId() { return userId; }
    public Long getTripId() { return tripId; }
    public String getPassengerName() { return passengerName; }
    public String getPassengerPhone() { return passengerPhone; }
    public int getQuantity() { return quantity; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public BookingStatus getStatus() { return status; }
    public LocalDateTime getBookedAt() { return bookedAt; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
    public BigDecimal getRefundAmount() { return refundAmount; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getRequestFingerprint() { return requestFingerprint; }
    public List<Integer> getSeatNumbers() { return seatNumbers; }

    public Booking confirm(LocalDateTime now) {
        requireStatus(BookingStatus.PENDING, "Only a pending booking can be confirmed");
        if (expiresAt != null && !now.isBefore(expiresAt)) {
            throw new IllegalStateException("The seat hold has expired");
        }
        return copy(BookingStatus.CONFIRMED, refundAmount);
    }

    public Booking cancel(BigDecimal refund) {
        if (status != BookingStatus.PENDING && status != BookingStatus.CONFIRMED) {
            throw new IllegalStateException("Only a pending or confirmed booking can be cancelled");
        }
        if (refund == null || refund.signum() < 0 || refund.compareTo(totalAmount) > 0) {
            throw new IllegalArgumentException("Refund must be between zero and the booking total");
        }
        return copy(BookingStatus.CANCELLED, refund);
    }

    public Booking expire(LocalDateTime now) {
        requireStatus(BookingStatus.PENDING, "Only a pending booking can expire");
        if (expiresAt == null || now.isBefore(expiresAt)) {
            throw new IllegalStateException("The seat hold has not expired");
        }
        return copy(BookingStatus.EXPIRED, BigDecimal.ZERO);
    }

    public Booking withSeatNumbers(List<Integer> seats) {
        return new Booking(id, bookingCode, userId, tripId, passengerName, passengerPhone, quantity,
                unitPrice, totalAmount, status, bookedAt, expiresAt, refundAmount,
                idempotencyKey, requestFingerprint, seats);
    }

    private Booking copy(BookingStatus nextStatus, BigDecimal refund) {
        return new Booking(id, bookingCode, userId, tripId, passengerName, passengerPhone, quantity,
                unitPrice, totalAmount, nextStatus, bookedAt, expiresAt, refund,
                idempotencyKey, requestFingerprint, seatNumbers);
    }

    private void requireStatus(BookingStatus expected, String message) {
        if (status != expected) throw new IllegalStateException(message);
    }
}

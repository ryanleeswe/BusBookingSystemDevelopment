package com.example.busbooking.business.service;

import com.example.busbooking.business.port.notification.BookingConfirmationOutbox;
import com.example.busbooking.business.port.repository.BookingRepository;
import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.event.BookingConfirmed;
import com.example.busbooking.domain.exception.*;
import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.Trip;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.Objects;
import java.util.regex.Pattern;

@Service
public class BookingService {
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._~-]{1,128}");
    private final BookingRepository bookingRepository;
    private final TripRepository tripRepository;
    private final BookingConfirmationOutbox confirmationOutbox;

    public BookingService(BookingRepository bookingRepository, TripRepository tripRepository,
                          BookingConfirmationOutbox confirmationOutbox) {
        this.bookingRepository = bookingRepository;
        this.tripRepository = tripRepository;
        this.confirmationOutbox = confirmationOutbox;
    }

    @Transactional
    public Booking create(Long userId, Long tripId, String passengerName,
                          String passengerPhone, int quantity) {
        if (quantity <= 0) throw new BusinessException("Quantity must be greater than zero");
        Trip trip = tripRepository.findByIdForUpdate(tripId)
                .orElseThrow(() -> new ResourceNotFoundException("Trip not found with id: " + tripId));
        if (trip.getStatus() != TripStatus.SCHEDULED) {
            throw new BusinessException("Trip is not available for booking");
        }
        if (trip.getAvailableSeats() < quantity) {
            throw new InsufficientSeatsException("Not enough available seats");
        }
        if (!tripRepository.updateAvailableSeats(tripId, -quantity)) {
            throw new InsufficientSeatsException("Not enough available seats");
        }
        BigDecimal total = trip.getPrice().multiply(BigDecimal.valueOf(quantity));
        Booking booking = new Booking(null, "BK-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20), userId, tripId,
                passengerName, passengerPhone, quantity, trip.getPrice(), total,
                BookingStatus.CONFIRMED, LocalDateTime.now().truncatedTo(ChronoUnit.MICROS));
        Booking saved = bookingRepository.save(booking);
        confirmationOutbox.append(new BookingConfirmed(saved.getId(), saved.getBookingCode(), saved.getUserId()));
        return saved;
    }

    @Transactional
    public Booking create(Long userId, Long tripId, String passengerName, String passengerPhone,
                          int quantity, String idempotencyKey) {
        if (idempotencyKey == null) {
            return create(userId, tripId, passengerName, passengerPhone, quantity);
        }
        if (!IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            throw new BusinessException("Invalid Idempotency-Key");
        }

        bookingRepository.lockIdempotencyKey(userId, idempotencyKey);
        var existing = bookingRepository.findByIdempotencyKey(userId, idempotencyKey);
        if (existing.isPresent()) {
            Booking booking = existing.get();
            if (!Objects.equals(booking.getTripId(), tripId) || booking.getQuantity() != quantity
                    || !Objects.equals(booking.getPassengerName(), passengerName)
                    || !Objects.equals(booking.getPassengerPhone(), passengerPhone)) {
                throw new BookingIdempotencyConflictException();
            }
            return booking;
        }
        Booking booking = create(userId, tripId, passengerName, passengerPhone, quantity);
        bookingRepository.saveIdempotencyKey(userId, idempotencyKey, booking.getId());
        return booking;
    }

    @Transactional(readOnly = true)
    public Booking get(Long userId, boolean admin, Long bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found with id: " + bookingId));
        verifyAccess(userId, admin, booking);
        return booking;
    }

    @Transactional(readOnly = true)
    public List<Booking> history(Long userId) {
        return bookingRepository.findByUserId(userId);
    }

    @Transactional(readOnly = true)
    public List<Booking> listForAdmin(Long userId, Long tripId, BookingStatus status) {
        return bookingRepository.findForAdmin(userId, tripId, status);
    }

    @Transactional
    public Booking cancel(Long userId, boolean admin, Long bookingId) {
        Booking booking = bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found with id: " + bookingId));
        verifyAccess(userId, admin, booking);
        if (booking.getStatus() == BookingStatus.CANCELLED) {
            throw new BusinessException("Booking is already cancelled");
        }
        Trip trip = tripRepository.findByIdForUpdate(booking.getTripId())
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Trip not found with id: " + booking.getTripId()));
        if (trip.getVehicle() == null
                || trip.getAvailableSeats() + booking.getQuantity() > trip.getVehicle().seatCapacity()) {
            throw new BusinessException("Unable to restore available seats");
        }
        if (!tripRepository.updateAvailableSeats(booking.getTripId(), booking.getQuantity())) {
            throw new BusinessException("Unable to restore available seats");
        }
        return bookingRepository.updateStatus(bookingId, BookingStatus.CANCELLED);
    }

    private void verifyAccess(Long userId, boolean admin, Booking booking) {
        if (!admin && !booking.getUserId().equals(userId)) {
            throw new ForbiddenOperationException("You do not have access to this booking");
        }
    }
}

package com.example.busbooking.business.service;

import com.example.busbooking.business.port.notification.BookingConfirmationOutbox;
import com.example.busbooking.business.port.repository.BookingRepository;
import com.example.busbooking.business.port.repository.PaymentRepository;
import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.config.CacheNames;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.event.BookingConfirmed;
import com.example.busbooking.domain.exception.*;
import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.Trip;
import com.example.busbooking.domain.service.BookingCancellationPolicy;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class BookingService {
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:~-]{1,128}");
    private final BookingRepository bookingRepository;
    private final PaymentRepository paymentRepository;
    private final TripRepository tripRepository;
    private final BookingConfirmationOutbox confirmationOutbox;
    private final BookingCancellationPolicy cancellationPolicy;

    @Value("${booking.hold.duration-minutes:15}")
    private long holdDurationMinutes = 15;

    public BookingService(BookingRepository bookingRepository, PaymentRepository paymentRepository, TripRepository tripRepository,
                          BookingConfirmationOutbox confirmationOutbox,
                          BookingCancellationPolicy cancellationPolicy) {
        this.bookingRepository = bookingRepository;
        this.paymentRepository = paymentRepository;
        this.tripRepository = tripRepository;
        this.confirmationOutbox = confirmationOutbox;
        this.cancellationPolicy = cancellationPolicy;
    }

    @Transactional
    @CacheEvict(cacheNames = CacheNames.TRIP_SEARCH, allEntries = true)
    public Booking create(Long userId, Long tripId, String passengerName,
                          String passengerPhone, int quantity) {
        return create(userId, tripId, passengerName, passengerPhone, quantity, null, null);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheNames.TRIP_SEARCH, allEntries = true)
    public Booking create(Long userId, Long tripId, String passengerName,
                          String passengerPhone, int quantity, List<Integer> requestedSeats, String idempotencyKey) {
        if (quantity <= 0) throw new BusinessException("Quantity must be greater than zero");
        if (idempotencyKey != null && !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            throw new BusinessException("Idempotency-Key must be 1-128 safe characters");
        }
        String fingerprint = fingerprint(tripId, passengerName, passengerPhone, quantity, requestedSeats);
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            bookingRepository.lockIdempotencyKey(userId, idempotencyKey);
            Optional<Booking> prior = bookingRepository.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
            if (prior.isPresent()) {
                if (!fingerprint.equals(prior.get().getRequestFingerprint())) {
                    throw new BookingIdempotencyConflictException();
                }
                return prior.get();
            }
        }

        Trip trip = tripRepository.findByIdForUpdate(tripId)
                .orElseThrow(() -> new ResourceNotFoundException("Trip not found with id: " + tripId));
        if (trip.getStatus() != TripStatus.SCHEDULED) {
            throw new BusinessException("Trip is not available for booking");
        }
        LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.MICROS);
        if (trip.getDepartureTime() == null || !trip.getDepartureTime().isAfter(now)) {
            throw new BusinessException("Trip departure time has passed");
        }
        if (trip.getAvailableSeats() < quantity) {
            throw new InsufficientSeatsException("Not enough available seats");
        }

        List<Integer> occupiedSeats = bookingRepository.findSeatNumbersForTrip(tripId);
        int capacity = trip.getVehicle() == null ? trip.getAvailableSeats() + occupiedSeats.size()
                : trip.getVehicle().seatCapacity();
        List<Integer> seats = selectSeats(requestedSeats, quantity, capacity, occupiedSeats);
        if (!tripRepository.updateAvailableSeats(tripId, -quantity)) {
            throw new InsufficientSeatsException("Not enough available seats");
        }

        BigDecimal total = trip.getPrice().multiply(BigDecimal.valueOf(quantity));
        Booking booking = new Booking(null,
                "BK-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20),
                userId, tripId, passengerName, passengerPhone, quantity, trip.getPrice(), total,
                BookingStatus.PENDING, now, now.plusMinutes(holdDurationMinutes), BigDecimal.ZERO.setScale(2),
                idempotencyKey, fingerprint, seats);
        return bookingRepository.save(booking);
    }

    @Transactional
    public Booking confirm(Long userId, boolean admin, Long bookingId) {
        Booking booking = lockedBooking(bookingId);
        verifyAccess(userId, admin, booking);
        try {
            Booking confirmed = bookingRepository.save(booking.confirm(LocalDateTime.now()));
            confirmationOutbox.append(new BookingConfirmed(confirmed.getId(), confirmed.getBookingCode(), confirmed.getUserId()));
            return confirmed;
        } catch (IllegalStateException exception) {
            throw new BusinessException(exception.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public Booking get(Long userId, boolean admin, Long bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found with id: " + bookingId));
        verifyAccess(userId, admin, booking);
        return booking;
    }

    @Transactional(readOnly = true)
    public List<Booking> history(Long userId) { return bookingRepository.findByUserId(userId); }

    @Transactional(readOnly = true)
    public List<Booking> listForAdmin(Long userId, Long tripId, BookingStatus status) {
        return bookingRepository.findForAdmin(userId, tripId, status);
    }

    @Transactional
    @CacheEvict(cacheNames = CacheNames.TRIP_SEARCH, allEntries = true)
    public Booking cancel(Long userId, boolean admin, Long bookingId) {
        Booking booking = lockedBooking(bookingId);
        verifyAccess(userId, admin, booking);
        if (booking.getStatus() != BookingStatus.CONFIRMED && booking.getStatus() != BookingStatus.PENDING) {
            throw new BusinessException("Only pending or confirmed bookings can be cancelled");
        }
        Trip trip = tripRepository.findByIdForUpdate(booking.getTripId())
                .orElseThrow(() -> new ResourceNotFoundException("Trip not found with id: " + booking.getTripId()));
        BigDecimal refund = BigDecimal.ZERO;
        try {
            if (booking.getStatus() == BookingStatus.CONFIRMED) {
                refund = cancellationPolicy.refundFor(booking.getTotalAmount(), trip.getDepartureTime(), LocalDateTime.now());
            } else {
                cancellationPolicy.refundFor(BigDecimal.ZERO, trip.getDepartureTime(), LocalDateTime.now());
            }
        } catch (IllegalStateException exception) {
            throw new BusinessException(exception.getMessage());
        }
        restoreSeats(trip, booking);
        bookingRepository.releaseSeats(bookingId);
        if (booking.getStatus() == BookingStatus.CONFIRMED) {
            paymentRepository.refundForBooking(bookingId, refund);
        }
        return bookingRepository.save(booking.cancel(refund));
    }

    @Transactional
    @CacheEvict(cacheNames = CacheNames.TRIP_SEARCH, allEntries = true)
    public void expire(Long bookingId, LocalDateTime now) {
        Optional<Booking> optional = bookingRepository.findByIdForUpdate(bookingId);
        if (optional.isEmpty()) return;
        Booking booking = optional.get();
        if (booking.getStatus() != BookingStatus.PENDING || booking.getExpiresAt() == null
                || now.isBefore(booking.getExpiresAt())) return;
        Trip trip = tripRepository.findByIdForUpdate(booking.getTripId()).orElse(null);
        if (trip == null) return;
        restoreSeats(trip, booking);
        bookingRepository.releaseSeats(bookingId);
        try {
            bookingRepository.save(booking.expire(now));
        } catch (IllegalStateException ignored) {
            // A concurrent confirmation/cancellation won the row lock; the next scan will skip it.
        }
    }

    @Transactional
    @CacheEvict(cacheNames = CacheNames.TRIP_SEARCH, allEntries = true, condition = "#result > 0")
    public int expireOverdueHolds() {
        LocalDateTime now = LocalDateTime.now();
        List<Long> expiredIds = bookingRepository.findExpiredPendingIds(now, 100);
        expiredIds.forEach(id -> expire(id, now));
        return expiredIds.size();
    }

    private Booking lockedBooking(Long bookingId) {
        return bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found with id: " + bookingId));
    }

    private void restoreSeats(Trip trip, Booking booking) {
        if (trip.getVehicle() != null
                && trip.getAvailableSeats() + booking.getQuantity() > trip.getVehicle().seatCapacity()) {
            throw new BusinessException("Unable to restore available seats");
        }
        if (!tripRepository.updateAvailableSeats(booking.getTripId(), booking.getQuantity())) {
            throw new BusinessException("Unable to restore available seats");
        }
    }

    private List<Integer> selectSeats(List<Integer> requested, int quantity, int capacity, List<Integer> occupied) {
        if (requested != null && !requested.isEmpty()) {
            if (requested.size() != quantity || new HashSet<>(requested).size() != requested.size()
                    || requested.stream().anyMatch(seat -> seat == null || seat < 1 || seat > capacity)) {
                throw new BusinessException("Seat numbers must be unique, within trip capacity and match quantity");
            }
            if (requested.stream().anyMatch(occupied::contains)) {
                throw new InsufficientSeatsException("One or more requested seats are already reserved");
            }
            return requested.stream().sorted().toList();
        }
        Set<Integer> unavailable = new HashSet<>(occupied);
        List<Integer> result = new ArrayList<>(quantity);
        for (int seat = 1; seat <= capacity && result.size() < quantity; seat++) {
            if (!unavailable.contains(seat)) result.add(seat);
        }
        if (result.size() != quantity) throw new InsufficientSeatsException("Not enough available seats");
        return List.copyOf(result);
    }

    private String fingerprint(Long tripId, String passengerName, String passengerPhone,
                               int quantity, List<Integer> seats) {
        String canonical = tripId + "|" + passengerName + "|" + passengerPhone + "|" + quantity + "|"
                + (seats == null ? "auto" : seats.stream().sorted().toList());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private void verifyAccess(Long userId, boolean admin, Booking booking) {
        if (!admin && !booking.getUserId().equals(userId)) {
            throw new ForbiddenOperationException("You do not have access to this booking");
        }
    }
}

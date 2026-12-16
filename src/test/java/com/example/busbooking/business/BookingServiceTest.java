package com.example.busbooking.business;

import com.example.busbooking.business.port.notification.BookingConfirmationOutbox;
import com.example.busbooking.business.port.repository.BookingRepository;
import com.example.busbooking.business.port.repository.TripRepository;
import com.example.busbooking.business.service.BookingService;
import com.example.busbooking.domain.enums.BookingStatus;
import com.example.busbooking.domain.enums.TripStatus;
import com.example.busbooking.domain.exception.BusinessException;
import com.example.busbooking.domain.exception.ForbiddenOperationException;
import com.example.busbooking.domain.exception.InsufficientSeatsException;
import com.example.busbooking.domain.model.Booking;
import com.example.busbooking.domain.model.Trip;
import com.example.busbooking.domain.model.VehicleSummary;
import com.example.busbooking.domain.service.BookingCancellationPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingServiceTest {
    private static final Long USER_ID = 7L;
    private static final Long TRIP_ID = 15L;
    private static final Long BOOKING_ID = 100L;

    @Mock BookingRepository bookingRepository;
    @Mock TripRepository tripRepository;
    @Mock BookingConfirmationOutbox confirmationOutbox;
    @Mock com.example.busbooking.business.port.repository.PaymentRepository paymentRepository;
    @Mock BookingCancellationPolicy cancellationPolicy;
    @InjectMocks BookingService bookingService;

    @Test
    void create_holdsRequestedSeatsAsPending() {
        Trip trip = scheduledTrip(5, LocalDateTime.now().plusDays(2));
        when(tripRepository.findByIdForUpdate(TRIP_ID)).thenReturn(Optional.of(trip));
        when(bookingRepository.findSeatNumbersForTrip(TRIP_ID)).thenReturn(List.of());
        when(tripRepository.updateAvailableSeats(TRIP_ID, -2)).thenReturn(true);
        when(bookingRepository.save(any(Booking.class))).thenAnswer(call -> call.getArgument(0));

        Booking result = bookingService.create(USER_ID, TRIP_ID, "Passenger", "0901234567", 2,
                List.of(4, 5), "booking-key-1");

        assertEquals(BookingStatus.PENDING, result.getStatus());
        assertEquals(List.of(4, 5), result.getSeatNumbers());
        assertEquals("booking-key-1", result.getIdempotencyKey());
        assertTrue(result.getExpiresAt().isAfter(result.getBookedAt()));
        verify(tripRepository).updateAvailableSeats(TRIP_ID, -2);
        verifyNoInteractions(confirmationOutbox);
    }

    private static List<String> invalidIdempotencyKeys() {
        return List.of("", "retry key", "k".repeat(129));
    }

    @ParameterizedTest
    @MethodSource("invalidIdempotencyKeys")
    void create_whenIdempotencyKeyIsInvalid_shouldRejectBeforeReservingSeats(String key) {
        assertThrows(BusinessException.class,
                () -> bookingService.create(USER_ID, TRIP_ID, "Passenger", "0901234567", 1, null, key));

        verifyNoInteractions(bookingRepository, tripRepository, confirmationOutbox);
    }

    @Test
    void create_retriesSameIdempotencyKeyWithoutReservingAgain() {
        LocalDateTime bookedAt = LocalDateTime.now();
        Booking existingWithFingerprint = new Booking(BOOKING_ID, "BK-TEST", USER_ID,
                TRIP_ID, "Passenger", "0901234567", 1, new BigDecimal("100000"),
                new BigDecimal("100000"), BookingStatus.PENDING, bookedAt,
                bookedAt.plusMinutes(15), BigDecimal.ZERO, "booking-key-1",
                fingerprintForTest(), List.of(1));
        when(bookingRepository.findByUserIdAndIdempotencyKey(USER_ID, "booking-key-1"))
                .thenReturn(Optional.of(existingWithFingerprint));

        Booking result = bookingService.create(USER_ID, TRIP_ID, "Passenger", "0901234567", 1,
                null, "booking-key-1");

        assertSame(existingWithFingerprint, result);
        verify(bookingRepository).lockIdempotencyKey(USER_ID, "booking-key-1");
        verifyNoInteractions(tripRepository);
        verify(bookingRepository, never()).save(any());
    }

    @Test
    void create_rejectsSeatAlreadyHeld() {
        Trip trip = scheduledTrip(5, LocalDateTime.now().plusDays(2));
        when(tripRepository.findByIdForUpdate(TRIP_ID)).thenReturn(Optional.of(trip));
        when(bookingRepository.findSeatNumbersForTrip(TRIP_ID)).thenReturn(List.of(3));

        assertThrows(InsufficientSeatsException.class, () -> bookingService.create(USER_ID, TRIP_ID,
                "Passenger", "0901234567", 1, List.of(3), "booking-key-2"));
        verify(tripRepository, never()).updateAvailableSeats(any(), anyInt());
        verify(bookingRepository, never()).save(any());
    }

    @Test
    void confirm_changesPendingBookingToConfirmed() {
        Booking pending = booking(BookingStatus.PENDING, LocalDateTime.now().plusDays(2));
        when(bookingRepository.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(pending));
        when(bookingRepository.save(any(Booking.class))).thenAnswer(call -> call.getArgument(0));

        Booking confirmed = bookingService.confirm(USER_ID, false, BOOKING_ID);

        assertEquals(BookingStatus.CONFIRMED, confirmed.getStatus());
        verify(bookingRepository).save(confirmed);
    }

    @Test
    void cancel_confirmedBookingRecordsRefundAndReleasesSeats() {
        Booking confirmed = booking(BookingStatus.CONFIRMED, LocalDateTime.now().plusDays(2));
        // Two seats are being restored; keep the current availability below capacity.
        Trip trip = scheduledTrip(8, LocalDateTime.now().plusDays(2));
        when(bookingRepository.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(confirmed));
        when(tripRepository.findByIdForUpdate(TRIP_ID)).thenReturn(Optional.of(trip));
        when(tripRepository.updateAvailableSeats(TRIP_ID, 2)).thenReturn(true);
        when(bookingRepository.save(any(Booking.class))).thenAnswer(call -> call.getArgument(0));
        when(cancellationPolicy.refundFor(any(BigDecimal.class), any(LocalDateTime.class),
                any(LocalDateTime.class))).thenReturn(new BigDecimal("200000.00"));

        Booking cancelled = bookingService.cancel(USER_ID, false, BOOKING_ID);

        assertEquals(BookingStatus.CANCELLED, cancelled.getStatus());
        assertEquals(new BigDecimal("200000.00"), cancelled.getRefundAmount());
        verify(bookingRepository).releaseSeats(BOOKING_ID);
        verify(tripRepository).updateAvailableSeats(TRIP_ID, 2);
    }

    @Test
    void cancel_afterDepartureIsRejected() {
        Booking confirmed = booking(BookingStatus.CONFIRMED, LocalDateTime.now().minusMinutes(1));
        Trip trip = scheduledTrip(8, LocalDateTime.now().minusMinutes(1));
        when(bookingRepository.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(confirmed));
        when(tripRepository.findByIdForUpdate(TRIP_ID)).thenReturn(Optional.of(trip));
        when(cancellationPolicy.refundFor(any(BigDecimal.class), any(LocalDateTime.class),
                any(LocalDateTime.class))).thenThrow(new IllegalStateException(
                        "A booking cannot be cancelled after departure"));

        assertThrows(BusinessException.class, () -> bookingService.cancel(USER_ID, false, BOOKING_ID));
        verify(tripRepository, never()).updateAvailableSeats(any(), anyInt());
        verify(bookingRepository, never()).save(any());
    }

    @Test
    void cancel_nonOwnerIsRejectedBeforeTripLookup() {
        Booking confirmed = booking(BookingStatus.CONFIRMED, LocalDateTime.now().plusDays(1));
        Booking otherOwner = new Booking(BOOKING_ID, confirmed.getBookingCode(), 8L, TRIP_ID,
                "Passenger", "0901234567", 2, new BigDecimal("100000"), new BigDecimal("200000"),
                BookingStatus.CONFIRMED, confirmed.getBookedAt(), confirmed.getExpiresAt(), BigDecimal.ZERO,
                null, null, List.of(1, 2));
        when(bookingRepository.findByIdForUpdate(BOOKING_ID)).thenReturn(Optional.of(otherOwner));

        assertThrows(ForbiddenOperationException.class, () -> bookingService.cancel(USER_ID, false, BOOKING_ID));
        verifyNoInteractions(tripRepository);
    }

    private Trip scheduledTrip(int available, LocalDateTime departure) {
        return new Trip(TRIP_ID, 1L, 2L, departure, departure.plusHours(4),
                new BigDecimal("100000"), available, TripStatus.SCHEDULED,
                null, new VehicleSummary("BUS", 10, "Operator"));
    }

    private Booking booking(BookingStatus status, LocalDateTime departure) {
        LocalDateTime bookedAt = LocalDateTime.now();
        return new Booking(BOOKING_ID, "BK-TEST", USER_ID, TRIP_ID, "Passenger", "0901234567", 2,
                new BigDecimal("100000"), new BigDecimal("200000"), status, bookedAt,
                status == BookingStatus.PENDING ? bookedAt.plusMinutes(15) : bookedAt.plusMinutes(15),
                BigDecimal.ZERO, null, null, List.of(1, 2));
    }

    private String fingerprintForTest() {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest((TRIP_ID + "|Passenger|0901234567|1|auto").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}

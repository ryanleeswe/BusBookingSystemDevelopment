package com.example.busbooking.api;

import com.example.busbooking.api.controller.BookingController;
import com.example.busbooking.api.dto.booking.BookingHistoryResponse;
import com.example.busbooking.api.dto.booking.BookingRequest;
import com.example.busbooking.api.dto.booking.BookingResponse;
import com.example.busbooking.api.mapper.BookingDtoMapper;
import com.example.busbooking.business.service.BookingService;
import com.example.busbooking.domain.exception.ForbiddenOperationException;
import com.example.busbooking.domain.model.Booking;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BookingControllerTest {
    @Mock BookingService bookingService;
    @Mock BookingDtoMapper mapper;
    @InjectMocks BookingController bookingController;

    private Authentication authentication(String userId, String... roles) {
        var authorities = java.util.Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList();
        return new UsernamePasswordAuthenticationToken(userId, null, authorities);
    }

    @Test
    void create_requiresAndPassesIdempotencyKey() {
        BookingRequest request = new BookingRequest(15L, "Nguyen Van A", "0901234567", 2, null);
        Booking booking = mock(Booking.class);
        BookingResponse response = bookingResponse();
        when(bookingService.create(7L, 15L, "Nguyen Van A", "0901234567", 2, null, "test-request-1"))
                .thenReturn(booking);
        when(mapper.toResponse(booking)).thenReturn(response);

        ResponseEntity<BookingResponse> result = bookingController.create(
                request, "test-request-1", authentication("7", "ROLE_USER"));

        assertEquals(HttpStatus.CREATED, result.getStatusCode());
        assertSame(response, result.getBody());
        verify(bookingService).create(7L, 15L, "Nguyen Van A", "0901234567", 2, null, "test-request-1");
    }

    @Test
    void confirm_callsServiceWithOwnerContext() {
        Booking booking = mock(Booking.class);
        BookingResponse response = bookingResponse();
        when(bookingService.confirm(7L, false, 100L)).thenReturn(booking);
        when(mapper.toResponse(booking)).thenReturn(response);

        assertSame(response, bookingController.confirm(100L, authentication("7", "ROLE_USER")));
        verify(bookingService).confirm(7L, false, 100L);
    }

    @Test
    void get_asAdminPassesAdminFlag() {
        Booking booking = mock(Booking.class);
        when(bookingService.get(1L, true, 100L)).thenReturn(booking);
        bookingController.get(100L, authentication("1", "ROLE_ADMIN"));
        verify(bookingService).get(1L, true, 100L);
    }

    @Test
    void cancel_asOwnerCallsService() {
        Booking booking = mock(Booking.class);
        when(bookingService.cancel(7L, false, 100L)).thenReturn(booking);
        bookingController.cancel(100L, authentication("7", "ROLE_USER"));
        verify(bookingService).cancel(7L, false, 100L);
    }

    @Test
    void history_returnsUsersBookings() {
        Booking booking = mock(Booking.class);
        BookingHistoryResponse response = historyResponse();
        when(bookingService.history(7L)).thenReturn(List.of(booking));
        when(mapper.toHistoryResponse(booking)).thenReturn(response);
        assertEquals(List.of(response), bookingController.history(authentication("7", "ROLE_USER")));
    }

    @Test
    void missingAuthenticationIsRejected() {
        assertThrows(ForbiddenOperationException.class, () -> bookingController.get(100L, null));
        verifyNoInteractions(bookingService, mapper);
    }

    @Test
    void invalidPrincipalIsRejected() {
        Authentication auth = authentication("not-a-number", "ROLE_USER");
        assertThrows(ForbiddenOperationException.class, () -> bookingController.cancel(100L, auth));
        verifyNoInteractions(bookingService, mapper);
    }

    private BookingResponse bookingResponse() {
        return new BookingResponse(1L, "BK-TEST", 15L, "Passenger", "0901234567", 1,
                BigDecimal.ONE, BigDecimal.ONE, null, LocalDateTime.now(), null, List.of(1), BigDecimal.ZERO);
    }

    private BookingHistoryResponse historyResponse() {
        return new BookingHistoryResponse(1L, "BK-TEST", 15L, "Passenger", "0901234567", 1,
                BigDecimal.ONE, null, LocalDateTime.now(), null, List.of(1), BigDecimal.ZERO);
    }
}

package com.example.busbooking.domain.event;

public record BookingConfirmed(long bookingId, String bookingCode, long userId) {
}

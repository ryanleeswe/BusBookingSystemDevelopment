package com.example.busbooking.business.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class BookingHoldExpiryScheduler {
    private final BookingService bookingService;

    public BookingHoldExpiryScheduler(BookingService bookingService) {
        this.bookingService = bookingService;
    }

    @Scheduled(fixedDelayString = "${booking.hold.expiry-scan-ms:30000}")
    public void expireOverdueHolds() {
        bookingService.expireOverdueHolds();
    }
}

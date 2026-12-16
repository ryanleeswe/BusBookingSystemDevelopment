package com.example.busbooking.business.port.notification;

import com.example.busbooking.domain.event.BookingConfirmed;

public interface BookingConfirmationOutbox {
    void append(BookingConfirmed event);
}

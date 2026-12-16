package com.example.busbooking.notification;

import com.example.busbooking.domain.event.BookingConfirmed;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

@Component
public class BookingConfirmationEmailListener {
    private final JavaMailSender sender;
    private final String from;

    public BookingConfirmationEmailListener(JavaMailSender sender, @Value("${auth.mail-from}") String from) {
        this.sender = sender;
        this.from = from;
    }

    public void onBookingConfirmed(BookingConfirmed event, String recipient) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(recipient);
        message.setSubject("Booking confirmed: " + event.bookingCode());
        message.setText("Your bus booking " + event.bookingCode() + " has been confirmed.");
        sender.send(message);
    }
}

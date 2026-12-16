package com.example.busbooking.domain.exception;

public class PaymentConflictException extends RuntimeException {
    public PaymentConflictException(String message) { super(message); }
}

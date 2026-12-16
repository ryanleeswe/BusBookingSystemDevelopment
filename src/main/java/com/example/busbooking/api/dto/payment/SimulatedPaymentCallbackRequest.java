package com.example.busbooking.api.dto.payment;

import com.example.busbooking.domain.enums.SimulatedPaymentOutcome;
import jakarta.validation.constraints.NotNull;

public record SimulatedPaymentCallbackRequest(@NotNull SimulatedPaymentOutcome outcome) {}

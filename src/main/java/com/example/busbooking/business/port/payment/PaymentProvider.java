package com.example.busbooking.business.port.payment;

import com.example.busbooking.domain.enums.SimulatedPaymentOutcome;

public interface PaymentProvider {
    String code();
    String createReference();
    boolean processSimulatedCallback(SimulatedPaymentOutcome outcome);
}

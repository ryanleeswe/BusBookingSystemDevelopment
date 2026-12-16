package com.example.busbooking.payment;

import com.example.busbooking.business.port.payment.PaymentProvider;
import com.example.busbooking.domain.enums.SimulatedPaymentOutcome;
import org.springframework.stereotype.Component;
import java.util.UUID;

@Component
public class SimulatedPaymentProvider implements PaymentProvider {
    @Override public String code() { return "SIMULATED"; }

    @Override
    public String createReference() {
        return "SIM-" + UUID.randomUUID().toString().replace("-", "").substring(0, 20).toUpperCase();
    }

    @Override
    public boolean processSimulatedCallback(SimulatedPaymentOutcome outcome) {
        return outcome == SimulatedPaymentOutcome.SUCCESS;
    }
}

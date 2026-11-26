package com.example.busbooking.config;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/** Records time spent acquiring the pessimistic locks used by booking workflows. */
@Component
public class LockWaitMetrics {
    private final MeterRegistry registry;

    public LockWaitMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public <T> T record(String resource, Supplier<T> operation) {
        Timer.Sample sample = Timer.start(registry);
        try {
            return operation.get();
        } finally {
            sample.stop(Timer.builder("busbooking.lock.wait")
                    .description("Time spent waiting for a pessimistic database row lock")
                    .tag("resource", resource)
                    .register(registry));
        }
    }
}

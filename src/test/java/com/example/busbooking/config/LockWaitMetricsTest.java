package com.example.busbooking.config;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LockWaitMetricsTest {
    @Test
    void recordsLockAcquisitionLatencyByResource() {
        var registry = new SimpleMeterRegistry();
        var metrics = new LockWaitMetrics(registry);

        assertEquals("booking-id", metrics.record("booking", () -> "booking-id"));

        assertEquals(1, registry.get("busbooking.lock.wait")
                .tag("resource", "booking")
                .timer()
                .count());
    }

    @Test
    void recordsLatencyWhenLockAcquisitionFails() {
        var registry = new SimpleMeterRegistry();
        var metrics = new LockWaitMetrics(registry);

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> metrics.record("trip", () -> {
                    throw new IllegalStateException("test failure");
                }));

        assertEquals(1, registry.get("busbooking.lock.wait")
                .tag("resource", "trip")
                .timer()
                .count());
    }
}

package com.platform.history.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/** Bounded-cardinality metrics: tags are limited to closed enums (outcome, endpoint). */
@Component
public class HistoryMetrics {

    private final MeterRegistry registry;

    public HistoryMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordProjection(ProjectionOutcome outcome) {
        registry.counter("history.projection.total", "outcome", outcome.name()).increment();
    }

    /** {@code endpoint} is one of {@code LIST} or {@code GET}. */
    public void recordQuery(String endpoint, long startNanos) {
        Timer.builder("history.query.duration").tag("endpoint", endpoint).register(registry)
                .record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
    }
}

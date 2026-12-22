package com.platform.identity.service;

import com.platform.identity.domain.exception.ConflictException;
import com.platform.identity.domain.exception.UnauthorizedException;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;

/** Records bounded-cardinality business metrics: tags are limited to closed enums (never ids or phone numbers). */
@Component
public class DomainMetrics {

    private final MeterRegistry registry;
    private final AtomicLong outboxPending = new AtomicLong();

    public DomainMetrics(MeterRegistry registry) {
        this.registry = registry;
        registry.gauge("identity.outbox.pending", outboxPending);
    }

    /** One registration or login attempt: only the operation and the closed outcome set are tagged. */
    public void recordAuth(AuthOperation operation, AuthOutcome outcome) {
        registry.counter("identity.auth.total", "operation", operation.name(), "outcome", outcome.name()).increment();
    }

    public static AuthOutcome authOutcomeOf(Exception exception) {
        if (exception instanceof ConflictException) {
            return AuthOutcome.DUPLICATE;
        }
        if (exception instanceof UnauthorizedException) {
            return AuthOutcome.BAD_CREDENTIALS;
        }
        return AuthOutcome.FAILURE;
    }

    /** One handled wallet-provisioned event. */
    public void recordActivation(ActivationOutcome outcome) {
        registry.counter("identity.users.activated.total", "outcome", outcome.name()).increment();
    }

    /** Result of one publication attempt by the outbox sweeper: {@code SUCCESS} or {@code FAILURE}. */
    public void recordOutboxPublication(Outcome outcome) {
        registry.counter("identity.outbox.published.total", "outcome", outcome.name()).increment();
    }

    /** An outbox event exhausted its retries and needs manual attention. */
    public void recordOutboxDead() {
        registry.counter("identity.outbox.dead.total").increment();
    }

    public void updateOutboxPending(long pending) {
        outboxPending.set(pending);
    }
}

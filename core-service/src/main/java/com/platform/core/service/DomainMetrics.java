package com.platform.core.service;

import com.platform.core.domain.exception.ConflictException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.PlatformException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Records bounded-cardinality business metrics: tags are limited to flow, currency and outcome enums. */
@Component
public class DomainMetrics {

    private static final String TOTAL = "payments.transactions.total";
    private static final String DURATION = "payments.transactions.duration";
    private static final String COMPENSATION = "payments.limit.compensation.total";
    private static final String GATE_REJECTIONS = "payments.limit.gate.rejections.total";

    private static final String OUTBOX_PUBLISHED = "payments.outbox.published.total";
    private static final String OUTBOX_DEAD = "payments.outbox.dead.total";

    private final MeterRegistry registry;
    private final AtomicLong outboxPending = new AtomicLong();

    public DomainMetrics(MeterRegistry registry) {
        this.registry = registry;
        registry.gauge("payments.outbox.pending", outboxPending);
    }

    public void record(Flow flow, String currency, Outcome outcome, long startNanos) {
        registry.counter(TOTAL, "flow", flow.name(), "currency", currency, "outcome", outcome.name()).increment();
        Timer.builder(DURATION).tag("flow", flow.name()).tag("outcome", outcome.name()).register(registry)
                .record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
    }

    /** Outcome of a daily-limit compensation: {@code SUCCESS} or {@code FAILURE}. */
    public void recordCompensation(Outcome outcome) {
        registry.counter(COMPENSATION, "outcome", outcome.name()).increment();
    }

    /** One registration or login attempt: only the operation and the closed outcome set are tagged. */
    public void recordAuth(AuthOperation operation, AuthOutcome outcome) {
        registry.counter("payments.auth.total", "operation", operation.name(), "outcome", outcome.name()).increment();
    }

    public static AuthOutcome authOutcomeOf(Exception exception) {
        if (exception instanceof ConflictException) {
            return AuthOutcome.DUPLICATE;
        }
        if (exception instanceof com.platform.core.domain.exception.UnauthorizedException) {
            return AuthOutcome.BAD_CREDENTIALS;
        }
        return AuthOutcome.FAILURE;
    }

    /** A request rejected by the read-only ingress gate before it reached the database. */
    public void recordGateRejection(Flow flow) {
        registry.counter(GATE_REJECTIONS, "flow", flow.name()).increment();
    }

    /** Result of one publication attempt by the outbox sweeper: {@code SUCCESS} or {@code FAILURE}. */
    public void recordOutboxPublication(Outcome outcome) {
        registry.counter(OUTBOX_PUBLISHED, "outcome", outcome.name()).increment();
    }

    /** An outbox event exhausted its retries and needs manual attention. */
    public void recordOutboxDead() {
        registry.counter(OUTBOX_DEAD).increment();
    }

    /** One settled event, tagged with the closed {@link SettlementOutcome} set. */
    public void recordSettlement(SettlementOutcome outcome, long startNanos) {
        registry.counter("payments.settlement.total", "outcome", outcome.name()).increment();
        Timer.builder("payments.settlement.duration").tag("outcome", outcome.name()).register(registry)
                .record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
    }

    /** A rejected settlement that could not be reversed and was routed to the dead-letter topic. */
    public void recordReversalBlocked() {
        registry.counter("payments.settlement.reversal.blocked").increment();
    }

    public void updateOutboxPending(long pending) {
        outboxPending.set(pending);
    }

    public static Outcome outcomeOf(Exception exception) {
        if (exception instanceof PlatformException platform) {
            if (platform.errorCode() == ErrorCode.INSUFFICIENT_FUNDS) {
                return Outcome.INSUFFICIENT_FUNDS;
            }
            if (platform.errorCode() == ErrorCode.DAILY_LIMIT_EXCEEDED) {
                return Outcome.DAILY_LIMIT_EXCEEDED;
            }
            if (platform instanceof ConflictException) {
                return Outcome.CONFLICT;
            }
        }
        return Outcome.FAILURE;
    }
}

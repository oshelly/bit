package com.platform.identity.messaging;

import com.platform.identity.domain.ClaimedOutboxEvent;
import com.platform.identity.domain.OutboxSettings;
import com.platform.identity.service.OutboxService;
import com.platform.observability.LogContext;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Relays outbox rows to Kafka. Each sweep: claim a leased batch (short transaction, SKIP LOCKED), publish every
 * event OUTSIDE any database transaction, then acknowledge each success or record each failure (short transactions).
 * Delivery is at-least-once: a crash between publishing and acknowledging republishes the same {@code event-id}
 * after the lease expires, and the consumer deduplicates.
 */
@Component
public class IdentityOutboxSweeper {

    private static final Logger LOGGER = LoggerFactory.getLogger(IdentityOutboxSweeper.class);
    static final String EVENT_ID_HEADER = "event-id";
    static final String EVENT_TYPE_HEADER = "event-type";

    private final OutboxService outbox;
    private final KafkaTemplate<String, String> kafka;
    private final OutboxSettings settings;
    private final boolean enabled;
    private final String topic;

    public IdentityOutboxSweeper(OutboxService outbox, KafkaTemplate<String, String> kafka, OutboxSettings settings,
                                 @Value("${platform.outbox.sweeper.enabled:true}") boolean enabled,
                                 @Value("${platform.outbox.topic:identity.users.events}") String topic) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.settings = settings;
        this.enabled = enabled;
        this.topic = topic;
    }

    @Scheduled(fixedDelayString = "${platform.outbox.poll-interval:100ms}")
    void scheduledSweep() {
        if (!enabled) {
            return;
        }
        try {
            sweepOnce();
        } catch (Exception e) {
            LOGGER.error("Outbox sweep failed", e);
        }
    }

    /** Runs one sweep and returns the number of events that were claimed. */
    public int sweepOnce() {
        List<ClaimedOutboxEvent> batch = outbox.claimBatch();
        List<InFlight> inFlight = new ArrayList<>(batch.size());
        for (ClaimedOutboxEvent event : batch) {
            inFlight.add(new InFlight(event, send(event)));
        }
        for (InFlight publication : inFlight) {
            complete(publication);
        }
        outbox.refreshPendingGauge();
        return batch.size();
    }

    private CompletableFuture<?> send(ClaimedOutboxEvent event) {
        try (LogContext.Scope ignored = scopeFor(event, "KAFKA_PUBLISH")) {
            ProducerRecord<String, String> record =
                    new ProducerRecord<>(topic, event.aggregateId().toString(), event.payload());
            record.headers().add(EVENT_ID_HEADER, event.eventId().toString().getBytes(StandardCharsets.UTF_8));
            record.headers().add(EVENT_TYPE_HEADER, event.eventType().getBytes(StandardCharsets.UTF_8));
            // The producer interceptor copies TID and SID from the MDC into the record headers.
            return kafka.send(record);
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        } finally {
            LogContext.clear();
        }
    }

    private void complete(InFlight publication) {
        ClaimedOutboxEvent event = publication.event();
        try (LogContext.Scope ignored = scopeFor(event, "OUTBOX_ACK")) {
            boolean published = await(publication.future());
            if (published) {
                acknowledge(event);
            } else {
                outbox.recordFailure(event.eventId());
                LOGGER.warn("Outbox event publication failed, retry scheduled with backoff");
            }
        } finally {
            LogContext.clear();
        }
    }

    private void acknowledge(ClaimedOutboxEvent event) {
        try {
            outbox.markPublished(event.eventId());
            LOGGER.info("Outbox event published");
        } catch (Exception e) {
            // The record is on the topic; the lease will expire and the event is republished (at-least-once).
            LOGGER.warn("Outbox event published but not acknowledged; it will be redelivered after the lease", e);
        }
    }

    private boolean await(CompletableFuture<?> future) {
        try {
            future.get(settings.publishTimeout().toMillis(), TimeUnit.MILLISECONDS);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException e) {
            return false;
        }
    }

    private static LogContext.Scope scopeFor(ClaimedOutboxEvent event, String step) {
        LogContext.init(event.tid(), null);
        return LogContext.withTags(Map.of("flow", "OUTBOX_RELAY", "step", step, "event_type", event.eventType(),
                "user_id", event.aggregateId().toString()));
    }

    private record InFlight(ClaimedOutboxEvent event, CompletableFuture<?> future) {
    }
}

package com.platform.history.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.history.config.KafkaConfig;
import com.platform.history.domain.HistoryEntry;
import com.platform.history.domain.TransactionDirection;
import com.platform.history.domain.TransactionStatus;
import com.platform.history.domain.TransactionType;
import com.platform.history.domain.exception.InvalidRequestException;
import com.platform.history.service.HistoryProjectionService;
import com.platform.history.service.ProjectionOutcome;
import com.platform.observability.LogContext;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Asynchronous CQRS projector. Consumes the wallet-keyed {@code transactions.lifecycle.events} topic (one partition per
 * wallet, so a wallet's events arrive in order), upserts each event into the read model and acknowledges the offset only
 * after the database statement succeeded. A malformed payload or a database error skips the acknowledgement and is
 * handed to the container error handler (bounded retries, then the dead-letter topic). Replays and out-of-order
 * events are harmless: the upsert's state guard never lets a PENDING event overwrite a terminal row.
 */
@Component
public class HistoryProjectorConsumer {

    static final String EVENT_TYPE_HEADER = "event-type";
    static final String EVENT_TYPE = "TRANSACTION_HISTORY_UPSERT";
    private static final Logger LOGGER = LoggerFactory.getLogger(HistoryProjectorConsumer.class);

    private final HistoryProjectionService projection;
    private final ObjectMapper json;

    public HistoryProjectorConsumer(HistoryProjectionService projection, ObjectMapper json) {
        this.projection = projection;
        this.json = json;
    }

    @KafkaListener(topics = "${platform.history.topics.lifecycle-events:" + KafkaConfig.LIFECYCLE_TOPIC + "}",
            autoStartup = "${platform.history.projector.enabled:true}")
    public void onEvent(ConsumerRecord<String, String> record, Acknowledgment acknowledgment) {
        // Restore the producer's correlation ids before anything is logged.
        LogContext.init(header(record, LogContext.TID), header(record, LogContext.SID));
        try (LogContext.Scope ignored = LogContext.withTags(Map.of("flow", "HISTORY_PROJECTION", "step", "CONSUME",
                "account_id", String.valueOf(record.key()), "event_type", String.valueOf(header(record, EVENT_TYPE_HEADER))))) {
            LOGGER.debug("History event received: topic={} partition={} offset={} event_id={}", record.topic(),
                    record.partition(), record.offset(), header(record, "event-id"));
            String eventType = header(record, EVENT_TYPE_HEADER);
            boolean isForeignEventType = eventType != null && !EVENT_TYPE.equals(eventType);
            if (isForeignEventType) {
                LOGGER.debug("Ignoring event of type {}", eventType);
                acknowledgment.acknowledge();
                return;
            }
            ProjectionOutcome outcome = projection.project(parse(record.value()));
            acknowledgment.acknowledge();
            LOGGER.info("History event acknowledged: {}", outcome);
        } finally {
            LogContext.clear();
        }
    }

    private HistoryEntry parse(String payload) {
        try {
            JsonNode node = json.readTree(payload);
            return new HistoryEntry(uuid(node, "ownerUserId"), uuid(node, "ownerWalletId"), uuid(node, "transactionId"),
                    Instant.parse(text(node, "occurredAt")), new BigDecimal(text(node, "amount")),
                    text(node, "currency"), TransactionType.valueOf(text(node, "transactionType")),
                    TransactionDirection.valueOf(text(node, "direction")),
                    TransactionStatus.valueOf(text(node, "status")), optionalUuid(node, "counterpartyUserId"),
                    optionalText(node, "counterpartyPhone"), optionalText(node, "counterpartyFullName"),
                    optionalText(node, "failureReason"), optionalUuid(node, "reversesTransactionId"));
        } catch (Exception e) {
            // The payload is never logged: it carries a name and a phone number.
            LOGGER.warn("History event has an unreadable payload ({})", e.getClass().getSimpleName());
            throw new InvalidRequestException();
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        boolean isMissingOrBlank = isAbsent(value) || value.asText().isBlank();
        if (isMissingOrBlank) {
            throw new IllegalArgumentException("missing " + field);
        }
        return value.asText();
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return isAbsent(value) ? null : value.asText();
    }

    private static UUID uuid(JsonNode node, String field) {
        return UUID.fromString(text(node, field));
    }

    private static UUID optionalUuid(JsonNode node, String field) {
        String value = optionalText(node, field);
        return value == null ? null : UUID.fromString(value);
    }

    private static boolean isAbsent(JsonNode value) {
        return value == null || value.isNull();
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }
}

package com.platform.core.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.core.config.KafkaConfig;
import com.platform.core.domain.exception.InvalidRequestException;
import com.platform.core.service.Flow;
import com.platform.core.service.SettlementOutcome;
import com.platform.core.service.SettlementService;
import com.platform.observability.LogContext;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Idempotent settlement consumer. The offset is acknowledged only after the database transaction has committed
 * (or, for a blocked reversal, after the dead-letter publish succeeded). Any exception skips the acknowledgement and
 * is handed to the container error handler (bounded retries, then the dead-letter topic).
 */
@Component
public class SettlementConsumer {

    static final String FAILURE_HEADER = "settlement-failure";
    private static final Logger LOGGER = LoggerFactory.getLogger(SettlementConsumer.class);
    private static final long DLT_PUBLISH_TIMEOUT_SECONDS = 5;

    private final SettlementService settlement;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;

    public SettlementConsumer(SettlementService settlement, KafkaTemplate<String, String> kafka, ObjectMapper json) {
        this.settlement = settlement;
        this.kafka = kafka;
        this.json = json;
    }

    @KafkaListener(topics = KafkaConfig.SETTLEMENT_TOPIC, autoStartup = "${platform.settlement.consumer.enabled:true}")
    public void onEvent(ConsumerRecord<String, String> record, Acknowledgment acknowledgment) {
        // Restore the producer's correlation ids before anything is logged.
        LogContext.init(header(record, LogContext.TID), header(record, LogContext.SID));
        try (LogContext.Scope ignored = LogContext.withTags(Map.of("flow", Flow.SETTLEMENT.name(),
                "step", "CONSUME", "account_id", String.valueOf(record.key()),
                "event_type", String.valueOf(header(record, "event-type"))))) {
            LOGGER.debug("Settlement event received: topic={} partition={} offset={} event_id={}", record.topic(),
                    record.partition(), record.offset(), header(record, "event-id"));
            UUID transactionId = transactionId(record);
            SettlementOutcome outcome = settlement.settle(transactionId);
            LOGGER.debug("Settlement of transaction {} finished with {}", transactionId, outcome);
            if (outcome == SettlementOutcome.REVERSAL_BLOCKED) {
                deadLetter(record);
            }
            acknowledgment.acknowledge();
            LOGGER.info("Settlement event acknowledged: {}", outcome);
        } finally {
            LogContext.clear();
        }
    }

    private UUID transactionId(ConsumerRecord<String, String> record) {
        try {
            JsonNode node = json.readTree(record.value()).path("transactionId");
            return UUID.fromString(node.asText());
        } catch (Exception e) {
            LOGGER.warn("Settlement event has an unreadable payload");
            throw new InvalidRequestException();
        }
    }

    /** Synchronous: the offset must not be acknowledged unless the dead letter is durably on the topic. */
    private void deadLetter(ConsumerRecord<String, String> record) {
        try (LogContext.Scope ignored = LogContext.withTag("step", "SETTLE_DLT")) {
            ProducerRecord<String, String> dead =
                    new ProducerRecord<>(KafkaConfig.SETTLEMENT_DLT_TOPIC, record.key(), record.value());
            for (String name : new String[] {"event-id", "event-type"}) {
                String value = header(record, name);
                if (value != null) {
                    dead.headers().add(name, value.getBytes(StandardCharsets.UTF_8));
                }
            }
            dead.headers().add(FAILURE_HEADER, SettlementOutcome.REVERSAL_BLOCKED.name().getBytes(StandardCharsets.UTF_8));
            kafka.send(dead).get(DLT_PUBLISH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            LOGGER.error("Settlement event routed to the dead-letter topic: reversal blocked");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while publishing to the dead-letter topic", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Dead-letter publish failed", e);
        }
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }
}

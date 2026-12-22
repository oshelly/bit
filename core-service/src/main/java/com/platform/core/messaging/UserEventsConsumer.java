package com.platform.core.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.core.domain.UserRegisteredEvent;
import com.platform.core.domain.exception.InvalidRequestException;
import com.platform.core.service.Flow;
import com.platform.core.service.ProvisioningOutcome;
import com.platform.core.service.WalletProvisioningService;
import com.platform.observability.LogContext;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

/**
 * Wallet provisioning saga entry point: consumes {@code UserRegisteredEvent} from {@code identity.users.events}. The
 * offset is acknowledged only after the provisioning transaction committed. An unreadable or invalid payload (or any
 * failure) skips the acknowledgement and goes to the container error handler: bounded retries, then the dead-letter
 * topic. Redelivery is idempotent (see {@link WalletProvisioningService}).
 */
@Component
public class UserEventsConsumer {

    private static final Logger LOGGER = LoggerFactory.getLogger(UserEventsConsumer.class);

    private final WalletProvisioningService provisioning;
    private final ObjectMapper json;

    public UserEventsConsumer(WalletProvisioningService provisioning, ObjectMapper json) {
        this.provisioning = provisioning;
        this.json = json;
    }

    @KafkaListener(topics = "${platform.identity.topics.users-events:identity.users.events}",
            autoStartup = "${platform.provisioning.consumer.enabled:true}")
    public void onEvent(ConsumerRecord<String, String> record, Acknowledgment acknowledgment) {
        // Restore the producer's correlation ids before anything is logged.
        LogContext.init(header(record, LogContext.TID), header(record, LogContext.SID));
        try (LogContext.Scope ignored = LogContext.withTags(Map.of("flow", Flow.WALLET_PROVISIONING.name(),
                "step", "CONSUME", "event_type", String.valueOf(header(record, "event-type"))))) {
            LOGGER.debug("User event received: topic={} partition={} offset={} event_id={}", record.topic(),
                    record.partition(), record.offset(), header(record, "event-id"));
            String eventType = header(record, "event-type");
            boolean isForeignEventType = eventType != null && !UserRegisteredEvent.EVENT_TYPE.equals(eventType);
            if (isForeignEventType) {
                LOGGER.debug("Ignoring user event of type {}", eventType);
                acknowledgment.acknowledge();
                return;
            }
            UserRegisteredEvent event = parse(record);
            ProvisioningOutcome outcome = provisioning.provision(event);
            acknowledgment.acknowledge();
            LOGGER.debug("User event acknowledged: user={} outcome={}", event.userId(), outcome);
        } finally {
            LogContext.clear();
        }
    }

    private UserRegisteredEvent parse(ConsumerRecord<String, String> record) {
        JsonNode node;
        UUID userId;
        try {
            node = json.readTree(record.value());
            userId = UUID.fromString(node.path("userId").asText());
        } catch (Exception e) {
            LOGGER.warn("User event has an unreadable payload");
            throw new InvalidRequestException();
        }
        // Field-level problems are reported by the domain factory (InvalidRequestException with a safe detail).
        return UserRegisteredEvent.of(userId, text(node, "phoneNumber"), text(node, "fullName"), text(node, "timeZone"));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        boolean isAbsent = value.isMissingNode() || value.isNull();
        return isAbsent ? null : value.asText();
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }
}

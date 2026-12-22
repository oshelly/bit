package com.platform.identity.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.identity.domain.WalletProvisionedEvent;
import com.platform.identity.domain.exception.InvalidRequestException;
import com.platform.identity.service.ActivationOutcome;
import com.platform.identity.service.Flow;
import com.platform.identity.service.UserProvisioningService;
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
 * Closes the user provisioning saga: a {@code WalletProvisionedEvent} on {@code wallet.lifecycle.events} moves the user
 * {@code PROVISIONING -> ACTIVE}. Idempotent (redelivery and unknown users are acknowledged no-ops). The offset is
 * acknowledged only after the database update; an unreadable payload skips the acknowledgement and goes to the
 * container error handler (bounded retries, then the dead-letter topic).
 */
@Component
public class WalletLifecycleConsumer {

    private static final Logger LOGGER = LoggerFactory.getLogger(WalletLifecycleConsumer.class);

    private final UserProvisioningService provisioning;
    private final ObjectMapper json;

    public WalletLifecycleConsumer(UserProvisioningService provisioning, ObjectMapper json) {
        this.provisioning = provisioning;
        this.json = json;
    }

    @KafkaListener(topics = "${platform.identity.topics.wallet-lifecycle:wallet.lifecycle.events}",
            autoStartup = "${platform.identity.wallet-lifecycle-consumer.enabled:true}")
    public void onEvent(ConsumerRecord<String, String> record, Acknowledgment acknowledgment) {
        // Restore the producer's correlation ids before anything is logged.
        LogContext.init(header(record, LogContext.TID), header(record, LogContext.SID));
        try (LogContext.Scope ignored = LogContext.withTags(Map.of("flow", Flow.USER_PROVISIONING.name(),
                "step", "CONSUME", "event_type", String.valueOf(header(record, "event-type"))))) {
            LOGGER.debug("Wallet lifecycle event received: topic={} partition={} offset={} event_id={}", record.topic(),
                    record.partition(), record.offset(), header(record, "event-id"));
            String eventType = header(record, "event-type");
            boolean isForeignEventType = eventType != null && !WalletProvisionedEvent.EVENT_TYPE.equals(eventType);
            if (isForeignEventType) {
                LOGGER.debug("Ignoring wallet lifecycle event of type {}", eventType);
                acknowledgment.acknowledge();
                return;
            }
            WalletProvisionedEvent event = parse(record);
            ActivationOutcome outcome = provisioning.markWalletProvisioned(event.userId());
            acknowledgment.acknowledge();
            LOGGER.debug("Wallet lifecycle event acknowledged: user={} outcome={}", event.userId(), outcome);
        } finally {
            LogContext.clear();
        }
    }

    private WalletProvisionedEvent parse(ConsumerRecord<String, String> record) {
        try {
            JsonNode node = json.readTree(record.value());
            UUID userId = UUID.fromString(node.path("userId").asText());
            JsonNode wallet = node.path("walletId");
            boolean isWalletAbsent = wallet.isMissingNode() || wallet.isNull();
            UUID walletId = isWalletAbsent ? null : UUID.fromString(wallet.asText());
            return new WalletProvisionedEvent(userId, walletId);
        } catch (Exception e) {
            LOGGER.warn("Wallet lifecycle event has an unreadable payload");
            throw new InvalidRequestException();
        }
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }
}

package com.platform.core.domain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WalletProvisionedEventTest {

    @Test
    void payloadIsValidJsonWithUserIdWalletIdAndProvisionedAt() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID walletId = UUID.randomUUID();

        JsonNode json = new ObjectMapper().readTree(
                new WalletProvisionedEvent(userId, walletId, Instant.parse("2026-12-22T10:15:30Z")).toPayload());

        assertThat(json.path("userId").asText()).isEqualTo(userId.toString());
        assertThat(json.path("walletId").asText()).isEqualTo(walletId.toString());
        assertThat(Instant.parse(json.path("provisionedAt").asText())).isEqualTo(Instant.parse("2026-12-22T10:15:30Z"));
        assertThat(json.size()).isEqualTo(3);
    }

    @Test
    void eventTypeMatchesWhatIdentityServiceListensFor() {
        assertThat(WalletProvisionedEvent.EVENT_TYPE).isEqualTo("WALLET_PROVISIONED");
        assertThat(OutboxEvent.WALLET_PROVISIONED).isEqualTo("WALLET_PROVISIONED");
    }

    @Test
    void allFieldsAreRequired() {
        assertThatThrownBy(() -> new WalletProvisionedEvent(null, UUID.randomUUID(), Instant.now()))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new WalletProvisionedEvent(UUID.randomUUID(), null, Instant.now()))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new WalletProvisionedEvent(UUID.randomUUID(), UUID.randomUUID(), null))
                .isInstanceOf(NullPointerException.class);
    }
}

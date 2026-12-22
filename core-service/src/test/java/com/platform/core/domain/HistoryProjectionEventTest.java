package com.platform.core.domain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class HistoryProjectionEventTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private HistoryProjectionEvent event(String counterpartyName, String phone) {
        return new HistoryProjectionEvent(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                Instant.parse("2026-12-21T14:30:00Z"), new BigDecimal("25.5000"), "ILS", TransactionType.TRANSFER,
                TransactionDirection.OUTGOING, TransactionStatus.PENDING, UUID.randomUUID(), phone, counterpartyName,
                null, null);
    }

    @Test
    void payloadCarriesEveryReadModelColumn() throws Exception {
        HistoryProjectionEvent event = event("Noam Cohen", "+972521234567");

        JsonNode node = JSON.readTree(event.toPayload());

        assertThat(node.get("ownerUserId").asText()).isEqualTo(event.ownerUserId().toString());
        assertThat(node.get("ownerWalletId").asText()).isEqualTo(event.ownerWalletId().toString());
        assertThat(node.get("transactionId").asText()).isEqualTo(event.transactionId().toString());
        assertThat(node.get("occurredAt").asText()).isEqualTo("2026-12-21T14:30:00Z");
        assertThat(node.get("amount").asText()).isEqualTo("25.5000");
        assertThat(node.get("currency").asText()).isEqualTo("ILS");
        assertThat(node.get("transactionType").asText()).isEqualTo("TRANSFER");
        assertThat(node.get("direction").asText()).isEqualTo("OUTGOING");
        assertThat(node.get("status").asText()).isEqualTo("PENDING");
        assertThat(node.get("counterpartyUserId").asText()).isEqualTo(event.counterpartyUserId().toString());
        assertThat(node.get("counterpartyPhone").asText()).isEqualTo("+972521234567");
        assertThat(node.get("counterpartyFullName").asText()).isEqualTo("Noam Cohen");
        assertThat(node.get("failureReason").isNull()).isTrue();
        assertThat(node.get("reversesTransactionId").isNull()).isTrue();
    }

    @Test
    void namesWithQuotesAndBackslashesStayValidJson() throws Exception {
        HistoryProjectionEvent event = event("Dana \"The Boss\" O\\Brien\n", "+972521234567");

        JsonNode node = JSON.readTree(event.toPayload());

        assertThat(node.get("counterpartyFullName").asText()).isEqualTo("Dana \"The Boss\" O\\Brien\n");
    }

    @Test
    void absentCounterpartyIsSerializedAsJsonNull() throws Exception {
        HistoryProjectionEvent event = new HistoryProjectionEvent(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), Instant.parse("2026-12-21T14:30:00Z"), new BigDecimal("1000.0000"), "ILS",
                TransactionType.DEPOSIT, TransactionDirection.SYSTEM_CREDIT, TransactionStatus.PENDING, null, null,
                null, null, null);

        JsonNode node = JSON.readTree(event.toPayload());

        assertThat(node.get("counterpartyUserId").isNull()).isTrue();
        assertThat(node.get("counterpartyPhone").isNull()).isTrue();
        assertThat(node.get("counterpartyFullName").isNull()).isTrue();
        assertThat(node.get("direction").asText()).isEqualTo("SYSTEM_CREDIT");
    }
}

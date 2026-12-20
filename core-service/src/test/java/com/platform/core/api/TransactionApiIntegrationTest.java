package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TransactionApiIntegrationTest extends AbstractTransferIntegrationTest {

    @Test
    void returnsATransferTransaction() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        String txId = transfer(source, target, "40.5", UUID.randomUUID().toString()).getBody().path("transactionId").asText();

        ResponseEntity<JsonNode> response = rest.getForEntity("/api/v1/transactions/" + txId, JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode body = response.getBody();
        assertThat(body.path("transactionId").asText()).isEqualTo(txId);
        assertThat(body.path("type").asText()).isEqualTo("TRANSFER");
        assertThat(body.path("status").asText()).isEqualTo("PENDING");
        assertThat(body.path("sourceWalletId").asText()).isEqualTo(source.toString());
        assertThat(body.path("targetWalletId").asText()).isEqualTo(target.toString());
        assertThat(body.path("amount").decimalValue()).isEqualByComparingTo("40.5");
        assertThat(body.path("currency").asText()).isEqualTo("ILS");
        assertThat(body.path("failureReason").isNull()).isTrue();
        assertThat(body.path("reversesTransactionId").isNull()).isTrue();
        assertThat(body.path("createdAt").asText()).isNotBlank();
    }

    @Test
    void returnsADepositTransaction() {
        UUID wallet = createWalletId(uniqueCustomer());
        String txId = deposit(wallet, "12", UUID.randomUUID().toString()).getBody().path("transactionId").asText();

        JsonNode body = rest.getForEntity("/api/v1/transactions/" + txId, JsonNode.class).getBody();

        assertThat(body.path("type").asText()).isEqualTo("DEPOSIT");
        assertThat(body.path("targetWalletId").asText()).isEqualTo(wallet.toString());
    }

    @Test
    void reflectsAStatusChangeMadeBySettlement() {
        UUID wallet = createWalletId(uniqueCustomer());
        String txId = deposit(wallet, "12", UUID.randomUUID().toString()).getBody().path("transactionId").asText();
        jdbc.update("UPDATE transactions SET status = 'COMPLETED' WHERE transaction_id = ?::uuid", txId);

        JsonNode body = rest.getForEntity("/api/v1/transactions/" + txId, JsonNode.class).getBody();

        assertThat(body.path("status").asText()).isEqualTo("COMPLETED");
    }

    @Test
    void unknownTransactionIsNotFoundAndMalformedIdIsABadRequest() {
        ResponseEntity<JsonNode> missing = rest.getForEntity("/api/v1/transactions/" + UUID.randomUUID(), JsonNode.class);
        ResponseEntity<JsonNode> malformed = rest.getForEntity("/api/v1/transactions/not-a-uuid", JsonNode.class);

        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missing.getBody().path("errorCode").asText()).isEqualTo("RESOURCE_NOT_FOUND");
        assertThat(malformed.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(malformed.getBody().path("errorCode").asText()).isEqualTo("INVALID_REQUEST");
    }
}

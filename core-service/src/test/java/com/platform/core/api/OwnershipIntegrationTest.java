package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The sender is always the caller; a transaction is readable only by transactions they are a party to. */
class OwnershipIntegrationTest extends AbstractTransferIntegrationTest {

    @Test
    void theOwnerCanTransferFromTheirOwnWallet() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");

        assertThat(transfer(source, target, "10", UUID.randomUUID().toString()).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void bothPartiesCanReadATransactionAndAStrangerGetsA404() {
        UUID source = fundedWallet("100");
        UUID target = fundedWallet("0");
        String txId = transfer(source, target, "10", UUID.randomUUID().toString()).getBody().path("transactionId").asText();
        String path = "/api/v1/transactions/" + txId;

        assertThat(getAs(tokenOfWallet(source), path).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(getAs(tokenOfWallet(target), path).getStatusCode()).isEqualTo(HttpStatus.OK);
        ResponseEntity<JsonNode> stranger = getAs(tokenFor(UUID.randomUUID()), path);
        assertThat(stranger.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(stranger.getBody().path("detail").asText()).isEqualTo("Transaction " + txId + " was not found.");
        ResponseEntity<JsonNode> otherUser = getAs(tokenOfWallet(fundedWallet("0")), path);
        assertThat(otherUser.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void unknownTransactionLooksIdenticalToAForeignOne() {
        ResponseEntity<JsonNode> missing = getAs(tokenFor(UUID.randomUUID()), "/api/v1/transactions/" + UUID.randomUUID());

        assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}

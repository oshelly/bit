package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Regression: a transfer between two existing customer wallets must never answer 404. */
class TransferExistingWalletsIntegrationTest extends AbstractTransferIntegrationTest {

    @Test
    void transferBetweenTwoExistingWalletsFollowingTheHttpClientFlowSucceeds() {
        ResponseEntity<JsonNode> source = createWallet("customer-" + UUID.randomUUID());
        ResponseEntity<JsonNode> target = createWallet("customer-target-" + UUID.randomUUID());
        UUID sourceId = UUID.fromString(source.getBody().path("walletId").asText());
        UUID targetId = UUID.fromString(target.getBody().path("walletId").asText());
        assertThat(rest.getForEntity("/api/v1/wallets/" + sourceId, JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rest.getForEntity("/api/v1/wallets/" + targetId, JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(deposit(sourceId, "100.50", UUID.randomUUID().toString()).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<JsonNode> transfer = transfer(sourceId, targetId, "25.25", UUID.randomUUID().toString());

        assertThat(transfer.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(balanceOf(sourceId)).isEqualByComparingTo("75.25");
        assertThat(balanceOf(targetId)).isEqualByComparingTo("25.25");
    }

    @Test
    void transferFromAnUnfundedExistingWalletIsAnInsufficientFundsErrorNotANotFound() {
        UUID sourceId = createWalletId(uniqueCustomer());
        UUID targetId = createWalletId(uniqueCustomer());

        ResponseEntity<JsonNode> transfer = transfer(sourceId, targetId, "5", UUID.randomUUID().toString());

        assertThat(transfer.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(transfer.getBody().path("errorCode").asText()).isEqualTo("INSUFFICIENT_FUNDS");
    }

    @Test
    void unknownTargetWalletIsA404ThatNamesTheMissingWallet() {
        UUID sourceId = fundedWallet("50");
        UUID missing = UUID.randomUUID();

        ResponseEntity<JsonNode> transfer = transfer(sourceId, missing, "5", UUID.randomUUID().toString());

        assertThat(transfer.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(transfer.getBody().path("errorCode").asText()).isEqualTo("RESOURCE_NOT_FOUND");
        assertThat(transfer.getBody().path("detail").asText()).isEqualTo("Wallet " + missing + " was not found.");
        assertThat(balanceOf(sourceId)).isEqualByComparingTo("50");
    }

    @Test
    void unknownSourceWalletIsA404ThatNamesTheMissingWallet() {
        UUID targetId = createWalletId(uniqueCustomer());
        UUID missing = UUID.randomUUID();

        ResponseEntity<JsonNode> transfer = transfer(missing, targetId, "5", UUID.randomUUID().toString());

        assertThat(transfer.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(transfer.getBody().path("detail").asText()).isEqualTo("Wallet " + missing + " was not found.");
    }
}

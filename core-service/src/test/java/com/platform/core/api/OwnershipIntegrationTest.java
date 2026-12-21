package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** A user can only spend from their own wallet and only read transactions they are a party to. */
class OwnershipIntegrationTest extends AbstractTransferIntegrationTest {

    private static final String BODY = "{\"sourceWalletId\":\"%s\",\"targetWalletId\":\"%s\",\"amount\":10}";

    @Test
    void transferringFromSomeoneElsesWalletIs403AndMovesNothing() {
        UUID victim = fundedWallet("100");
        UUID attackerWallet = fundedWallet("0");
        String attackerToken = tokenOfWallet(attackerWallet);
        String key = UUID.randomUUID().toString();
        int victimTransactionsBefore = transactionCountInitiatedBy(victim);

        ResponseEntity<JsonNode> response = postAs(attackerToken, "/api/v1/transfers",
                BODY.formatted(victim, attackerWallet), key);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo("ACCESS_DENIED");
        assertThat(balanceOf(victim)).isEqualByComparingTo("100");
        assertThat(balanceOf(attackerWallet)).isEqualByComparingTo("0");
        assertThat(transactionCountInitiatedBy(victim)).isEqualTo(victimTransactionsBefore);
    }

    @Test
    void theOwnershipCheckHappensBeforeTheIdempotencyReplay() {
        UUID owner = fundedWallet("100");
        UUID other = fundedWallet("0");
        String key = UUID.randomUUID().toString();
        assertThat(transfer(owner, other, "10", key).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<JsonNode> probe = postAs(tokenOfWallet(other), "/api/v1/transfers", BODY.formatted(owner, other), key);

        assertThat(probe.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void anUnknownOrFundingSourceWalletIsAlso403SoExistenceIsNotRevealed() {
        UUID target = fundedWallet("0");
        String token = tokenOfWallet(target);

        assertThat(postAs(token, "/api/v1/transfers", BODY.formatted(UUID.randomUUID(), target), UUID.randomUUID().toString())
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(postAs(token, "/api/v1/transfers",
                BODY.formatted("00000000-0000-0000-0000-000000000001", target), UUID.randomUUID().toString())
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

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

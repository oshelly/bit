package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Paginated history through the real HTTP stack and PostgreSQL (runs at final verification, needs Docker). */
class TransactionHistoryApiIntegrationTest extends AbstractTransferIntegrationTest {

    @Test
    void historyShowsDirectionCounterpartyAndSystemCreditNewestFirst() {
        UUID alice = fundedWallet("100");
        UUID bob = fundedWallet("0");
        transfer(alice, bob, "30", UUID.randomUUID().toString());

        JsonNode aliceHistory = getAs(tokenOfWallet(alice), "/api/v1/transactions").getBody();
        JsonNode bobHistory = getAs(tokenOfWallet(bob), "/api/v1/transactions").getBody();

        JsonNode first = aliceHistory.path("items").get(0);
        assertThat(first.path("direction").asText()).isEqualTo("OUTGOING");
        assertThat(first.path("transactionType").asText()).isEqualTo("TRANSFER");
        assertThat(first.path("counterparty").path("phoneNumber").asText()).isEqualTo(phoneOfWallet(bob));
        assertThat(first.path("amount").decimalValue()).isEqualByComparingTo("30");
        JsonNode credit = aliceHistory.path("items").get(1);
        assertThat(credit.path("direction").asText()).isEqualTo("SYSTEM_CREDIT");
        assertThat(credit.path("counterparty").isNull()).isTrue();
        assertThat(bobHistory.path("items").get(0).path("direction").asText()).isEqualTo("INCOMING");
        assertThat(bobHistory.path("totalElements").asInt()).isEqualTo(1);
    }

    @Test
    void historyIsPaginatedAndOnlyShowsTheCallersTransactions() {
        UUID alice = fundedWallet("100");
        UUID bob = fundedWallet("0");
        UUID outsider = fundedWallet("0");
        for (int i = 0; i < 3; i++) {
            transfer(alice, bob, "1", UUID.randomUUID().toString());
        }

        JsonNode page = getAs(tokenOfWallet(alice), "/api/v1/transactions?page=1&size=2").getBody();

        assertThat(page.path("totalElements").asInt()).isEqualTo(4);
        assertThat(page.path("totalPages").asInt()).isEqualTo(2);
        assertThat(page.path("items")).hasSize(2);
        assertThat(getAs(tokenOfWallet(outsider), "/api/v1/transactions").getBody().path("totalElements").asInt()).isZero();
    }

    @Test
    void badPagingIsA400() {
        UUID alice = fundedWallet("0");
        ResponseEntity<JsonNode> response = getAs(tokenOfWallet(alice), "/api/v1/transactions?size=101");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(getAs(tokenOfWallet(alice), "/api/v1/transactions?page=-1").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}

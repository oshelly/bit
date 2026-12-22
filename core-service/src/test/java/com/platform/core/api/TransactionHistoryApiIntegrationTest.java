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

    private java.time.Instant createdAtOf(String transactionId) {
        return jdbc.queryForObject("SELECT created_at FROM wallet.transactions WHERE transaction_id = ?::uuid",
                java.sql.Timestamp.class, transactionId).toInstant();
    }

    @Test
    void dateRangeIsInclusiveOnBothBoundsAndKeepsPagingAndTotals() {
        UUID alice = fundedWallet("100");
        UUID bob = fundedWallet("0");
        String txId = transfer(alice, bob, "5", UUID.randomUUID().toString()).getBody().path("transactionId").asText();
        java.time.Instant at = createdAtOf(txId);
        String token = tokenOfWallet(alice);

        JsonNode exact = getAs(token, "/api/v1/transactions?from=" + at + "&to=" + at).getBody();
        JsonNode fromOnly = getAs(token, "/api/v1/transactions?from=" + at).getBody();
        JsonNode toOnly = getAs(token, "/api/v1/transactions?to=" + at).getBody();
        JsonNode after = getAs(token, "/api/v1/transactions?from=" + at.plusSeconds(1)).getBody();
        JsonNode before = getAs(token, "/api/v1/transactions?to=" + at.minusSeconds(60 * 60 * 24 * 365)).getBody();

        assertThat(exact.path("totalElements").asInt()).isEqualTo(1);
        assertThat(exact.path("items").get(0).path("transactionId").asText()).isEqualTo(txId);
        assertThat(fromOnly.path("totalElements").asInt()).isEqualTo(1);
        assertThat(toOnly.path("totalElements").asInt()).isEqualTo(2);
        assertThat(after.path("totalElements").asInt()).isZero();
        assertThat(before.path("totalElements").asInt()).isZero();
        JsonNode paged = getAs(token, "/api/v1/transactions?to=" + at + "&size=1&page=1").getBody();
        assertThat(paged.path("totalPages").asInt()).isEqualTo(2);
        assertThat(paged.path("items")).hasSize(1);
        assertThat(paged.path("items").get(0).path("direction").asText()).isEqualTo("SYSTEM_CREDIT");
    }

    @Test
    void typeAndStatusFiltersCombineWithTheWalletConditionAndEachOther() {
        UUID alice = fundedWallet("100");
        UUID bob = fundedWallet("0");
        transfer(alice, bob, "5", UUID.randomUUID().toString());
        String token = tokenOfWallet(alice);

        JsonNode transfers = getAs(token, "/api/v1/transactions?type=TRANSFER").getBody();
        JsonNode deposits = getAs(token, "/api/v1/transactions?type=DEPOSIT").getBody();
        JsonNode reversals = getAs(token, "/api/v1/transactions?type=REVERSAL").getBody();
        JsonNode pendingTransfers = getAs(token, "/api/v1/transactions?type=TRANSFER&status=PENDING").getBody();
        JsonNode failed = getAs(token, "/api/v1/transactions?status=FAILED").getBody();
        JsonNode bobTransfers = getAs(tokenOfWallet(bob), "/api/v1/transactions?type=TRANSFER").getBody();

        assertThat(transfers.path("totalElements").asInt()).isEqualTo(1);
        assertThat(transfers.path("items").get(0).path("transactionType").asText()).isEqualTo("TRANSFER");
        assertThat(deposits.path("totalElements").asInt()).isEqualTo(1);
        assertThat(deposits.path("items").get(0).path("direction").asText()).isEqualTo("SYSTEM_CREDIT");
        assertThat(reversals.path("totalElements").asInt()).isZero();
        assertThat(pendingTransfers.path("totalElements").asInt()).isEqualTo(1);
        assertThat(failed.path("totalElements").asInt()).isZero();
        assertThat(bobTransfers.path("totalElements").asInt()).isEqualTo(1);
    }

    @Test
    void invalidRangeAndMalformedFiltersAre400() {
        String token = tokenOfWallet(fundedWallet("0"));

        ResponseEntity<JsonNode> reversed = getAs(token,
                "/api/v1/transactions?from=2026-12-31T00:00:00Z&to=2026-12-01T00:00:00Z");
        assertThat(reversed.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(reversed.getBody().path("errors").has("from")).isTrue();
        assertThat(getAs(token, "/api/v1/transactions?from=yesterday").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(getAs(token, "/api/v1/transactions?type=REFUND").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(getAs(token, "/api/v1/transactions?status=DONE").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}

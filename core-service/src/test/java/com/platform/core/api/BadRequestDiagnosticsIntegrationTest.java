package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The 400 diagnostics as seen by a real client on the real endpoints. */
class BadRequestDiagnosticsIntegrationTest extends AbstractTransferIntegrationTest {

    private static void assertBadRequest(ResponseEntity<JsonNode> response, String errorCode, String detail) {
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().path("errorCode").asText()).isEqualTo(errorCode);
        assertThat(response.getBody().path("detail").asText()).isEqualTo(detail);
        assertThat(response.getBody().path("tid").asText()).isNotBlank();
        assertThat(response.getBody().toString()).doesNotContain("Exception").doesNotContain("com.platform")
                .doesNotContain("jakarta").doesNotContain("org.springframework").doesNotContain("SQL");
    }

    @Test
    void missingIdempotencyKeyNamesTheHeader() {
        UUID wallet = createWalletId(uniqueCustomer());

        ResponseEntity<JsonNode> response = deposit(wallet, "10", null);

        assertBadRequest(response, "IDEMPOTENCY_KEY_REQUIRED", "Missing required header: Idempotency-Key");
        assertThat(response.getBody().path("errors").path("Idempotency-Key").asText()).isEqualTo("required header is missing");
    }

    @Test
    void oversizedIdempotencyKeyNamesTheLimit() {
        UUID wallet = createWalletId(uniqueCustomer());

        assertBadRequest(deposit(wallet, "10", "k".repeat(65)), "INVALID_REQUEST",
                "Idempotency-Key: must be at most 64 characters");
    }

    @Test
    void unsupportedCurrencyNamesTheFieldTheValueAndTheExpectedCurrency() {
        ResponseEntity<JsonNode> response = post("/api/v1/wallets",
                "{\"customerId\":\"" + uniqueCustomer() + "\",\"currency\":\"USD\"}", null);

        assertBadRequest(response, "INVALID_REQUEST", "currency: unsupported value 'USD' (expected ILS)");
        assertThat(response.getBody().path("errors").path("currency").asText())
                .isEqualTo("unsupported value 'USD' (expected ILS)");
    }

    @Test
    void blankCustomerIdIsAFieldValidationError() {
        ResponseEntity<JsonNode> response = post("/api/v1/wallets", "{\"customerId\":\"\"}", null);

        assertBadRequest(response, "VALIDATION_FAILED", "customerId: must not be blank");
        assertThat(response.getBody().path("errors").path("customerId").asText()).isEqualTo("must not be blank");
    }

    @Test
    void invalidAmountsNameTheAmountField() {
        UUID wallet = createWalletId(uniqueCustomer());

        assertBadRequest(deposit(wallet, "1.00001", UUID.randomUUID().toString()), "INVALID_REQUEST",
                "amount: must have at most 4 decimal places");
        assertBadRequest(deposit(wallet, "0", UUID.randomUUID().toString()), "INVALID_REQUEST",
                "amount: must be greater than 0");
        assertBadRequest(deposit(wallet, "-5", UUID.randomUUID().toString()), "INVALID_REQUEST",
                "amount: must be greater than 0");
        assertBadRequest(deposit(wallet, "1000000000000", UUID.randomUUID().toString()), "INVALID_REQUEST",
                "amount: must be less than 1000000000000");
        assertBadRequest(post("/api/v1/wallets/" + wallet + "/deposits", "{}", UUID.randomUUID().toString()),
                "VALIDATION_FAILED", "amount: must not be null");
    }

    @Test
    void malformedJsonBodyIsABadRequestNotAServerError() {
        UUID source = fundedWallet("10");

        ResponseEntity<JsonNode> response = post("/api/v1/transfers", "{\"sourceWalletId\": ", UUID.randomUUID().toString());

        assertBadRequest(response, "INVALID_REQUEST", "Malformed request body: invalid JSON");
        assertThat(balanceOf(source)).isEqualByComparingTo("10");
    }

    @Test
    void invalidUuidInTheBodyNamesTheFieldButNotTheValue() {
        ResponseEntity<JsonNode> response = post("/api/v1/transfers",
                "{\"sourceWalletId\":\"private-value-123\",\"targetWalletId\":\"" + UUID.randomUUID() + "\",\"amount\":1}",
                UUID.randomUUID().toString());

        assertBadRequest(response, "INVALID_REQUEST", "sourceWalletId: invalid value, expected UUID");
        assertThat(response.getBody().toString()).doesNotContain("private-value-123");
    }

    @Test
    void malformedPathIdNamesTheParameter() {
        assertBadRequest(rest.getForEntity("/api/v1/wallets/not-a-uuid", JsonNode.class), "INVALID_REQUEST",
                "walletId: invalid value, expected UUID");
        assertBadRequest(rest.getForEntity("/api/v1/transactions/not-a-uuid", JsonNode.class), "INVALID_REQUEST",
                "transactionId: invalid value, expected UUID");
    }

    @Test
    void transferRequestWithMissingFieldsListsThemAll() {
        ResponseEntity<JsonNode> response = post("/api/v1/transfers", "{}", UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        JsonNode errors = response.getBody().path("errors");
        assertThat(errors.path("sourceWalletId").asText()).isEqualTo("must not be null");
        assertThat(errors.path("targetWalletId").asText()).isEqualTo("must not be null");
        assertThat(errors.path("amount").asText()).isEqualTo("must not be null");
    }
}

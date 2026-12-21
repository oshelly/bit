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
    void malformedJsonBodyIsABadRequestNotAServerError() {
        UUID source = fundedWallet("10");

        ResponseEntity<JsonNode> response = postAs(tokenOfWallet(source), "/api/v1/transfers", "{\"sourceWalletId\": ", UUID.randomUUID().toString());

        assertBadRequest(response, "INVALID_REQUEST", "Malformed request body: invalid JSON");
        assertThat(balanceOf(source)).isEqualByComparingTo("10");
    }

    @Test
    void invalidUuidInTheBodyNamesTheFieldButNotTheValue() {
        ResponseEntity<JsonNode> response = postAs(tokenFor(UUID.randomUUID()), "/api/v1/transfers",
                "{\"sourceWalletId\":\"private-value-123\",\"targetWalletId\":\"" + UUID.randomUUID() + "\",\"amount\":1}",
                UUID.randomUUID().toString());

        assertBadRequest(response, "INVALID_REQUEST", "sourceWalletId: invalid value, expected UUID");
        assertThat(response.getBody().toString()).doesNotContain("private-value-123");
    }

    @Test
    void malformedPathIdNamesTheParameter() {
        assertBadRequest(getTransaction("not-a-uuid"), "INVALID_REQUEST",
                "transactionId: invalid value, expected UUID");
    }

    @Test
    void transferRequestWithMissingFieldsListsThemAll() {
        ResponseEntity<JsonNode> response = postAs(tokenFor(UUID.randomUUID()), "/api/v1/transfers", "{}", UUID.randomUUID().toString());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        JsonNode errors = response.getBody().path("errors");
        assertThat(errors.path("sourceWalletId").asText()).isEqualTo("must not be null");
        assertThat(errors.path("targetWalletId").asText()).isEqualTo("must not be null");
        assertThat(errors.path("amount").asText()).isEqualTo("must not be null");
    }
}

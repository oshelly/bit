package com.platform.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.platform.core.UserFixture;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Login, request validation and the zero-credit registration, on the default test configuration (bonus 0). */
class AuthApiIntegrationTest extends AbstractAuthIntegrationTest {

    @Test
    void loginReturnsAWorkingTokenForTheSameUser() {
        String phone = UserFixture.randomPhone();
        JsonNode registered = register(phone).getBody();

        ResponseEntity<JsonNode> response = login(phone, PASSWORD);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getBody().path("token").asText()).isNotBlank();
        assertThat(response.getBody().path("expiresAt").asText()).isNotBlank();
        assertThat(response.getBody().toString()).doesNotContain(PASSWORD).doesNotContain("$2a$");
        ResponseEntity<JsonNode> me = getAs(response.getBody().path("token").asText(), "/api/v1/users/me");
        assertThat(me.getBody().path("userId").asText()).isEqualTo(registered.path("userId").asText());
    }

    @Test
    void loginAcceptsTheLocalIsraeliFormat() {
        String e164 = UserFixture.randomPhone();
        register(e164);

        assertThat(login("0" + e164.substring(4), PASSWORD).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void wrongPasswordAndUnknownPhoneGiveTheIdenticalProblem() {
        String phone = UserFixture.randomPhone();
        register(phone);

        ResponseEntity<JsonNode> wrongPassword = login(phone, "not-the-password");
        ResponseEntity<JsonNode> unknownPhone = login(UserFixture.randomPhone(), PASSWORD);

        for (ResponseEntity<JsonNode> response : java.util.List.of(wrongPassword, unknownPhone)) {
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
            assertThat(response.getBody().path("errorCode").asText()).isEqualTo("AUTHENTICATION_FAILED");
            assertThat(response.getBody().path("detail").asText()).isEqualTo("Authentication failed.");
            assertThat(response.getBody().path("tid").asText()).isNotBlank();
            assertThat(response.getBody().has("token")).isFalse();
        }
        assertThat(wrongPassword.getBody().path("detail")).isEqualTo(unknownPhone.getBody().path("detail"));
        assertThat(wrongPassword.getBody().path("title")).isEqualTo(unknownPhone.getBody().path("title"));
    }

    @Test
    void loginCountsOutcomesWithoutIdentifiers() {
        String phone = UserFixture.randomPhone();
        register(phone);

        login(phone, PASSWORD);
        login(phone, "bad-password-x");

        assertThat(meterCount("LOGIN", "SUCCESS")).isGreaterThanOrEqualTo(1);
        assertThat(meterCount("LOGIN", "BAD_CREDENTIALS")).isGreaterThanOrEqualTo(1);
    }

    @Test
    void zeroConfiguredBonusCreatesAnEmptyWalletWithoutAnyLedgerRows() {
        JsonNode body = registeredUser();
        UUID wallet = UUID.fromString(body.path("walletId").asText());

        assertThat(body.path("balance").decimalValue()).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries WHERE wallet_id = ?", Integer.class, wallet)).isZero();
    }

    @Test
    void registrationValidationNamesEachOffendingFieldAndNeverEchoesValues() {
        ResponseEntity<JsonNode> empty = post("/api/v1/auth/register", "{}", null);
        assertThat(empty.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(empty.getBody().path("errorCode").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(empty.getBody().path("detail").asText())
                .isEqualTo("fullName: must not be blank; password: must not be blank; phoneNumber: must not be blank");
        assertThat(empty.getBody().path("errors").path("password").asText()).isEqualTo("must not be blank");

        ResponseEntity<JsonNode> badPhone = register("+97250SECRETX", "Dana", PASSWORD, null);
        assertThat(badPhone.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(badPhone.getBody().path("detail").asText())
                .isEqualTo("phoneNumber: must be a valid E.164 number, for example +972501234567");
        assertThat(badPhone.getBody().toString()).doesNotContain("SECRETX");

        ResponseEntity<JsonNode> shortPassword = register(UserFixture.randomPhone(), "Dana", "short12", null);
        assertThat(shortPassword.getBody().path("detail").asText()).isEqualTo("password: must be between 8 and 72 bytes");
        assertThat(shortPassword.getBody().toString()).doesNotContain("short12");

        ResponseEntity<JsonNode> badZone = register(UserFixture.randomPhone(), "Dana", PASSWORD, "Mars/Base");
        assertThat(badZone.getBody().path("errors").has("timeZone")).isTrue();

        ResponseEntity<JsonNode> longName = register(UserFixture.randomPhone(), "x".repeat(121), PASSWORD, null);
        assertThat(longName.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(longName.getBody().path("errors").has("fullName")).isTrue();

        ResponseEntity<JsonNode> blankName = register(UserFixture.randomPhone(), "   ", PASSWORD, null);
        assertThat(blankName.getBody().path("errors").has("fullName")).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE full_name = 'Dana' OR full_name LIKE 'xxx%'",
                Integer.class)).isZero();
    }

    @Test
    void loginValidationRejectsMissingFieldsAndMalformedPhonesWith400() {
        ResponseEntity<JsonNode> empty = post("/api/v1/auth/login", "{}", null);
        assertThat(empty.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(empty.getBody().path("errors").has("phoneNumber")).isTrue();
        assertThat(empty.getBody().path("errors").has("password")).isTrue();

        ResponseEntity<JsonNode> malformed = login("not-a-phone", PASSWORD);
        assertThat(malformed.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(malformed.getBody().path("errors").has("phoneNumber")).isTrue();
    }

    @Test
    void malformedJsonIsA400() {
        assertThat(post("/api/v1/auth/register", "{\"phoneNumber\": ", null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private io.micrometer.core.instrument.Counter counter(String operation, String outcome) {
        return meterRegistry.find("payments.auth.total").tag("operation", operation).tag("outcome", outcome).counter();
    }

    private double meterCount(String operation, String outcome) {
        io.micrometer.core.instrument.Counter counter = counter(operation, outcome);
        return counter == null ? 0 : counter.count();
    }

    @org.springframework.beans.factory.annotation.Autowired
    private io.micrometer.core.instrument.MeterRegistry meterRegistry;
}

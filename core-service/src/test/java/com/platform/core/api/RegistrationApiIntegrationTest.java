package com.platform.core.api;

import ch.qos.logback.classic.spi.ILoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.platform.core.UserFixture;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Registration with the production-like 1,000.0000 ILS onboarding credit. */
@TestPropertySource(properties = "app.wallet.initial-balance=1000.0000")
class RegistrationApiIntegrationTest extends AbstractAuthIntegrationTest {

    @Test
    void registrationCreatesUserAndFundedWalletAndReturnsAWorkingToken() {
        String phone = UserFixture.randomPhone();

        ResponseEntity<JsonNode> response = register(phone, "Dana Levi", PASSWORD, "America/New_York");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        JsonNode body = response.getBody();
        assertThat(body.path("userId").asText()).isNotBlank();
        assertThat(body.path("phoneNumber").asText()).isEqualTo(phone);
        assertThat(body.path("fullName").asText()).isEqualTo("Dana Levi");
        assertThat(body.path("timeZone").asText()).isEqualTo("America/New_York");
        assertThat(body.path("walletId").asText()).isNotBlank();
        assertThat(body.path("currency").asText()).isEqualTo("ILS");
        assertThat(body.path("balance").decimalValue()).isEqualByComparingTo("1000");
        assertThat(body.path("token").asText()).isNotBlank();
        assertThat(body.path("expiresAt").asText()).isNotBlank();
        assertThat(body.toString()).doesNotContain(PASSWORD).doesNotContain("passwordHash").doesNotContain("$2a$");

        ResponseEntity<JsonNode> me = getAs(body.path("token").asText(), "/api/v1/users/me");
        assertThat(me.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(me.getBody().path("userId").asText()).isEqualTo(body.path("userId").asText());
    }

    @Test
    void walletAndUserShareTheRequestedTimeZoneAndDefaultToJerusalem() {
        JsonNode custom = register(UserFixture.randomPhone(), "A B", PASSWORD, "Asia/Tokyo").getBody();
        JsonNode defaulted = registeredUser();

        assertThat(jdbc.queryForObject("SELECT time_zone FROM wallets WHERE wallet_id = ?::uuid", String.class,
                custom.path("walletId").asText())).isEqualTo("Asia/Tokyo");
        assertThat(jdbc.queryForObject("SELECT time_zone FROM users WHERE user_id = ?::uuid", String.class,
                custom.path("userId").asText())).isEqualTo("Asia/Tokyo");
        assertThat(defaulted.path("timeZone").asText()).isEqualTo("Asia/Jerusalem");
        assertThat(jdbc.queryForObject("SELECT time_zone FROM wallets WHERE wallet_id = ?::uuid", String.class,
                defaulted.path("walletId").asText())).isEqualTo("Asia/Jerusalem");
    }

    @Test
    void initialCreditIsABalancedDoubleEntryFromAFundingWallet() {
        JsonNode body = registeredUser();
        UUID wallet = UUID.fromString(body.path("walletId").asText());
        UUID user = UUID.fromString(body.path("userId").asText());

        List<Map<String, Object>> entries = jdbc.queryForList(
                "SELECT l.entry_type, l.amount, l.balance_after, w.wallet_type, t.idempotency_key, t.transaction_type "
                        + "FROM ledger_entries l JOIN wallets w ON w.wallet_id = l.wallet_id "
                        + "JOIN transactions t ON t.transaction_id = l.transaction_id "
                        + "WHERE l.transaction_id IN (SELECT transaction_id FROM ledger_entries WHERE wallet_id = ?) "
                        + "ORDER BY l.entry_type", wallet);

        assertThat(entries).hasSize(2);
        Map<String, Object> credit = entries.stream().filter(e -> e.get("entry_type").equals("CREDIT")).findFirst().orElseThrow();
        Map<String, Object> debit = entries.stream().filter(e -> e.get("entry_type").equals("DEBIT")).findFirst().orElseThrow();
        assertThat(credit.get("wallet_type")).isEqualTo("CUSTOMER");
        assertThat((BigDecimal) credit.get("amount")).isEqualByComparingTo("1000");
        assertThat((BigDecimal) credit.get("balance_after")).isEqualByComparingTo("1000");
        assertThat(debit.get("wallet_type")).isEqualTo("SYSTEM_FUNDING");
        assertThat((BigDecimal) debit.get("amount")).isEqualByComparingTo("-1000");
        assertThat(((BigDecimal) credit.get("amount")).add((BigDecimal) debit.get("amount"))).isEqualByComparingTo("0");
        assertThat(credit.get("transaction_type")).isEqualTo("DEPOSIT");
        assertThat(credit.get("idempotency_key")).isEqualTo("registration-credit:" + user);
        assertThat(balanceOf(wallet)).isEqualByComparingTo(ledgerSumOf(wallet)).isEqualByComparingTo("1000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events e JOIN transactions t "
                + "ON t.transaction_id = e.transaction_id WHERE t.target_wallet_id = ? AND e.event_type = 'DEPOSIT_CREATED'",
                Integer.class, wallet)).isEqualTo(1);
    }

    @Test
    void passwordIsStoredOnlyAsABcryptHash() {
        JsonNode body = registeredUser();

        String stored = jdbc.queryForObject("SELECT password_hash FROM users WHERE user_id = ?::uuid", String.class,
                body.path("userId").asText());

        assertThat(stored).startsWith("$2a$04$").isNotEqualTo(PASSWORD).doesNotContain(PASSWORD);
    }

    @Test
    void localIsraeliNumberIsNormalizedToE164() {
        String e164 = UserFixture.randomPhone();
        String local = "0" + e164.substring(4);

        ResponseEntity<JsonNode> response = register(local);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody().path("phoneNumber").asText()).isEqualTo(e164);
        assertThat(jdbc.queryForObject("SELECT phone_number FROM users WHERE user_id = ?::uuid", String.class,
                response.getBody().path("userId").asText())).isEqualTo(e164);
    }

    @Test
    void duplicatePhoneIsA409EvenInAnotherFormatAndCreatesNothing() {
        String e164 = UserFixture.randomPhone();
        register(e164);

        ResponseEntity<JsonNode> sameFormat = register(e164);
        ResponseEntity<JsonNode> localFormat = register("0" + e164.substring(4));

        for (ResponseEntity<JsonNode> response : List.of(sameFormat, localFormat)) {
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(response.getBody().path("errorCode").asText()).isEqualTo("PHONE_ALREADY_REGISTERED");
            assertThat(response.getBody().path("tid").asText()).isNotBlank();
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE phone_number = ?", Integer.class, e164)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallets w JOIN users u ON u.user_id = w.user_id "
                + "WHERE u.phone_number = ?", Integer.class, e164)).isEqualTo(1);
    }

    @Test
    void concurrentRegistrationsOfOnePhoneCreateExactlyOneUserWalletAndCredit() throws Exception {
        String phone = UserFixture.randomPhone();

        List<ResponseEntity<JsonNode>> responses = concurrently(12, () -> register(phone));

        assertThat(responses.stream().filter(r -> r.getStatusCode() == HttpStatus.CREATED).count()).isEqualTo(1);
        assertThat(responses.stream().filter(r -> r.getStatusCode() == HttpStatus.CONFLICT).count()).isEqualTo(11);
        UUID user = jdbc.queryForObject("SELECT user_id FROM users WHERE phone_number = ?", UUID.class, phone);
        UUID wallet = jdbc.queryForObject("SELECT wallet_id FROM wallets WHERE user_id = ?", UUID.class, user);
        assertThat(balanceOf(wallet)).isEqualByComparingTo("1000");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries WHERE wallet_id = ?", Integer.class, wallet))
                .isEqualTo(1);
    }

    @Test
    void concurrentDistinctRegistrationsEachGetExactlyOneThousandAndTheLedgerStaysBalanced() throws Exception {
        List<ResponseEntity<JsonNode>> responses = concurrently(16, () -> register(UserFixture.randomPhone()));

        assertThat(responses).allSatisfy(r -> assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED));
        for (ResponseEntity<JsonNode> response : responses) {
            UUID wallet = UUID.fromString(response.getBody().path("walletId").asText());
            assertThat(balanceOf(wallet)).isEqualByComparingTo("1000");
            assertThat(ledgerSumOf(wallet)).isEqualByComparingTo("1000");
        }
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM ledger_entries", BigDecimal.class))
                .isEqualByComparingTo("0");
    }

    @Test
    void neitherThePasswordNorTheFullPhoneNumberIsEverLogged() {
        String phone = UserFixture.randomPhone();

        List<ILoggingEvent> events = captureLogs(() -> {
            assertThat(register(phone).getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(login(phone, PASSWORD).getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(login(phone, "wrong-password-1").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        });

        assertThat(events).isNotEmpty();
        for (ILoggingEvent event : events) {
            assertThat(event.getFormattedMessage()).as(event.getLoggerName()).doesNotContain(PASSWORD)
                    .doesNotContain("wrong-password-1").doesNotContain(phone).doesNotContain("$2a$");
        }
    }

    @Test
    void registrationCountsAreRecordedWithBoundedTags() {
        double before = meterCount("REGISTER", "SUCCESS");
        double conflictsBefore = meterCount("REGISTER", "DUPLICATE");
        String phone = UserFixture.randomPhone();

        register(phone);
        register(phone);

        assertThat(meterCount("REGISTER", "SUCCESS")).isEqualTo(before + 1);
        assertThat(meterCount("REGISTER", "DUPLICATE")).isEqualTo(conflictsBefore + 1);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private io.micrometer.core.instrument.MeterRegistry meterRegistry;

    private double meterCount(String operation, String outcome) {
        io.micrometer.core.instrument.Counter counter = meterRegistry.find("payments.auth.total")
                .tag("operation", operation).tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }
}

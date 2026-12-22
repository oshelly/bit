package com.platform.identity.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.identity.domain.IssuedToken;
import com.platform.identity.domain.OutboxEvent;
import com.platform.identity.domain.User;
import com.platform.identity.domain.UserStatus;
import com.platform.identity.domain.exception.ConflictException;
import com.platform.identity.domain.exception.ErrorCode;
import com.platform.identity.domain.exception.InvalidRequestException;
import com.platform.identity.domain.port.PasswordHasher;
import com.platform.identity.domain.port.TokenIssuer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RegistrationServiceTest {

    private static final String PHONE = "+972501234567";

    private final ObjectMapper json = new ObjectMapper();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final FakeUserStore users = new FakeUserStore();
    private final FakeOutboxStore outbox = new FakeOutboxStore();
    private final List<String> hashed = new ArrayList<>();
    private int commits;
    private RegistrationService service;

    @BeforeEach
    void setUp() {
        PasswordHasher hasher = new PasswordHasher() {
            @Override
            public String hash(String rawPassword) {
                hashed.add(rawPassword);
                return "bcrypt-of-" + rawPassword;
            }

            @Override
            public boolean matches(String rawPassword, String hash) {
                return false;
            }

            @Override
            public boolean matchesAgainstDummy(String rawPassword) {
                return false;
            }
        };
        TokenIssuer tokens = userId -> new IssuedToken("token-for-" + userId, Instant.parse("2030-01-01T00:00:00Z"));
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(invocation -> {
            // Snapshot the stores so a thrown exception rolls both back, like a real transaction.
            var usersBefore = new java.util.LinkedHashMap<>(users.users);
            int outboxBefore = outbox.appended.size();
            try {
                Object result = invocation.<TransactionCallback<Object>>getArgument(0).doInTransaction(null);
                commits++;
                return result;
            } catch (RuntimeException e) {
                users.users.clear();
                users.users.putAll(usersBefore);
                while (outbox.appended.size() > outboxBefore) {
                    outbox.appended.remove(outbox.appended.size() - 1);
                }
                throw e;
            }
        });
        service = new RegistrationService(users, outbox, hasher, tokens, tx, new DomainMetrics(registry), json);
    }

    @Test
    void registrationSavesAProvisioningUserAndAppendsOneUserRegisteredEventInOneTransaction() throws Exception {
        RegistrationResult result = service.register("0501234567", "  Dana Levi ", "Sup3r-Secret-pw", "Asia/Jerusalem");

        assertThat(result.user().status()).isEqualTo(UserStatus.PROVISIONING);
        assertThat(result.user().phoneNumber().value()).isEqualTo(PHONE);
        assertThat(result.user().fullName()).isEqualTo("Dana Levi");
        assertThat(result.token().token()).isEqualTo("token-for-" + result.user().userId());
        assertThat(users.users).containsKey(result.user().userId());
        assertThat(commits).isEqualTo(1);

        assertThat(outbox.appended).hasSize(1);
        OutboxEvent event = outbox.appended.get(0);
        assertThat(event.eventType()).isEqualTo(OutboxEvent.USER_REGISTERED);
        assertThat(event.aggregateId()).isEqualTo(result.user().userId());
        JsonNode payload = json.readTree(event.payload());
        assertThat(payload.get("userId").asText()).isEqualTo(result.user().userId().toString());
        assertThat(payload.get("phoneNumber").asText()).isEqualTo(PHONE);
        assertThat(payload.get("fullName").asText()).isEqualTo("Dana Levi");
        assertThat(payload.get("timeZone").asText()).isEqualTo("Asia/Jerusalem");
        assertThat(payload.has("passwordHash")).isFalse();
        assertThat(payload.has("password")).isFalse();
    }

    @Test
    void thePasswordIsStoredOnlyAsTheHash() {
        RegistrationResult result = service.register(PHONE, "Dana Levi", "Sup3r-Secret-pw", null);

        assertThat(hashed).containsExactly("Sup3r-Secret-pw");
        assertThat(users.users.get(result.user().userId()).passwordHash()).isEqualTo("bcrypt-of-Sup3r-Secret-pw");
        assertThat(result.user().timeZone().getId()).isEqualTo("Asia/Jerusalem");
    }

    @Test
    void aDuplicatePhoneIsAConflictAndLeavesNoSecondUserOrOutboxRow() {
        service.register(PHONE, "Dana Levi", "Sup3r-Secret-pw", null);

        assertThatThrownBy(() -> service.register("0501234567", "Other Person", "An0ther-Secret-pw", null))
                .isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).errorCode()).isEqualTo(ErrorCode.PHONE_ALREADY_REGISTERED));

        assertThat(users.users).hasSize(1);
        assertThat(outbox.appended).hasSize(1);
        assertThat(registry.get("identity.auth.total").tag("operation", "REGISTER").tag("outcome", "DUPLICATE")
                .counter().count()).isEqualTo(1.0);
    }

    @Test
    void invalidInputIsABadRequestAndNothingIsHashedOrStored() {
        assertThatThrownBy(() -> service.register("nope", "Dana", "Sup3r-Secret-pw", null))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.register(PHONE, " ", "Sup3r-Secret-pw", null))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.register(PHONE, "Dana", "short", null))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.register(PHONE, "Dana", "Sup3r-Secret-pw", "+02:00"))
                .isInstanceOf(InvalidRequestException.class);

        assertThat(hashed).isEmpty();
        assertThat(users.users).isEmpty();
        assertThat(outbox.appended).isEmpty();
    }

    @Test
    void successIsCountedInTheAuthMetric() {
        service.register(PHONE, "Dana Levi", "Sup3r-Secret-pw", null);

        assertThat(registry.get("identity.auth.total").tag("operation", "REGISTER").tag("outcome", "SUCCESS")
                .counter().count()).isEqualTo(1.0);
    }

    @Test
    void theUserTypeInTheOutboxEventHasNoUserObjectLeak() {
        User user = service.register(PHONE, "Dana Levi", "Sup3r-Secret-pw", null).user();

        assertThat(outbox.appended.get(0).payload()).doesNotContain("bcrypt").doesNotContain(user.passwordHash());
    }
}

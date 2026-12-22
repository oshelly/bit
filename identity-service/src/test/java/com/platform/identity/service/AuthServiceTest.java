package com.platform.identity.service;

import com.platform.identity.domain.IssuedToken;
import com.platform.identity.domain.PhoneNumber;
import com.platform.identity.domain.User;
import com.platform.identity.domain.exception.ErrorCode;
import com.platform.identity.domain.exception.InvalidRequestException;
import com.platform.identity.domain.exception.UnauthorizedException;
import com.platform.identity.domain.port.PasswordHasher;
import com.platform.identity.domain.port.TokenIssuer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthServiceTest {

    private static final String PHONE = "+972501234567";

    private final List<String> hasherCalls = new ArrayList<>();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private User stored;
    private AuthService service;

    @BeforeEach
    void setUp() {
        stored = User.newUser(PhoneNumber.of(PHONE), "Dana Levi", "hash-of-correct-password", ZoneId.of("Asia/Jerusalem"));
        FakeUserStore users = new FakeUserStore();
        users.insertIfAbsent(stored);
        PasswordHasher hasher = new PasswordHasher() {
            @Override
            public String hash(String rawPassword) {
                return "hash-of-" + rawPassword;
            }

            @Override
            public boolean matches(String rawPassword, String hash) {
                hasherCalls.add("matches");
                return hash.equals("hash-of-" + rawPassword);
            }

            @Override
            public boolean matchesAgainstDummy(String rawPassword) {
                hasherCalls.add("dummy");
                return false;
            }
        };
        TokenIssuer tokens = userId -> new IssuedToken("token-for-" + userId, Instant.parse("2030-01-01T00:00:00Z"));
        service = new AuthService(users, hasher, tokens, new DomainMetrics(registry));
    }

    @Test
    void correctCredentialsIssueATokenForTheUser() {
        LoginResult result = service.login("0501234567", "correct-password");

        assertThat(result.user().userId()).isEqualTo(stored.userId());
        assertThat(result.token().token()).isEqualTo("token-for-" + stored.userId());
        assertThat(hasherCalls).containsExactly("matches");
        assertThat(registry.get("identity.auth.total").tag("operation", "LOGIN").tag("outcome", "SUCCESS").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void wrongPasswordIsUnauthorizedAndIssuesNothing() {
        assertThatThrownBy(() -> service.login(PHONE, "wrong-password"))
                .isInstanceOf(UnauthorizedException.class)
                .satisfies(e -> assertThat(((UnauthorizedException) e).errorCode()).isEqualTo(ErrorCode.AUTHENTICATION_FAILED));
        assertThat(hasherCalls).containsExactly("matches");
        assertThat(registry.get("identity.auth.total").tag("outcome", "BAD_CREDENTIALS").counter().count()).isEqualTo(1.0);
    }

    @Test
    void unknownPhoneBurnsTheSameHashingTimeAndLooksIdenticalToAWrongPassword() {
        UnauthorizedException unknown = org.junit.jupiter.api.Assertions.assertThrows(UnauthorizedException.class,
                () -> service.login("+972509999999", "whatever-pass"));
        UnauthorizedException wrong = org.junit.jupiter.api.Assertions.assertThrows(UnauthorizedException.class,
                () -> service.login(PHONE, "wrong-password"));

        assertThat(hasherCalls).containsExactly("dummy", "matches");
        assertThat(unknown.errorCode()).isEqualTo(wrong.errorCode());
        assertThat(unknown.detail()).isEqualTo(wrong.detail());
        assertThat(unknown.getMessage()).isEqualTo(wrong.getMessage());
    }

    @Test
    void malformedPhoneIsABadRequestNotAnAuthenticationFailure() {
        assertThatThrownBy(() -> service.login("nope", "whatever-pass")).isInstanceOf(InvalidRequestException.class);
        assertThat(hasherCalls).isEmpty();
    }

    @Test
    void aProvisioningUserCanLogInAndTheResultCarriesTheStatus() {
        LoginResult result = service.login(PHONE, "correct-password");

        assertThat(result.user().status()).isEqualTo(com.platform.identity.domain.UserStatus.PROVISIONING);
    }
}

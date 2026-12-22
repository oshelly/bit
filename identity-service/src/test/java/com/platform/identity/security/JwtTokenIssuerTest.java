package com.platform.identity.security;

import com.platform.identity.domain.IssuedToken;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtTokenIssuerTest {

    private static final String SECRET = "unit-test-secret-that-is-at-least-32-bytes-long!";
    private static final JwtProperties PROPERTIES = new JwtProperties(SECRET, Duration.ofMinutes(30), "bit-p2p-test");

    private final Clock clock = Clock.fixed(Instant.now(), ZoneOffset.UTC);

    @Test
    void issuesAnHs256TokenWhoseSubjectIsTheUserAndWhichExpiresAfterTheTtl() {
        UUID userId = UUID.randomUUID();
        IssuedToken issued = new JwtTokenIssuer(PROPERTIES, clock).issue(userId);

        Jwt jwt = JwtKeys.decoder(PROPERTIES).decode(issued.token());

        assertThat(jwt.getHeaders()).containsEntry("alg", "HS256");
        assertThat(jwt.getSubject()).isEqualTo(userId.toString());
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("bit-p2p-test");
        assertThat(jwt.getExpiresAt()).isEqualTo(clock.instant().plus(Duration.ofMinutes(30)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        assertThat(issued.expiresAt()).isEqualTo(jwt.getExpiresAt());
        assertThat(jwt.getId()).isNotBlank();
    }

    @Test
    void carriesNoPersonalDataBeyondTheOpaqueUserId() {
        IssuedToken issued = new JwtTokenIssuer(PROPERTIES, clock).issue(UUID.randomUUID());

        Jwt jwt = JwtKeys.decoder(PROPERTIES).decode(issued.token());

        assertThat(jwt.getClaims().keySet()).containsExactlyInAnyOrder("sub", "iss", "iat", "exp", "jti");
    }

    @Test
    void tokenSignedWithAnotherSecretIsRejected() {
        JwtProperties other = new JwtProperties("another-secret-that-is-also-32-bytes-long!!", Duration.ofMinutes(5),
                "bit-p2p-test");
        String token = new JwtTokenIssuer(other, clock).issue(UUID.randomUUID()).token();

        assertThatThrownBy(() -> JwtKeys.decoder(PROPERTIES).decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void tokenFromAnotherIssuerIsRejected() {
        JwtProperties other = new JwtProperties(SECRET, Duration.ofMinutes(5), "someone-else");
        String token = new JwtTokenIssuer(other, clock).issue(UUID.randomUUID()).token();

        assertThatThrownBy(() -> JwtKeys.decoder(PROPERTIES).decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void expiredTokenIsRejected() {
        Clock past = Clock.fixed(Instant.now().minus(Duration.ofHours(2)), ZoneOffset.UTC);
        String token = new JwtTokenIssuer(PROPERTIES, past).issue(UUID.randomUUID()).token();

        JwtDecoder decoder = JwtKeys.decoder(PROPERTIES);
        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void secretShorterThan256BitsIsRejectedAtStartup() {
        assertThatThrownBy(() -> new JwtProperties("x".repeat(31), Duration.ofMinutes(5), "iss"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("at least 32 bytes");
        assertThat(new JwtProperties("x".repeat(32), Duration.ofMinutes(5), "iss").secret()
                .getBytes(StandardCharsets.UTF_8)).hasSize(32);
    }

    @Test
    void nonPositiveTtlAndBlankIssuerAreRejected() {
        assertThatThrownBy(() -> new JwtProperties(SECRET, Duration.ZERO, "iss")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtProperties(SECRET, Duration.ofMinutes(-1), "iss")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtProperties(SECRET, Duration.ofMinutes(1), " ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void toStringNeverPrintsTheSecret() {
        assertThat(PROPERTIES.toString()).doesNotContain(SECRET);
    }
}

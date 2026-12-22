package com.platform.history.security;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Fast unit test: the shared JWT settings are validated at startup and never printed with the secret. */
class JwtPropertiesTest {

    private static final String VALID_SECRET = "0123456789abcdef0123456789abcdef";

    @Test
    void acceptsASecretOfAtLeast256BitsAPositiveTtlAndAnIssuer() {
        JwtProperties properties = new JwtProperties(VALID_SECRET, Duration.ofHours(1), "bit-p2p-app");

        assertThat(properties.issuer()).isEqualTo("bit-p2p-app");
    }

    @Test
    void rejectsAMissingOrTooShortSecret() {
        assertThatThrownBy(() -> new JwtProperties(null, Duration.ofHours(1), "issuer"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtProperties("short", Duration.ofHours(1), "issuer"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsAMissingZeroOrNegativeTtl() {
        assertThatThrownBy(() -> new JwtProperties(VALID_SECRET, null, "issuer"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtProperties(VALID_SECRET, Duration.ZERO, "issuer"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtProperties(VALID_SECRET, Duration.ofSeconds(-1), "issuer"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsAMissingOrBlankIssuer() {
        assertThatThrownBy(() -> new JwtProperties(VALID_SECRET, Duration.ofHours(1), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JwtProperties(VALID_SECRET, Duration.ofHours(1), " "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void toStringNeverContainsTheSecret() {
        assertThat(new JwtProperties(VALID_SECRET, Duration.ofHours(1), "issuer").toString())
                .doesNotContain(VALID_SECRET);
    }
}

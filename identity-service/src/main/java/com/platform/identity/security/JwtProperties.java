package com.platform.identity.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * {@code app.security.jwt.*}. The HS256 secret must be at least 256 bits; startup fails otherwise. In production it is
 * injected through the {@code JWT_SECRET} environment variable (secret manager), never committed.
 */
@ConfigurationProperties(prefix = "app.security.jwt")
public record JwtProperties(String secret, Duration ttl, String issuer) {

    public static final int MIN_SECRET_BYTES = 32;

    public JwtProperties {
        boolean isSecretTooShort = secret == null || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES;
        if (isSecretTooShort) {
            throw new IllegalArgumentException("app.security.jwt.secret must be at least " + MIN_SECRET_BYTES
                    + " bytes (256 bits)");
        }
        boolean isTtlNotPositive = ttl == null || ttl.isZero() || ttl.isNegative();
        if (isTtlNotPositive) {
            throw new IllegalArgumentException("app.security.jwt.ttl must be positive");
        }
        boolean isIssuerBlank = issuer == null || issuer.isBlank();
        if (isIssuerBlank) {
            throw new IllegalArgumentException("app.security.jwt.issuer must not be blank");
        }
    }

    @Override
    public String toString() {
        return "JwtProperties[ttl=" + ttl + ", issuer=" + issuer + "]";
    }
}

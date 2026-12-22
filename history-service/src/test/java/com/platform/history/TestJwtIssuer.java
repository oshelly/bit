package com.platform.history;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.platform.history.security.JwtKeys;
import com.platform.history.security.JwtProperties;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Test-only stand-in for identity-service: mints HS256 tokens with the shared secret and issuer so the resource-server
 * validation of history-service can be exercised. The production service never issues tokens.
 */
public final class TestJwtIssuer {

    private final JwtProperties properties;
    private final Clock clock;
    private final JwtEncoder encoder;

    public TestJwtIssuer(JwtProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(JwtKeys.secretKey(properties)));
    }

    /** {@code sub} = user id, plus {@code iss}, {@code iat}, {@code exp}, {@code jti}. */
    public String issue(UUID userId) {
        Instant issuedAt = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .subject(userId.toString())
                .issuedAt(issuedAt)
                .expiresAt(issuedAt.plus(properties.ttl()))
                .id(UUID.randomUUID().toString())
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}

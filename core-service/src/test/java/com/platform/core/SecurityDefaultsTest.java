package com.platform.core;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** Pins the shipped defaults of application.yml: production strength, a 256-bit dev secret, the 1000 ILS bonus. */
class SecurityDefaultsTest {

    private static String raw(String property) throws IOException {
        PropertySource<?> yaml = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml")).get(0);
        return String.valueOf(yaml.getProperty(property));
    }

    @Test
    void bcryptStrengthDefaultsToTwelveAndIsOverridable() throws IOException {
        assertThat(raw("app.security.bcrypt-strength")).isEqualTo("${BCRYPT_STRENGTH:12}");
    }

    @Test
    void jwtSecretIsInjectedFromTheEnvironmentWithAtLeast256BitDevDefault() throws IOException {
        String value = raw("app.security.jwt.secret");

        assertThat(value).startsWith("${JWT_SECRET:").endsWith("}");
        String devDefault = value.substring("${JWT_SECRET:".length(), value.length() - 1);
        assertThat(devDefault.getBytes(StandardCharsets.UTF_8).length).isGreaterThanOrEqualTo(32);
        assertThat(devDefault.toLowerCase()).contains("dev-only");
    }

    @Test
    void jwtTtlAndIssuerAreConfigurable() throws IOException {
        assertThat(raw("app.security.jwt.ttl")).isEqualTo("${JWT_TTL:1h}");
        assertThat(raw("app.security.jwt.issuer")).isEqualTo("${JWT_ISSUER:bit-p2p-app}");
    }

    @Test
    void initialWalletBalanceDefaultsToOneThousandIls() throws IOException {
        assertThat(raw("app.wallet.initial-balance")).isEqualTo("${WALLET_INITIAL_BALANCE:1000.0000}");
    }
}

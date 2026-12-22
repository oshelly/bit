package com.platform.identity;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** Pins the shipped defaults of application.yml: port, isolated schema, topics, shared JWT, verbose logging. */
class IdentityServiceDefaultsTest {

    private static String raw(String property) throws IOException {
        PropertySource<?> yaml = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml")).get(0);
        return String.valueOf(yaml.getProperty(property));
    }

    @Test
    void runsOnPort8081() throws IOException {
        assertThat(raw("server.port")).isEqualTo("8081");
    }

    @Test
    void flywayIsConfinedToTheIdentitySchema() throws IOException {
        assertThat(raw("spring.flyway.schemas")).isEqualTo("identity");
        assertThat(raw("spring.flyway.default-schema")).isEqualTo("identity");
        assertThat(raw("spring.flyway.create-schemas")).isEqualTo("true");
    }

    @Test
    void kafkaTopicsAndConsumerGroup() throws IOException {
        assertThat(raw("platform.outbox.topic")).isEqualTo("identity.users.events");
        assertThat(raw("platform.identity.topics.users-events")).isEqualTo("identity.users.events");
        assertThat(raw("platform.identity.topics.wallet-lifecycle")).isEqualTo("wallet.lifecycle.events");
        assertThat(raw("spring.kafka.consumer.group-id")).isEqualTo("identity-service");
        assertThat(raw("spring.kafka.consumer.properties.group.protocol")).isEqualTo("consumer");
    }

    @Test
    void jwtSettingsAreSharedWithCoreServiceThroughTheSameVariables() throws IOException {
        String secret = raw("app.security.jwt.secret");
        assertThat(secret).startsWith("${JWT_SECRET:").endsWith("}");
        String dev = secret.substring("${JWT_SECRET:".length(), secret.length() - 1);
        assertThat(dev.getBytes(StandardCharsets.UTF_8).length).isGreaterThanOrEqualTo(32);
        assertThat(dev).contains("dev-only");
        assertThat(raw("app.security.jwt.issuer")).isEqualTo("${JWT_ISSUER:bit-p2p-app}");
        assertThat(raw("app.security.bcrypt-strength")).isEqualTo("${BCRYPT_STRENGTH:12}");
    }

    @Test
    void loggingIsVerboseByDefaultWithEnvironmentOverrides() throws IOException {
        assertThat(raw("logging.level.com.platform.identity")).isEqualTo("${LOG_LEVEL_IDENTITY:DEBUG}");
        assertThat(raw("logging.level.org.springframework.jdbc.core.JdbcTemplate")).isEqualTo("${LOG_LEVEL_SQL:DEBUG}");
        assertThat(raw("logging.level.org.springframework.jdbc.core.StatementCreatorUtils"))
                .isEqualTo("${LOG_LEVEL_SQL_BIND:TRACE}");
    }

    @Test
    void migrationsDeclareTheSpecifiedColumnsInTheIdentitySchemaOnly() throws IOException {
        String users = new String(new ClassPathResource("db/migration/V1__identity_users.sql").getInputStream()
                .readAllBytes(), StandardCharsets.UTF_8);
        String outbox = new String(new ClassPathResource("db/migration/V2__identity_outbox.sql").getInputStream()
                .readAllBytes(), StandardCharsets.UTF_8);

        assertThat(users).contains("user_id", "phone_number", "full_name", "password_hash", "time_zone",
                "'PROVISIONING'", "'ACTIVE'", "created_at", "activated_at", "UNIQUE (phone_number)");
        assertThat(outbox).contains("event_id", "aggregate_id", "event_type", "payload", "JSONB", "status",
                "locked_until", "retry_count", "tid", "created_at");
        assertThat(users + outbox).doesNotContain("REFERENCES").doesNotContainIgnoringCase("public.");
    }
}

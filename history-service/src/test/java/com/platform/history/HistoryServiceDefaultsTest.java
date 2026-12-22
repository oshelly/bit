package com.platform.history;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** Pins the shipped defaults of application.yml: port, isolated schema, topic, shared JWT, verbose logging. */
class HistoryServiceDefaultsTest {

    private static String raw(String property) throws IOException {
        PropertySource<?> yaml = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml")).get(0);
        return String.valueOf(yaml.getProperty(property));
    }

    @Test
    void runsOnPort8082() throws IOException {
        assertThat(raw("server.port")).isEqualTo("8082");
    }

    @Test
    void flywayIsConfinedToTheHistorySchema() throws IOException {
        assertThat(raw("spring.flyway.schemas")).isEqualTo("history");
        assertThat(raw("spring.flyway.default-schema")).isEqualTo("history");
        assertThat(raw("spring.flyway.create-schemas")).isEqualTo("true");
    }

    @Test
    void consumesTheLifecycleTopicWithManualAcknowledgment() throws IOException {
        assertThat(raw("platform.history.topics.lifecycle-events")).isEqualTo("transactions.lifecycle.events");
        assertThat(raw("spring.kafka.consumer.group-id")).isEqualTo("history-service");
        assertThat(raw("spring.kafka.consumer.enable-auto-commit")).isEqualTo("false");
        assertThat(raw("spring.kafka.listener.ack-mode")).isEqualTo("manual_immediate");
        assertThat(raw("spring.kafka.consumer.properties.group.protocol")).isEqualTo("consumer");
    }

    @Test
    void jwtSettingsAreSharedWithTheOtherServicesThroughTheSameVariables() throws IOException {
        String secret = raw("app.security.jwt.secret");
        assertThat(secret).startsWith("${JWT_SECRET:").endsWith("}");
        String developmentSecret = secret.substring("${JWT_SECRET:".length(), secret.length() - 1);
        assertThat(developmentSecret.getBytes(StandardCharsets.UTF_8).length).isGreaterThanOrEqualTo(32);
        assertThat(raw("app.security.jwt.issuer")).isEqualTo("${JWT_ISSUER:bit-p2p-app}");
    }

    @Test
    void loggingIsVerboseByDefaultWithEnvironmentOverrides() throws IOException {
        assertThat(raw("logging.level.com.platform.history")).isEqualTo("${LOG_LEVEL_HISTORY:DEBUG}");
        assertThat(raw("logging.level.org.springframework.jdbc.core.JdbcTemplate")).isEqualTo("${LOG_LEVEL_SQL:DEBUG}");
    }

    @Test
    void theReadModelMigrationHasNoForeignKeysAndTheRequiredIndexes() throws IOException {
        String migration = new String(new ClassPathResource("db/migration/V1__history_view.sql").getInputStream()
                .readAllBytes(), StandardCharsets.UTF_8);

        assertThat(migration).doesNotContainIgnoringCase("REFERENCES").doesNotContainIgnoringCase("FOREIGN KEY");
        assertThat(migration).contains("PRIMARY KEY (owner_wallet_id, transaction_id)");
        assertThat(migration).contains("(owner_user_id, occurred_at DESC, transaction_id DESC)");
        assertThat(migration).contains("(owner_user_id, transaction_type, status, occurred_at DESC)");
        assertThat(migration).contains("currency                CHAR(3)");
    }
}

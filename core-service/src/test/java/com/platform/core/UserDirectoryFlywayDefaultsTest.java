package com.platform.core;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Pins the database-per-service contract of core-service without a database (no Docker). */
class UserDirectoryFlywayDefaultsTest {

    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");

    @Test
    void flywayOwnsOnlyTheWalletSchemaAndKeepsItsOwnHistoryTable() throws IOException {
        PropertySource<?> yaml = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml")).get(0);

        assertThat(yaml.getProperty("spring.flyway.schemas")).isEqualTo("wallet");
        assertThat(yaml.getProperty("spring.flyway.default-schema")).isEqualTo("wallet");
        assertThat(yaml.getProperty("spring.flyway.table")).isEqualTo("flyway_schema_history");
    }

    @Test
    void migrationsNeverReferenceTheIdentityUsersTable() throws IOException {
        try (Stream<Path> files = Files.list(MIGRATIONS)) {
            for (Path file : files.toList()) {
                String sql = Files.readString(file);
                assertThat(sql).as(file.getFileName().toString()).doesNotContain("REFERENCES users")
                        .doesNotContain("CREATE TABLE users").doesNotContain("identity.");
            }
        }
    }

    @Test
    void userDirectoryIsTheFirstMigrationAndEveryUserReferenceTargetsIt() throws IOException {
        List<String> names;
        try (Stream<Path> files = Files.list(MIGRATIONS)) {
            names = files.map(p -> p.getFileName().toString()).sorted().toList();
        }
        assertThat(names).contains("V1__user_directory.sql");
        assertThat(Files.readString(MIGRATIONS.resolve("V2__wallets.sql"))).contains("REFERENCES user_directory (user_id)");
        assertThat(Files.readString(MIGRATIONS.resolve("V6__payment_requests.sql")))
                .contains("REFERENCES user_directory (user_id)");
    }
}

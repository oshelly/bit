package com.platform.core;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/** Local development must be verbose by default (see verbose-dev-observability/SKILL.md). */
class VerboseLoggingDefaultsTest {

    @Test
    void applicationYmlEnablesDebugAndSqlTracingByDefaultWithEnvironmentOverrides() throws IOException {
        PropertySource<?> yaml = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml")).get(0);

        assertThat(yaml.getProperty("logging.level.com.platform.core")).isEqualTo("${LOG_LEVEL_CORE:DEBUG}");
        assertThat(yaml.getProperty("logging.level.org.hibernate.SQL")).isEqualTo("${LOG_LEVEL_SQL:DEBUG}");
        assertThat(yaml.getProperty("logging.level.org.hibernate.orm.jdbc.bind")).isEqualTo("${LOG_LEVEL_SQL_BIND:TRACE}");
        assertThat(yaml.getProperty("logging.level.org.springframework.jdbc.core.JdbcTemplate"))
                .isEqualTo("${LOG_LEVEL_SQL:DEBUG}");
        assertThat(yaml.getProperty("logging.level.org.springframework.jdbc.core.StatementCreatorUtils"))
                .isEqualTo("${LOG_LEVEL_SQL_BIND:TRACE}");
    }
}

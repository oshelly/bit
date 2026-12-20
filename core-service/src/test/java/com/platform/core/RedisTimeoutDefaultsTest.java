package com.platform.core;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** The Redis socket connect timeout must be separate from, and longer than, the command timeout. */
class RedisTimeoutDefaultsTest {

    private static final Pattern PLACEHOLDER = Pattern.compile("[$][{](\\w+):(\\d+)ms[}]");

    private static Duration defaultOf(PropertySource<?> yaml, String property, String expectedVariable) {
        Matcher matcher = PLACEHOLDER.matcher(String.valueOf(yaml.getProperty(property)));
        assertThat(matcher.matches()).as(property).isTrue();
        assertThat(matcher.group(1)).isEqualTo(expectedVariable);
        return Duration.ofMillis(Long.parseLong(matcher.group(2)));
    }

    @Test
    void connectTimeoutAndCommandTimeoutAreSeparateConfigurableAndOrdered() throws IOException {
        PropertySource<?> yaml = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml")).get(0);

        Duration connect = defaultOf(yaml, "spring.data.redis.connect-timeout", "REDIS_CONNECT_TIMEOUT");
        Duration command = defaultOf(yaml, "spring.data.redis.timeout", "REDIS_COMMAND_TIMEOUT");

        assertThat(connect).isEqualTo(Duration.ofMillis(500));
        assertThat(command).isLessThan(connect);
    }
}

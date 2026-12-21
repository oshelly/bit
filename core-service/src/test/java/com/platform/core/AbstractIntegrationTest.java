package com.platform.core;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Base class for integration tests. Containers are singletons shared by every test class so the cached
 * Spring context never points at a container that a previous test class has already stopped.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {"platform.outbox.sweeper.enabled=false", "platform.settlement.consumer.enabled=false",
        // Keep the build output readable: SQL and bind tracing is a local-development aid.
        "logging.level.org.hibernate.SQL=INFO", "logging.level.org.hibernate.orm.jdbc.bind=INFO",
        "logging.level.org.springframework.jdbc.core.JdbcTemplate=INFO",
        "logging.level.org.springframework.jdbc.core.StatementCreatorUtils=INFO",
        // Tests hash with the BCrypt minimum cost; SecurityDefaultsTest and BcryptPasswordHasherTest pin the production value 12.
        "app.security.bcrypt-strength=4",
        // Legacy financial tests assume wallets start empty; registration tests override this to 1000.0000.
        "app.wallet.initial-balance=0.0000"})
public abstract class AbstractIntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("postgres:16-alpine"));

    @ServiceConnection
    static final KafkaContainer KAFKA =
            new KafkaContainer(DockerImageName.parse("apache/kafka:4.0.0"));

    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                    .withExposedPorts(6379);

    static {
        POSTGRES.start();
        KAFKA.start();
        REDIS.start();
    }

    public static String kafkaBootstrapServers() {
        return KAFKA.getBootstrapServers();
    }

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        // Production default is 20ms; tests use a roomy timeout so a loaded machine cannot cause spurious 503s.
        registry.add("spring.data.redis.timeout", () -> "2s");
    }
}

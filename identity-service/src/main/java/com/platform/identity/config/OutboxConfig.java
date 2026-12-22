package com.platform.identity.config;

import com.platform.identity.domain.OutboxRetryPolicy;
import com.platform.identity.domain.OutboxSettings;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Duration;

@Configuration
@EnableScheduling
public class OutboxConfig {

    @Bean
    public OutboxSettings outboxSettings(
            @Value("${platform.outbox.batch-size:200}") int batchSize,
            @Value("${platform.outbox.lease:30s}") Duration lease,
            @Value("${platform.outbox.publish-timeout:5s}") Duration publishTimeout,
            @Value("${platform.outbox.backoff-base:1s}") Duration backoffBase,
            @Value("${platform.outbox.backoff-cap:5m}") Duration backoffCap,
            @Value("${platform.outbox.max-retries:10}") int maxRetries) {
        return new OutboxSettings(batchSize, lease, publishTimeout,
                new OutboxRetryPolicy(backoffBase, backoffCap, maxRetries));
    }
}

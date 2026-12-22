package com.platform.identity.domain;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class OutboxRetryPolicyTest {

    private final OutboxRetryPolicy policy = new OutboxRetryPolicy(Duration.ofSeconds(1), Duration.ofMinutes(5), 10);

    @Test
    void backoffDoublesAfterEveryFailure() {
        assertThat(policy.backoffAfter(1)).isEqualTo(Duration.ofSeconds(1));
        assertThat(policy.backoffAfter(2)).isEqualTo(Duration.ofSeconds(2));
        assertThat(policy.backoffAfter(3)).isEqualTo(Duration.ofSeconds(4));
        assertThat(policy.backoffAfter(4)).isEqualTo(Duration.ofSeconds(8));
        assertThat(policy.backoffAfter(8)).isEqualTo(Duration.ofSeconds(128));
    }

    @Test
    void backoffIsCappedAndNeverOverflows() {
        assertThat(policy.backoffAfter(9)).isEqualTo(Duration.ofSeconds(256));
        assertThat(policy.backoffAfter(10)).isEqualTo(Duration.ofMinutes(5));
        assertThat(policy.backoffAfter(64)).isEqualTo(Duration.ofMinutes(5));
        assertThat(policy.backoffAfter(Integer.MAX_VALUE)).isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void eventIsExhaustedAfterTheConfiguredNumberOfFailures() {
        assertThat(policy.isExhausted(9)).isFalse();
        assertThat(policy.isExhausted(10)).isTrue();
        assertThat(policy.isExhausted(11)).isTrue();
        assertThat(policy.maxRetries()).isEqualTo(10);
    }
}

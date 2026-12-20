package com.platform.core;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Overrides the accept-all production policy with a controllable one. */
@TestConfiguration
public class SettlementTestConfig {

    @Bean
    @Primary
    public RejectingSettlementPolicy rejectingSettlementPolicy() {
        return new RejectingSettlementPolicy();
    }
}

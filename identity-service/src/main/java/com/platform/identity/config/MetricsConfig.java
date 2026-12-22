package com.platform.identity.config;

import io.micrometer.core.instrument.config.MeterFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MetricsConfig {

    @Bean
    public MeterFilter ignoreHighCardinalityTags() {
        return MeterFilter.ignoreTags("user_id", "account_id", "phone_number", "tid", "sid");
    }

    @Bean
    public MeterFilter limitIdentityOutcomeTagValues() {
        return MeterFilter.maximumAllowableTags("identity.", "outcome", 8, MeterFilter.deny());
    }

    @Bean
    public MeterFilter limitIdentityOperationTagValues() {
        return MeterFilter.maximumAllowableTags("identity.", "operation", 8, MeterFilter.deny());
    }
}

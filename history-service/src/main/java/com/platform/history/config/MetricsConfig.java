package com.platform.history.config;

import io.micrometer.core.instrument.config.MeterFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class MetricsConfig {

    @Bean
    public MeterFilter ignoreHighCardinalityTags() {
        return MeterFilter.ignoreTags(
                "customer_id",
                "user_id",
                "account_id",
                "transaction_id",
                "idempotency_key",
                "tid",
                "sid"
        );
    }

    @Bean
    public MeterFilter limitPaymentFlowTagValues() {
        return MeterFilter.maximumAllowableTags("payments.", "flow", 8, MeterFilter.deny());
    }

    @Bean
    public MeterFilter limitPaymentOutcomeTagValues() {
        return MeterFilter.maximumAllowableTags("payments.", "outcome", 8, MeterFilter.deny());
    }

    @Bean
    public MeterFilter limitPaymentCurrencyTagValues() {
        return MeterFilter.maximumAllowableTags("payments.", "currency", 8, MeterFilter.deny());
    }

    @Bean
    public MeterFilter limitPaymentChannelTagValues() {
        return MeterFilter.maximumAllowableTags("payments.", "channel", 8, MeterFilter.deny());
    }
}

package com.platform.core.config;

import com.platform.core.domain.Money;
import com.platform.core.domain.WalletProvisioningSettings;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;

/** {@code app.wallet.initial-balance}: ILS credited from SYSTEM_FUNDING when a wallet is provisioned (0 disables, default 1000.0000). */
@Configuration
@EnableConfigurationProperties(ProvisioningConfig.WalletProperties.class)
public class ProvisioningConfig {

    @ConfigurationProperties(prefix = "app.wallet")
    public record WalletProperties(BigDecimal initialBalance) {
    }

    /** Fails startup on a negative amount, more than 4 decimals or more than 12 integer digits. */
    @Bean
    WalletProvisioningSettings walletProvisioningSettings(WalletProperties properties) {
        BigDecimal configured = properties.initialBalance() == null ? new BigDecimal("1000.0000") : properties.initialBalance();
        return new WalletProvisioningSettings(Money.ils(configured));
    }
}

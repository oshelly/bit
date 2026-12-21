package com.platform.core.service;

import com.platform.core.domain.FundingWallets;
import com.platform.core.domain.Money;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.WalletType;
import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.InvalidRequestException;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.WalletStore;
import com.platform.observability.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

@Service
public class WalletService {

    private static final Logger LOGGER = LoggerFactory.getLogger(WalletService.class);

    private final WalletStore wallets;
    private final TransactionTemplate transactionTemplate;
    private final DomainMetrics metrics;

    public WalletService(WalletStore wallets, TransactionTemplate transactionTemplate, DomainMetrics metrics) {
        this.wallets = wallets;
        this.transactionTemplate = transactionTemplate;
        this.metrics = metrics;
    }

    /** Naturally idempotent: {@code UNIQUE (customer_id, currency)} returns the existing wallet on repeat calls. */
    public WalletCreation createWallet(String customerId, String currency, String timeZone) {
        long start = System.nanoTime();
        try (LogContext.Scope ignored = LogContext.withTags(Map.of(
                "flow", Flow.WALLET_CREATION.name(), "step", "WALLET_INSERT", "customer_id", String.valueOf(customerId)))) {
            LOGGER.debug("Wallet creation requested: customer={} currency={} timeZone={}", customerId, currency,
                    timeZone == null ? "(default)" : timeZone);
            WalletCreation result = transactionTemplate.execute(status -> doCreate(customerId, currency, timeZone));
            LOGGER.debug("Wallet creation outcome: wallet={} created={}", result.wallet().walletId(), result.created());
            metrics.record(Flow.WALLET_CREATION, Money.ILS,
                    result.created() ? Outcome.SUCCESS : Outcome.DUPLICATE_SHORT_CIRCUIT, start);
            if (result.created()) {
                LOGGER.info("Wallet created");
            } else {
                LOGGER.info("Wallet already exists, returning existing wallet");
            }
            return result;
        } catch (Exception e) {
            metrics.record(Flow.WALLET_CREATION, Money.ILS, DomainMetrics.outcomeOf(e), start);
            throw e;
        }
    }

    public Wallet getWallet(UUID walletId) {
        Wallet wallet = wallets.findById(walletId).orElseThrow(() -> ResourceNotFoundException.wallet(walletId));
        LOGGER.debug("Wallet lookup: wallet={} type={}", walletId, wallet.type());
        if (wallet.type() != WalletType.CUSTOMER) {
            throw ResourceNotFoundException.wallet(walletId);
        }
        return wallet;
    }

    private WalletCreation doCreate(String customerId, String currency, String timeZone) {
        if (customerId == null || customerId.isBlank()) {
            throw InvalidRequestException.field("customerId", "must not be blank");
        }
        if (customerId.length() > 64) {
            throw InvalidRequestException.field("customerId", "must be at most 64 characters");
        }
        Money.of(BigDecimal.ZERO, currency == null ? Money.ILS : currency);
        ZoneId zone = Wallet.parseTimeZone(timeZone);
        LOGGER.debug("Resolved wallet time zone: {}", zone);
        if (FundingWallets.isReservedCustomerId(customerId)) {
            throw new BusinessRuleException();
        }
        Wallet candidate = Wallet.newCustomerWallet(customerId, zone);
        boolean created = wallets.insertIfAbsent(candidate);
        Wallet stored = wallets.findByCustomerIdAndCurrency(customerId, Money.ILS)
                .orElseThrow(ResourceNotFoundException::new);
        return new WalletCreation(stored, created);
    }
}

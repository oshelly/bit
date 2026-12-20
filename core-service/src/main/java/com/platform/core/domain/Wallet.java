package com.platform.core.domain;

import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ErrorCode;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Immutable wallet snapshot. Customer wallets can never go negative; funding wallets may. */
public final class Wallet {

    private final UUID walletId;
    private final String customerId;
    private final WalletType type;
    private final Money balance;
    private final long version;
    private final Instant createdAt;

    public Wallet(UUID walletId, String customerId, WalletType type, Money balance, long version, Instant createdAt) {
        this.walletId = Objects.requireNonNull(walletId, "walletId");
        this.customerId = Objects.requireNonNull(customerId, "customerId");
        this.type = Objects.requireNonNull(type, "type");
        this.balance = Objects.requireNonNull(balance, "balance");
        this.version = version;
        this.createdAt = createdAt;
    }

    public static Wallet newCustomerWallet(String customerId) {
        return new Wallet(UUID.randomUUID(), customerId, WalletType.CUSTOMER, Money.zero(), 0L, Instant.now());
    }

    public static Wallet fundingWallet(UUID walletId, int shard) {
        return new Wallet(walletId, String.format("%s%02d", FundingWallets.CUSTOMER_ID_PREFIX, shard),
                WalletType.SYSTEM_FUNDING, Money.zero(), 0L, Instant.now());
    }

    public Wallet credit(Money amount) {
        return withBalance(balance.add(amount.requirePositive()));
    }

    public Wallet debit(Money amount) {
        Money updated = balance.subtract(amount.requirePositive());
        if (type == WalletType.CUSTOMER && updated.isNegative()) {
            throw new BusinessRuleException(ErrorCode.INSUFFICIENT_FUNDS);
        }
        return withBalance(updated);
    }

    private Wallet withBalance(Money updated) {
        return new Wallet(walletId, customerId, type, updated, version, createdAt);
    }

    public UUID walletId() {
        return walletId;
    }

    public String customerId() {
        return customerId;
    }

    public String currency() {
        return balance.currency();
    }

    public WalletType type() {
        return type;
    }

    public Money balance() {
        return balance;
    }

    public long version() {
        return version;
    }

    public Instant createdAt() {
        return createdAt;
    }
}

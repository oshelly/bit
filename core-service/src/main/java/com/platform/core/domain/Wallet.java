package com.platform.core.domain;

import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.InvalidRequestException;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;

/** Immutable wallet snapshot. Customer wallets can never go negative; funding wallets may. */
public final class Wallet {

    /** Zone assigned to a wallet when none is requested. */
    public static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Jerusalem");

    private final UUID walletId;
    private final UUID userId;
    private final WalletType type;
    private final Money balance;
    private final long version;
    private final Instant createdAt;
    private final ZoneId timeZone;

    public Wallet(UUID walletId, UUID userId, WalletType type, Money balance, long version, Instant createdAt,
                  ZoneId timeZone) {
        this.walletId = Objects.requireNonNull(walletId, "walletId");
        this.type = Objects.requireNonNull(type, "type");
        this.userId = type == WalletType.CUSTOMER ? Objects.requireNonNull(userId, "userId") : userId;
        this.balance = Objects.requireNonNull(balance, "balance");
        this.version = version;
        this.createdAt = createdAt;
        this.timeZone = Objects.requireNonNull(timeZone, "timeZone");
    }

    public static Wallet newCustomerWallet(UUID userId) {
        return newCustomerWallet(userId, DEFAULT_ZONE);
    }

    public static Wallet newCustomerWallet(UUID userId, ZoneId timeZone) {
        return new Wallet(UUID.randomUUID(), userId, WalletType.CUSTOMER, Money.zero(), 0L, Instant.now(), timeZone);
    }

    public static Wallet fundingWallet(UUID walletId, int shard) {
        return new Wallet(walletId, null,
                WalletType.SYSTEM_FUNDING, Money.zero(), 0L, Instant.now(), DEFAULT_ZONE);
    }

    /**
     * Parses a client-supplied time zone: {@code null} means the default; anything else must be an exact IANA region
     * id known to the JVM. Offsets ({@code +02:00}), prefixed forms ({@code UTC+2}) and other case variants are rejected.
     */
    public static ZoneId parseTimeZone(String raw) {
        if (raw == null) {
            return DEFAULT_ZONE;
        }
        if (!ZoneId.getAvailableZoneIds().contains(raw)) {
            throw InvalidRequestException.unsupportedValue("timeZone", raw, "an IANA time zone id such as Asia/Jerusalem");
        }
        return ZoneId.of(raw);
    }

    public Wallet credit(Money amount) {
        return withBalance(balance.add(amount.requirePositive()));
    }

    public Wallet debit(Money amount) {
        Money updated = balance.subtract(amount.requirePositive());
        boolean isOverdrawnCustomer = type == WalletType.CUSTOMER && updated.isNegative();
        if (isOverdrawnCustomer) {
            throw new BusinessRuleException(ErrorCode.INSUFFICIENT_FUNDS);
        }
        return withBalance(updated);
    }

    private Wallet withBalance(Money updated) {
        return new Wallet(walletId, userId, type, updated, version, createdAt, timeZone);
    }

    public UUID walletId() {
        return walletId;
    }

    /** Owning user; {@code null} only for SYSTEM_FUNDING wallets. */
    public UUID userId() {
        return userId;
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

    /** Customer time zone (immutable). */
    public ZoneId timeZone() {
        return timeZone;
    }
}

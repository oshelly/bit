package com.platform.core.repository;

import com.platform.core.domain.Money;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.WalletType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

/** Mirrors table {@code wallet.wallets} (V2__wallets.sql). Rows are inserted natively; JPA is used to lock and update. */
@Entity
@Table(name = "wallets", schema = "wallet")
public class WalletEntity {

    @Id
    @Column(name = "wallet_id", nullable = false)
    private UUID walletId;

    @Column(name = "user_id", updatable = false)
    private UUID userId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "wallet_type", nullable = false, length = 20)
    private WalletType walletType;

    @Column(name = "balance", nullable = false, precision = 19, scale = 4)
    private BigDecimal balance;

    @Column(name = "time_zone", nullable = false, length = 64, updatable = false)
    private String timeZone;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected WalletEntity() {
    }

    public Wallet toDomain() {
        return new Wallet(walletId, userId, walletType, Money.of(balance, currency), version, createdAt,
                ZoneId.of(timeZone));
    }

    public void applyBalance(Wallet wallet) {
        this.balance = wallet.balance().amount();
    }

    @PreUpdate
    void touch() {
        this.updatedAt = Instant.now();
    }
}

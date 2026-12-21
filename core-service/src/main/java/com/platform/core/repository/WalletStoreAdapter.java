package com.platform.core.repository;

import com.platform.core.domain.Money;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.WalletType;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.WalletStore;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

@Repository
public class WalletStoreAdapter implements WalletStore {

    private final WalletJpaRepository wallets;
    private final JdbcTemplate jdbc;

    public WalletStoreAdapter(WalletJpaRepository wallets, JdbcTemplate jdbc) {
        this.wallets = wallets;
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfAbsent(Wallet wallet) {
        return jdbc.update(
                "INSERT INTO wallets (wallet_id, customer_id, currency, wallet_type, balance, time_zone) "
                        + "VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (customer_id, currency) DO NOTHING",
                wallet.walletId(), wallet.customerId(), wallet.currency(), wallet.type().name(),
                wallet.balance().amount(), wallet.timeZone().getId()) == 1;
    }

    @Override
    public Optional<Wallet> findByCustomerIdAndCurrency(String customerId, String currency) {
        return wallets.findByCustomerIdAndCurrency(customerId, currency).map(WalletEntity::toDomain);
    }

    @Override
    public Optional<Wallet> findById(UUID walletId) {
        return wallets.findById(walletId).map(WalletEntity::toDomain);
    }

    @Override
    public Optional<WalletType> findTypeById(UUID walletId) {
        return wallets.findTypeById(walletId);
    }

    @Override
    public Optional<Wallet> findByIdForUpdate(UUID walletId) {
        return wallets.findByIdForUpdate(walletId).map(WalletEntity::toDomain);
    }

    @Override
    public java.util.List<Wallet> findAllByIdForUpdate(java.util.List<UUID> walletIds) {
        return wallets.findAllByIdForUpdate(walletIds).stream().map(WalletEntity::toDomain).toList();
    }

    @Override
    public void saveBalance(Wallet lockedWallet) {
        WalletEntity entity = wallets.findByIdForUpdate(lockedWallet.walletId())
                .orElseThrow(ResourceNotFoundException::new);
        entity.applyBalance(lockedWallet);
        wallets.saveAndFlush(entity);
    }

    @Override
    public Money debitFundingWallet(UUID fundingWalletId, Money amount) {
        try {
            BigDecimal balance = jdbc.queryForObject(
                    "UPDATE wallets SET balance = balance - ?, version = version + 1, updated_at = NOW() "
                            + "WHERE wallet_id = ? AND wallet_type = 'SYSTEM_FUNDING' RETURNING balance",
                    BigDecimal.class, amount.amount(), fundingWalletId);
            return Money.ils(balance);
        } catch (EmptyResultDataAccessException e) {
            throw new ResourceNotFoundException(e);
        }
    }
}

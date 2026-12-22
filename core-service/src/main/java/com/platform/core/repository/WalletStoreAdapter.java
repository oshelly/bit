package com.platform.core.repository;

import com.platform.core.domain.Money;
import com.platform.core.domain.Wallet;
import com.platform.core.domain.WalletType;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.WalletStore;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class WalletStoreAdapter implements WalletStore {

    private static final int SINGLE_ROW = 1;

    private final WalletJpaRepository walletRepository;

    public WalletStoreAdapter(WalletJpaRepository walletRepository) {
        this.walletRepository = walletRepository;
    }

    @Override
    public boolean insertIfAbsent(Wallet wallet) {
        int insertedRows = walletRepository.insertIfAbsent(wallet.walletId(), wallet.userId(), wallet.currency(),
                wallet.type().name(), wallet.balance().amount(), wallet.timeZone().getId());
        return insertedRows == SINGLE_ROW;
    }

    @Override
    public Optional<Wallet> findByUserId(UUID userId) {
        return walletRepository.findByUserId(userId).map(WalletEntity::toDomain);
    }

    @Override
    public Optional<Wallet> findById(UUID walletId) {
        return walletRepository.findById(walletId).map(WalletEntity::toDomain);
    }

    @Override
    public Optional<WalletType> findTypeById(UUID walletId) {
        return walletRepository.findTypeById(walletId);
    }

    @Override
    public Optional<Wallet> findByIdForUpdate(UUID walletId) {
        return walletRepository.findByIdForUpdate(walletId).map(WalletEntity::toDomain);
    }

    @Override
    public List<Wallet> findAllByIdForUpdate(List<UUID> walletIds) {
        return walletRepository.findAllByIdForUpdate(walletIds).stream().map(WalletEntity::toDomain).toList();
    }

    @Override
    public void saveBalance(Wallet lockedWallet) {
        WalletEntity entity = walletRepository.findByIdForUpdate(lockedWallet.walletId())
                .orElseThrow(ResourceNotFoundException::new);
        entity.applyBalance(lockedWallet);
        walletRepository.saveAndFlush(entity);
    }

    @Override
    public Money debitFundingWallet(UUID fundingWalletId, Money amount) {
        OffsetDateTime debitedAt = OffsetDateTime.now(ZoneOffset.UTC);
        int debitedRows = walletRepository.debitFundingWallet(fundingWalletId, amount.amount(), debitedAt);
        if (debitedRows != SINGLE_ROW) {
            throw new ResourceNotFoundException();
        }
        BigDecimal balanceAfter = walletRepository.findBalanceById(fundingWalletId)
                .orElseThrow(ResourceNotFoundException::new);
        return Money.ils(balanceAfter);
    }
}

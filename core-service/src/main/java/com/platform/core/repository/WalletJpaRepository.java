package com.platform.core.repository;

import com.platform.core.domain.WalletType;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface WalletJpaRepository extends JpaRepository<WalletEntity, UUID> {

    Optional<WalletEntity> findByCustomerIdAndCurrency(String customerId, String currency);

    @Query("select w.walletType from WalletEntity w where w.walletId = :walletId")
    Optional<WalletType> findTypeById(@Param("walletId") UUID walletId);

    /** One statement, ascending {@code wallet_id}: rows are locked in that order, which prevents deadlocks. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from WalletEntity w where w.walletId in :walletIds order by w.walletId asc")
    java.util.List<WalletEntity> findAllByIdForUpdate(@Param("walletIds") java.util.Collection<UUID> walletIds);

    /** {@code SELECT ... FOR UPDATE} on the wallet row. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from WalletEntity w where w.walletId = :walletId")
    Optional<WalletEntity> findByIdForUpdate(@Param("walletId") UUID walletId);
}

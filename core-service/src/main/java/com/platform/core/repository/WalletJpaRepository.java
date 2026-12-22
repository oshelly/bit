package com.platform.core.repository;

import com.platform.core.domain.WalletType;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WalletJpaRepository extends JpaRepository<WalletEntity, UUID> {

    /** Native because JPA has no {@code ON CONFLICT}. @return 1 when inserted, 0 when the user already has a wallet */
    @Modifying
    @Query(nativeQuery = true, value = """
            INSERT INTO wallet.wallets (wallet_id, user_id, currency, wallet_type, balance, time_zone)
            VALUES (:walletId, :userId, :currency, :walletType, :balance, :timeZone)
            ON CONFLICT (user_id) DO NOTHING
            """)
    int insertIfAbsent(@Param("walletId") UUID walletId, @Param("userId") UUID userId,
                       @Param("currency") String currency, @Param("walletType") String walletType,
                       @Param("balance") BigDecimal balance, @Param("timeZone") String timeZone);

    Optional<WalletEntity> findByUserId(UUID userId);

    @Query("select w.walletType from WalletEntity w where w.walletId = :walletId")
    Optional<WalletType> findTypeById(@Param("walletId") UUID walletId);

    /** One statement, ascending {@code wallet_id}: rows are locked in that order, which prevents deadlocks. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from WalletEntity w where w.walletId in :walletIds order by w.walletId asc")
    List<WalletEntity> findAllByIdForUpdate(@Param("walletIds") Collection<UUID> walletIds);

    /** {@code SELECT ... FOR UPDATE} on the wallet row. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from WalletEntity w where w.walletId = :walletId")
    Optional<WalletEntity> findByIdForUpdate(@Param("walletId") UUID walletId);

    /**
     * Atomic decrement of a SYSTEM_FUNDING wallet; the update takes the row lock, so the balance read right after it in
     * the same transaction is the post-debit value. The funding wallet may go negative by design.
     *
     * @return 1 when a funding wallet was debited, 0 when no such funding wallet exists
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = """
            UPDATE wallet.wallets
            SET balance = balance - :amount, version = version + 1, updated_at = :updatedAt
            WHERE wallet_id = :walletId AND wallet_type = 'SYSTEM_FUNDING'
            """)
    int debitFundingWallet(@Param("walletId") UUID walletId, @Param("amount") BigDecimal amount,
                           @Param("updatedAt") OffsetDateTime updatedAt);

    @Query("select w.balance from WalletEntity w where w.walletId = :walletId")
    Optional<BigDecimal> findBalanceById(@Param("walletId") UUID walletId);
}

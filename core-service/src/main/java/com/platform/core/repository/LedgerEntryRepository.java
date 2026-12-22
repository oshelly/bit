package com.platform.core.repository;

import org.springframework.data.jdbc.repository.query.Modifying;
import org.springframework.data.jdbc.repository.query.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.UUID;

/** The only door to the append-only {@code wallet.ledger_entries}: there is deliberately no update or delete. */
public interface LedgerEntryRepository extends Repository<LedgerEntryRow, Long> {

    @Modifying
    @Query("""
            INSERT INTO wallet.ledger_entries (transaction_id, wallet_id, entry_type, amount, balance_after)
            VALUES (:transactionId, :walletId, :entryType, :amount, :balanceAfter)
            """)
    int append(@Param("transactionId") UUID transactionId, @Param("walletId") UUID walletId,
               @Param("entryType") String entryType, @Param("amount") BigDecimal amount,
               @Param("balanceAfter") BigDecimal balanceAfter);
}

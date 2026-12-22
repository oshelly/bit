package com.platform.core.repository;

import com.platform.core.domain.LedgerEntryDraft;
import com.platform.core.domain.Money;
import com.platform.core.domain.port.LedgerStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public class LedgerStoreAdapter implements LedgerStore {

    private final JdbcTemplate jdbc;

    public LedgerStoreAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void append(UUID transactionId, LedgerEntryDraft entry, Money balanceAfter) {
        jdbc.update(
                "INSERT INTO wallet.ledger_entries (transaction_id, wallet_id, entry_type, amount, balance_after) "
                        + "VALUES (?, ?, ?, ?, ?)",
                transactionId, entry.walletId(), entry.entryType().name(), entry.amount().amount(),
                balanceAfter.amount());
    }
}

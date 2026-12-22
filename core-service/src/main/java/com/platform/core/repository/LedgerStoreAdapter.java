package com.platform.core.repository;

import com.platform.core.domain.LedgerEntryDraft;
import com.platform.core.domain.Money;
import com.platform.core.domain.port.LedgerStore;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public class LedgerStoreAdapter implements LedgerStore {

    private final LedgerEntryRepository ledgerEntryRepository;

    public LedgerStoreAdapter(LedgerEntryRepository ledgerEntryRepository) {
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    @Override
    public void append(UUID transactionId, LedgerEntryDraft entry, Money balanceAfter) {
        ledgerEntryRepository.append(transactionId, entry.walletId(), entry.entryType().name(),
                entry.amount().amount(), balanceAfter.amount());
    }
}

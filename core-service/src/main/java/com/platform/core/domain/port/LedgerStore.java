package com.platform.core.domain.port;

import com.platform.core.domain.LedgerEntryDraft;
import com.platform.core.domain.Money;

import java.util.UUID;

public interface LedgerStore {

    void append(UUID transactionId, LedgerEntryDraft entry, Money balanceAfter);
}

package com.platform.core;

import com.platform.core.domain.SettlementPolicy;
import com.platform.core.domain.Transaction;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Test policy: accepts everything except the transactions or recipient wallets it was told to reject. */
public class RejectingSettlementPolicy implements SettlementPolicy {

    private final Set<UUID> rejectedTransactions = ConcurrentHashMap.newKeySet();
    private final Set<UUID> rejectedTargetWallets = ConcurrentHashMap.newKeySet();

    public void reject(UUID transactionId) {
        rejectedTransactions.add(transactionId);
    }

    public void rejectAllTransfersTo(UUID targetWalletId) {
        rejectedTargetWallets.add(targetWalletId);
    }

    @Override
    public boolean accepts(Transaction transaction) {
        return !rejectedTransactions.contains(transaction.transactionId())
                && !rejectedTargetWallets.contains(transaction.targetWalletId());
    }
}

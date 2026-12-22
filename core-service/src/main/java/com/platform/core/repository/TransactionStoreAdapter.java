package com.platform.core.repository;

import com.platform.core.domain.Money;
import com.platform.core.domain.Transaction;
import com.platform.core.domain.TransactionStatus;
import com.platform.core.domain.TransactionType;
import com.platform.core.domain.port.TransactionStore;
import org.springframework.stereotype.Repository;

import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/** Translates between the domain {@link Transaction} and its Spring Data row; contains no SQL. */
@Repository
public class TransactionStoreAdapter implements TransactionStore {

    private static final int SINGLE_ROW = 1;

    private final TransactionRepository transactionRepository;

    public TransactionStoreAdapter(TransactionRepository transactionRepository) {
        this.transactionRepository = transactionRepository;
    }

    @Override
    public boolean insertIfAbsent(Transaction transaction) {
        int insertedRows = transactionRepository.insertIfAbsent(transaction.transactionId(),
                transaction.type().name(), transaction.status().name(), transaction.initiatorWalletId(),
                transaction.sourceWalletId(), transaction.targetWalletId(), transaction.amount().amount(),
                transaction.amount().currency(), transaction.idempotencyKey(), transaction.requestHash(),
                transaction.createdAt().atOffset(ZoneOffset.UTC), transaction.reversesTransactionId());
        return insertedRows == SINGLE_ROW;
    }

    @Override
    public Optional<Transaction> findByIdempotencyKey(UUID initiatorWalletId, String idempotencyKey) {
        return transactionRepository.findByInitiatorWalletIdAndIdempotencyKey(initiatorWalletId, idempotencyKey)
                .map(TransactionStoreAdapter::toDomain);
    }

    @Override
    public Optional<Transaction> findById(UUID transactionId) {
        return transactionRepository.findById(transactionId).map(TransactionStoreAdapter::toDomain);
    }

    @Override
    public boolean markCompletedIfPending(UUID transactionId) {
        return transactionRepository.markCompletedIfPending(transactionId) == SINGLE_ROW;
    }

    @Override
    public boolean markFailedIfPending(UUID transactionId, String failureReason) {
        return transactionRepository.markFailedIfPending(transactionId, failureReason) == SINGLE_ROW;
    }

    private static Transaction toDomain(TransactionRow row) {
        return new Transaction(row.transactionId(), TransactionType.valueOf(row.transactionType()),
                TransactionStatus.valueOf(row.status()), row.initiatorWalletId(), row.sourceWalletId(),
                row.targetWalletId(), Money.of(row.amount(), row.currency().trim()), row.idempotencyKey(),
                row.requestHash().trim(), row.failureReason(), row.reversesTransactionId(),
                row.createdAt().toInstant());
    }
}

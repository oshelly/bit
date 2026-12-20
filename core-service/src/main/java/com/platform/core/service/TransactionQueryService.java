package com.platform.core.service;

import com.platform.core.domain.Transaction;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.TransactionStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class TransactionQueryService {

    private static final Logger LOGGER = LoggerFactory.getLogger(TransactionQueryService.class);

    private final TransactionStore transactions;

    public TransactionQueryService(TransactionStore transactions) {
        this.transactions = transactions;
    }

    public Transaction get(UUID transactionId) {
        Transaction transaction = transactions.findById(transactionId)
                .orElseThrow(() -> ResourceNotFoundException.transaction(transactionId));
        LOGGER.debug("Transaction lookup: transaction={} type={} status={}", transactionId, transaction.type(),
                transaction.status());
        return transaction;
    }
}

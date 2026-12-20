package com.platform.core.service;

import com.platform.core.domain.Transaction;
import com.platform.core.domain.exception.ResourceNotFoundException;
import com.platform.core.domain.port.TransactionStore;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class TransactionQueryService {

    private final TransactionStore transactions;

    public TransactionQueryService(TransactionStore transactions) {
        this.transactions = transactions;
    }

    public Transaction get(UUID transactionId) {
        return transactions.findById(transactionId).orElseThrow(() -> ResourceNotFoundException.transaction(transactionId));
    }
}

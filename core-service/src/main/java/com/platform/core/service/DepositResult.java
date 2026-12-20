package com.platform.core.service;

import com.platform.core.domain.Transaction;

public record DepositResult(Transaction transaction, boolean replayed) {
}

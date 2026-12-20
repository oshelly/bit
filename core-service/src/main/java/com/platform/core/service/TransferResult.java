package com.platform.core.service;

import com.platform.core.domain.Transaction;

public record TransferResult(Transaction transaction, boolean replayed) {
}

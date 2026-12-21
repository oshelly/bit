package com.platform.core.domain;

import com.platform.core.domain.exception.BusinessRuleException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.InvalidRequestException;

import java.util.UUID;

/** Validated P2P transfer request. */
public record TransferCommand(UUID sourceWalletId, UUID targetWalletId, Money amount) {

    public static TransferCommand of(UUID sourceWalletId, UUID targetWalletId, Money amount) {
        if (sourceWalletId == null) {
            throw InvalidRequestException.field("sourceWalletId", "must not be null");
        }
        if (targetWalletId == null) {
            throw InvalidRequestException.field("targetWalletId", "must not be null");
        }
        if (amount == null) {
            throw InvalidRequestException.field("amount", "must not be null");
        }
        amount.requirePositive();
        if (sourceWalletId.equals(targetWalletId)) {
            throw new BusinessRuleException(ErrorCode.SELF_TRANSFER_NOT_ALLOWED);
        }
        return new TransferCommand(sourceWalletId, targetWalletId, amount);
    }
}

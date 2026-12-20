package com.platform.core.domain.exception;

import java.util.UUID;

public final class ResourceNotFoundException extends PlatformException {

    public ResourceNotFoundException() {
        super(ErrorCode.RESOURCE_NOT_FOUND);
    }

    public ResourceNotFoundException(Throwable cause) {
        super(ErrorCode.RESOURCE_NOT_FOUND, cause);
    }

    private ResourceNotFoundException(String detail) {
        super(ErrorCode.RESOURCE_NOT_FOUND, detail);
    }

    /** Also used for a wallet that exists but must stay invisible (for example a system funding wallet). */
    public static ResourceNotFoundException wallet(UUID walletId) {
        return new ResourceNotFoundException("Wallet " + walletId + " was not found.");
    }

    public static ResourceNotFoundException transaction(UUID transactionId) {
        return new ResourceNotFoundException("Transaction " + transactionId + " was not found.");
    }
}

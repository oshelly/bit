package com.platform.identity.domain.exception;

public final class ConflictException extends PlatformException {

    public ConflictException() {
        super(ErrorCode.CONFLICT);
    }

    public ConflictException(Throwable cause) {
        super(ErrorCode.CONFLICT, cause);
    }

    /** Use for a specific conflict such as {@code IDEMPOTENCY_KEY_REUSED}. */
    public ConflictException(ErrorCode errorCode) {
        super(errorCode);
    }
}

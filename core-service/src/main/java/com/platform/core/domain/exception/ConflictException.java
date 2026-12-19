package com.platform.core.domain.exception;

public final class ConflictException extends PlatformException {

    public ConflictException() {
        super(ErrorCode.CONFLICT);
    }

    public ConflictException(Throwable cause) {
        super(ErrorCode.CONFLICT, cause);
    }
}

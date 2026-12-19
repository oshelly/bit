package com.platform.core.domain.exception;

import java.util.Objects;

public abstract class PlatformException extends RuntimeException {

    private final ErrorCode errorCode;

    protected PlatformException(ErrorCode errorCode) {
        this(errorCode, null);
    }

    protected PlatformException(ErrorCode errorCode, Throwable cause) {
        super(Objects.requireNonNull(errorCode, "errorCode").safeMessage(), cause);
        this.errorCode = errorCode;
    }

    public final ErrorCode errorCode() {
        return errorCode;
    }
}

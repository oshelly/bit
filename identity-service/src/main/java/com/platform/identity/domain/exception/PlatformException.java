package com.platform.identity.domain.exception;

import java.util.Objects;

public abstract class PlatformException extends RuntimeException {

    private final ErrorCode errorCode;
    private final String detail;

    protected PlatformException(ErrorCode errorCode) {
        this(errorCode, (Throwable) null);
    }

    protected PlatformException(ErrorCode errorCode, Throwable cause) {
        super(Objects.requireNonNull(errorCode, "errorCode").safeMessage(), cause);
        this.errorCode = errorCode;
        this.detail = errorCode.safeMessage();
    }

    /** {@code detail} must be built only from fixed templates and resource identifiers, never from raw exception text. */
    protected PlatformException(ErrorCode errorCode, String detail) {
        super(Objects.requireNonNull(errorCode, "errorCode").safeMessage());
        this.errorCode = errorCode;
        this.detail = Objects.requireNonNull(detail, "detail");
    }

    public final ErrorCode errorCode() {
        return errorCode;
    }

    /** Client-safe explanation: the code's generic message unless the thrower supplied a specific one. */
    public String detail() {
        return detail;
    }

    /** What the WARN log prints. Equals {@link #detail()} unless the detail carries personal data that logs must mask. */
    public String logDetail() {
        return detail();
    }
}

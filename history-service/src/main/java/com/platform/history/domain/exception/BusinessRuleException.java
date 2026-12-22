package com.platform.history.domain.exception;

public final class BusinessRuleException extends PlatformException {

    public BusinessRuleException() {
        super(ErrorCode.BUSINESS_RULE_VIOLATION);
    }

    public BusinessRuleException(Throwable cause) {
        super(ErrorCode.BUSINESS_RULE_VIOLATION, cause);
    }

    /** Use for a specific business error such as {@code INSUFFICIENT_FUNDS} or {@code SELF_TRANSFER_NOT_ALLOWED}. */
    public BusinessRuleException(ErrorCode errorCode) {
        super(errorCode);
    }

    /** {@code detail} must be built only from fixed templates and validated values (see {@link PlatformException}). */
    public BusinessRuleException(ErrorCode errorCode, String detail) {
        super(errorCode, detail);
    }
}

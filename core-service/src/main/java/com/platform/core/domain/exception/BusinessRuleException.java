package com.platform.core.domain.exception;

public final class BusinessRuleException extends PlatformException {

    public BusinessRuleException() {
        super(ErrorCode.BUSINESS_RULE_VIOLATION);
    }

    public BusinessRuleException(Throwable cause) {
        super(ErrorCode.BUSINESS_RULE_VIOLATION, cause);
    }

    /** Use for a specific business error such as {@code INSUFFICIENT_FUNDS} or {@code DAILY_LIMIT_EXCEEDED}. */
    public BusinessRuleException(ErrorCode errorCode) {
        super(errorCode);
    }
}

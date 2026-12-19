package com.platform.core.domain.exception;

public final class BusinessRuleException extends PlatformException {

    public BusinessRuleException() {
        super(ErrorCode.BUSINESS_RULE_VIOLATION);
    }

    public BusinessRuleException(Throwable cause) {
        super(ErrorCode.BUSINESS_RULE_VIOLATION, cause);
    }
}

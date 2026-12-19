package com.platform.core.domain.exception;

public enum ErrorCode {
    INVALID_REQUEST("Request contains invalid values."),
    VALIDATION_FAILED("Request validation failed."),
    BUSINESS_RULE_VIOLATION("The request violates a business rule."),
    RESOURCE_NOT_FOUND("The requested resource was not found."),
    CONFLICT("The request conflicts with the current state."),
    EXTERNAL_DEPENDENCY_FAILURE("A required external service failed to process the request."),
    EXTERNAL_DEPENDENCY_UNAVAILABLE("A required external service is temporarily unavailable."),
    INTERNAL_ERROR("An unexpected error occurred.");

    private final String safeMessage;

    ErrorCode(String safeMessage) {
        this.safeMessage = safeMessage;
    }

    public String safeMessage() {
        return safeMessage;
    }
}

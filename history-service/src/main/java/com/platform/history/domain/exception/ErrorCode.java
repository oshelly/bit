package com.platform.history.domain.exception;

public enum ErrorCode {
    INVALID_REQUEST("Request contains invalid values."),
    VALIDATION_FAILED("Request validation failed."),
    IDEMPOTENCY_KEY_REQUIRED("Idempotency-Key header is required."),
    BUSINESS_RULE_VIOLATION("The request violates a business rule."),
    INSUFFICIENT_FUNDS("Insufficient funds for this operation."),
    SELF_TRANSFER_NOT_ALLOWED("You cannot transfer money to yourself."),
    INVALID_STATE_TRANSITION("The request is not in a state that allows this operation."),
    CURRENCY_MISMATCH("Source and target wallets must use the same currency."),
    RESOURCE_NOT_FOUND("The requested resource was not found."),
    CONFLICT("The request conflicts with the current state."),
    IDEMPOTENCY_KEY_REUSED("Idempotency-Key was already used with a different request."),
    EXTERNAL_DEPENDENCY_FAILURE("A required external service failed to process the request."),
    EXTERNAL_DEPENDENCY_UNAVAILABLE("A required external service is temporarily unavailable."),
    AUTHENTICATION_FAILED("Authentication failed."),
    ACCESS_DENIED("Access to this resource is denied."),
    PHONE_ALREADY_REGISTERED("This phone number is already registered."),
    INTERNAL_ERROR("An unexpected error occurred.");

    private final String safeMessage;

    ErrorCode(String safeMessage) {
        this.safeMessage = safeMessage;
    }

    public String safeMessage() {
        return safeMessage;
    }
}

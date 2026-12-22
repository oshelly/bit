package com.platform.identity.domain.exception;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Malformed or out-of-range input (HTTP 400). Domain code throws this instead of IllegalArgumentException.
 *
 * <p>It may carry a developer-authored {@link #detail()} and a field map {@link #errors()} that name the offending
 * field, header or parameter. Both are built only from fixed templates plus sanitized names and values, never from
 * a raw exception message, class name or SQL, so they are safe to return to the client and to log.
 */
public final class InvalidRequestException extends PlatformException {

    private static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    private static final int MAX_ECHOED_LENGTH = 20;

    private final String detail;
    private final Map<String, String> errors;

    public InvalidRequestException() {
        this(ErrorCode.INVALID_REQUEST, null, Map.of());
    }

    public InvalidRequestException(ErrorCode errorCode) {
        this(errorCode, null, Map.of());
    }

    private InvalidRequestException(ErrorCode errorCode, String detail, Map<String, String> errors) {
        super(errorCode);
        this.detail = detail;
        this.errors = Collections.unmodifiableMap(new LinkedHashMap<>(errors));
    }

    /** Client-facing message: the specific detail when present, otherwise the error code's safe message. */
    public String detail() {
        return detail == null ? errorCode().safeMessage() : detail;
    }

    /** Offending field, header or parameter name mapped to a short reason. Empty when nothing specific is known. */
    public Map<String, String> errors() {
        return errors;
    }

    /** {@code field: message}. */
    public static InvalidRequestException field(String field, String message) {
        String name = sanitize(field);
        return new InvalidRequestException(ErrorCode.INVALID_REQUEST, name + ": " + message, Map.of(name, message));
    }

    /** {@code field: unsupported value 'X' (expected Y)}; the client value is sanitized and truncated. */
    public static InvalidRequestException unsupportedValue(String field, String rawValue, String expected) {
        return field(field, "unsupported value '" + sanitize(rawValue) + "' (expected " + expected + ")");
    }

    /** {@code field: invalid value, expected UUID}; the raw client value is never echoed. */
    public static InvalidRequestException invalidType(String field, String expectedType) {
        return field(field, expectedType == null ? "invalid value" : "invalid value, expected " + expectedType);
    }

    public static InvalidRequestException missingHeader(String headerName) {
        String name = sanitize(headerName);
        ErrorCode code = IDEMPOTENCY_KEY_HEADER.equalsIgnoreCase(name)
                ? ErrorCode.IDEMPOTENCY_KEY_REQUIRED : ErrorCode.INVALID_REQUEST;
        return new InvalidRequestException(code, "Missing required header: " + name,
                Map.of(name, "required header is missing"));
    }

    public static InvalidRequestException missingParameter(String parameterName) {
        String name = sanitize(parameterName);
        return new InvalidRequestException(ErrorCode.INVALID_REQUEST, "Missing required parameter: " + name,
                Map.of(name, "required parameter is missing"));
    }

    /** Bean validation failure: {@code field: reason; field2: reason2}, sorted by field name. */
    public static InvalidRequestException validationFailed(Map<String, String> fieldErrors) {
        StringBuilder detail = new StringBuilder();
        fieldErrors.forEach((field, message) -> {
            if (!detail.isEmpty()) {
                detail.append("; ");
            }
            detail.append(field).append(": ").append(message);
        });
        return new InvalidRequestException(ErrorCode.VALIDATION_FAILED, detail.toString(), fieldErrors);
    }

    public static InvalidRequestException malformedBody() {
        return new InvalidRequestException(ErrorCode.INVALID_REQUEST, "Malformed request body: invalid JSON", Map.of());
    }

    public static InvalidRequestException unreadableBody() {
        return new InvalidRequestException(ErrorCode.INVALID_REQUEST, "Request body is missing or unreadable", Map.of());
    }

    /** Keeps letters, digits, space and {@code . _ - [ ]}; everything else becomes {@code ?}; at most 20 characters. */
    static String sanitize(String raw) {
        if (raw == null) {
            return "null";
        }
        StringBuilder safe = new StringBuilder();
        int echoedLength = Math.min(raw.length(), MAX_ECHOED_LENGTH);
        for (int index = 0; index < echoedLength; index++) {
            char character = raw.charAt(index);
            boolean isLetterOrDigit = (character >= 'a' && character <= 'z') || (character >= 'A' && character <= 'Z')
                    || (character >= '0' && character <= '9');
            boolean isAllowedSymbol = character == ' ' || character == '.' || character == '_' || character == '-'
                    || character == '[' || character == ']';
            boolean allowed = isLetterOrDigit || isAllowedSymbol;
            safe.append(allowed ? character : '?');
        }
        return safe.toString();
    }
}

package com.platform.core.api.advice;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.platform.core.domain.exception.ErrorCode;
import com.platform.core.domain.exception.InvalidRequestException;
import com.platform.core.domain.exception.PlatformException;
import com.platform.observability.LogContext;
import jakarta.persistence.OptimisticLockException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.math.BigDecimal;
import java.time.temporal.Temporal;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Central mapping of failures to RFC-7807 problems.
 *
 * <p>Every 4xx is logged at WARN as {@code API error [CODE]: detail} (no stack trace; the {@code tid} comes from the MDC).
 * A 400 is answered with a specific, developer-friendly {@code detail} naming the offending field, header or parameter,
 * plus an {@code errors} map (name to reason).
 * Details are built only from fixed templates and sanitized names: never from raw exception messages, stack traces,
 * class names, SQL, or echoed request payloads.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> handleIllegalArgument(IllegalArgumentException exception) {
        // The message of a raw IllegalArgumentException is never exposed or logged: it may carry internals.
        return badRequest(new InvalidRequestException());
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ProblemDetail> handleNoHandler(NoResourceFoundException exception) {
        return problem(HttpStatus.NOT_FOUND, "Not Found", ErrorCode.RESOURCE_NOT_FOUND);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ProblemDetail> handleTypeMismatch(MethodArgumentTypeMismatchException exception) {
        return badRequest(InvalidRequestException.invalidType(exception.getName(), friendlyType(exception.getRequiredType())));
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ProblemDetail> handleMissingHeader(MissingRequestHeaderException exception) {
        return badRequest(InvalidRequestException.missingHeader(exception.getHeaderName()));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ProblemDetail> handleMissingParameter(MissingServletRequestParameterException exception) {
        return badRequest(InvalidRequestException.missingParameter(exception.getParameterName()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ProblemDetail> handleUnreadableBody(HttpMessageNotReadableException exception) {
        Throwable cause = exception.getCause();
        boolean isTypeMismatchAtKnownPath = cause instanceof MismatchedInputException mismatch && !mismatch.getPath().isEmpty();
        if (isTypeMismatchAtKnownPath) {
            MismatchedInputException mismatch = (MismatchedInputException) cause;
            // Names the field and the expected type; the offending raw value is deliberately not echoed.
            return badRequest(InvalidRequestException.invalidType(pathOf(mismatch), friendlyType(mismatch.getTargetType())));
        }
        if (cause instanceof JsonProcessingException) {
            return badRequest(InvalidRequestException.malformedBody());
        }
        return badRequest(InvalidRequestException.unreadableBody());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ProblemDetail> handleValidation(MethodArgumentNotValidException exception) {
        Map<String, String> errors = new TreeMap<>();
        for (FieldError error : exception.getBindingResult().getFieldErrors()) {
            errors.merge(error.getField(), constraintMessage(error), (first, second) -> first + "; " + second);
        }
        for (ObjectError error : exception.getBindingResult().getGlobalErrors()) {
            errors.merge("request", constraintMessage(error), (first, second) -> first + "; " + second);
        }
        return badRequest(InvalidRequestException.validationFailed(errors));
    }

    @ExceptionHandler({
            OptimisticLockException.class,
            ObjectOptimisticLockingFailureException.class,
            DataIntegrityViolationException.class
    })
    public ResponseEntity<ProblemDetail> handleConflict(Exception exception) {
        return problem(
                HttpStatus.CONFLICT,
                "Conflict",
                ErrorCode.CONFLICT
        );
    }

    @ExceptionHandler(PlatformException.class)
    public ResponseEntity<ProblemDetail> handlePlatformException(PlatformException exception) {
        ErrorCode errorCode = exception.errorCode();
        HttpStatus status = statusFor(errorCode);
        if (exception instanceof InvalidRequestException invalid) {
            return badRequest(invalid);
        }
        if (status == HttpStatus.BAD_REQUEST) {
            return badRequest(errorCode, errorCode.safeMessage(), Map.of());
        }
        return problem(status, status.getReasonPhrase(), errorCode, exception.detail(), exception.logDetail());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception exception) {
        LOGGER.error("Unhandled API exception", exception);
        return problem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "Internal server error",
                ErrorCode.INTERNAL_ERROR
        );
    }

    private ResponseEntity<ProblemDetail> badRequest(InvalidRequestException exception) {
        return badRequest(exception.errorCode(), exception.detail(), exception.errors());
    }

    private ResponseEntity<ProblemDetail> badRequest(ErrorCode errorCode, String detail, Map<String, String> errors) {
        logClientError(errorCode, detail);
        String title = errorCode == ErrorCode.VALIDATION_FAILED ? "Validation failed" : "Bad Request";
        ProblemDetail problem = createProblem(HttpStatus.BAD_REQUEST, title, errorCode, detail);
        if (!errors.isEmpty()) {
            problem.setProperty("errors", errors);
        }
        return ResponseEntity.badRequest().body(problem);
    }

    /**
     * Fixed English messages keyed by the constraint code. The framework's default message is locale dependent and
     * may embed internals, so it is never used.
     */
    private static String constraintMessage(ObjectError error) {
        String code = error.getCode() == null ? "" : error.getCode();
        return switch (code) {
            case "NotBlank" -> "must not be blank";
            case "NotNull" -> "must not be null";
            case "NotEmpty" -> "must not be empty";
            case "Size" -> sizeMessage(error.getArguments());
            case "Positive" -> "must be greater than 0";
            case "PositiveOrZero" -> "must not be negative";
            default -> "is invalid";
        };
    }

    private static String sizeMessage(Object[] arguments) {
        // Bean validation passes [field, max, min].
        boolean hasMaxAndMin = arguments != null && arguments.length >= 3 && arguments[1] instanceof Integer max
                && arguments[2] instanceof Integer min;
        if (hasMaxAndMin) {
            int max = (Integer) arguments[1];
            int min = (Integer) arguments[2];
            return min == 0 ? "size must be at most " + max : "size must be between " + min + " and " + max;
        }
        return "has an invalid size";
    }

    private static String pathOf(MismatchedInputException exception) {
        StringJoiner path = new StringJoiner(".");
        for (var reference : exception.getPath()) {
            path.add(reference.getFieldName() != null ? reference.getFieldName() : "[" + reference.getIndex() + "]");
        }
        return path.toString();
    }

    /** Short, fixed description of the expected type; {@code null} when no friendly name exists. */
    private static String friendlyType(Class<?> type) {
        if (type == null) {
            return null;
        }
        if (UUID.class.equals(type)) {
            return "UUID";
        }
        if (BigDecimal.class.equals(type)) {
            return "decimal number";
        }
        boolean isNumericType = Number.class.isAssignableFrom(type) || type.isPrimitive() && !boolean.class.equals(type);
        if (isNumericType) {
            return "number";
        }
        boolean isBooleanType = Boolean.class.equals(type) || boolean.class.equals(type);
        if (isBooleanType) {
            return "boolean";
        }
        if (Temporal.class.isAssignableFrom(type)) {
            return "ISO-8601 date-time";
        }
        return null;
    }

    private HttpStatus statusFor(ErrorCode errorCode) {
        return switch (errorCode) {
            case INVALID_REQUEST, VALIDATION_FAILED, IDEMPOTENCY_KEY_REQUIRED -> HttpStatus.BAD_REQUEST;
            case BUSINESS_RULE_VIOLATION, INSUFFICIENT_FUNDS, SELF_TRANSFER_NOT_ALLOWED, CURRENCY_MISMATCH,
                 INVALID_STATE_TRANSITION ->
                    HttpStatus.UNPROCESSABLE_ENTITY;
            case AUTHENTICATION_FAILED -> HttpStatus.UNAUTHORIZED;
            case ACCESS_DENIED -> HttpStatus.FORBIDDEN;
            case RESOURCE_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT, IDEMPOTENCY_KEY_REUSED, PHONE_ALREADY_REGISTERED -> HttpStatus.CONFLICT;
            case EXTERNAL_DEPENDENCY_FAILURE -> HttpStatus.BAD_GATEWAY;
            case EXTERNAL_DEPENDENCY_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case INTERNAL_ERROR -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }

    /** Every 4xx is visible in the console and JSON logs with its {@code tid} (from the MDC), without a stack trace. */
    private static void logClientError(ErrorCode errorCode, String detail) {
        LOGGER.warn("API error [{}]: {}", errorCode, detail);
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String title, ErrorCode errorCode, String detail) {
        return problem(status, title, errorCode, detail, detail);
    }

    /** {@code logDetail} replaces {@code detail} in the log line when the detail carries personal data. */
    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String title, ErrorCode errorCode, String detail,
                                                  String logDetail) {
        if (status.is4xxClientError()) {
            logClientError(errorCode, logDetail);
        }
        return ResponseEntity.status(status).body(createProblem(status, title, errorCode, detail));
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String title, ErrorCode errorCode) {
        return problem(status, title, errorCode, errorCode.safeMessage());
    }

    private ProblemDetail createProblem(HttpStatus status, String title, ErrorCode errorCode, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(title);
        problem.setProperty("tid", LogContext.getTid());
        problem.setProperty("errorCode", errorCode.name());
        return problem;
    }
}

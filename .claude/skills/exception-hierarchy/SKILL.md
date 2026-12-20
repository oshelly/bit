---
name: exception-hierarchy
description: Enforces safe domain and application exceptions with centralized RFC-7807 API mapping, and specific, safe, always-logged 400 Bad Request diagnostics.
---

# Exception Hierarchy

Apply these rules whenever adding or changing domain, application, or API error handling.

## 1. Domain Exception Model
- Use one unchecked root, `PlatformException`, in `com.platform.core.domain.exception`.
- `PlatformException` carries a closed-set `ErrorCode` and exposes only its code's safe message.
- Keep the exception hierarchy independent of Spring, HTTP, persistence, and web concerns.
- Group domain errors under `InvalidRequestException` (400), `BusinessRuleException` (422), `ResourceNotFoundException` (404), `ConflictException` (409), and `ExternalDependencyException` (502 or 503).
- Represent external dependency unavailability separately from gateway failures so the API mapping remains deterministic.
- Never include raw provider responses, credentials, personal data, or cause messages in a client-facing message. Causes may be retained for internal diagnostics.

## 2. Throwing Rules
- Domain and service code must not throw raw `RuntimeException` or `IllegalArgumentException`.
- All domain and application errors must extend `PlatformException` through an appropriate family.
- Translate lower-level failures at the boundary that understands them; preserve the cause without exposing its message.
- Do not add Spring, HTTP, or persistence dependencies to `com.platform.core.domain.exception`.
- Input errors must name the offending field, header, or parameter. Throw `InvalidRequestException` through its factories (`field`, `unsupportedValue`, `invalidType`, `missingHeader`, `missingParameter`, `validationFailed`) instead of the bare constructor whenever a specific input is at fault.

## 3. API Mapping
- Map exceptions centrally in `GlobalExceptionHandler` to RFC-7807 `ProblemDetail`.
- Every problem response includes the finite `errorCode` and the current `tid` from `LogContext`.
- Map the exception families to their documented HTTP statuses; never infer a response from raw exception text.
- For statuses other than 400, `detail` is the `ErrorCode` safe message, except `ResourceNotFoundException`, which names the missing resource and its id through its factories (`wallet(id)` ---> `Wallet <id> was not found.`, `transaction(id)`). Ids are allowed in this detail; names, amounts and request bodies are not. Keep unexpected failure details sanitized and log the exception through the repository's structured logging conventions.

## 4. 400 Bad Request Diagnostics (Permanent Standard)
Every 400, whatever its source (domain `InvalidRequestException`, bean validation, malformed JSON, wrong type, missing header or parameter, raw `IllegalArgumentException`), goes through one code path in `GlobalExceptionHandler` that does both of the following.

1. **Log at `WARN`, always:** `LOGGER.warn("API error [{}]: {}", errorCode, detail)`, for EVERY 4xx (400, 404, 409, 422), not only 400. The line carries the `tid` through the MDC and must be visible in the console and JSON logs. Do not log the stack trace or the request body. 5xx are logged at `ERROR` by their own path.
2. **Return a specific `detail` and an `errors` map:**
   - `detail` names the field, header, or parameter and why it failed, for example `currency: unsupported value 'NIS' (expected ILS)`, `Missing required header: Idempotency-Key`, `amount: must have at most 4 decimal places`, or `id: invalid value, expected UUID`. Several failures are joined with `; ` in alphabetical field order.
   - `errors` is a map from the offending field, header, or parameter name to a short reason (for example `{"Idempotency-Key": "required header is missing"}`). Omit it only when nothing specific is known.
   - `errorCode` stays the finite code (`INVALID_REQUEST`, `VALIDATION_FAILED`, `IDEMPOTENCY_KEY_REQUIRED`).

Safety rules for the message:
- Build messages only from fixed English templates plus sanitized names. Never use `Exception.getMessage()`, a cause message, a class or package name, SQL, a stack trace, or a framework default message (these can leak internals and are locale dependent). Map constraint codes (`NotBlank`, `NotNull`, `Size`, ...) to fixed templates.
- Echo a client-supplied value only when it is a small closed-vocabulary field such as a currency code, and only after sanitizing (letters, digits, space, `. _ - [ ]` only, everything else becomes `?`) and truncating to 20 characters. Never echo values from request bodies, identifiers, names, or other personal data; for a wrong type or format name the expected type instead (`expected UUID`).
- A raw `IllegalArgumentException` always yields the generic safe message, never its own text.

## 5. Verification
- Add tests for each exception family's status, code, correlation ID, and safe detail.
- For every new 400 source, assert the exact `detail` and the `errors` map, assert that no class name, SQL, or raw client value appears in the body, and assert the single `WARN` log line (message and `TID`) with a log appender.
- Add an ArchUnit guard preventing domain and service packages from depending on raw `RuntimeException` or `IllegalArgumentException`; exempt only the `PlatformException` root from the direct `RuntimeException` superclass check.
- Do not use error codes, transaction IDs, or exception messages as unbounded metric tags.

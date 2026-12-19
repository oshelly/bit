---
name: exception-hierarchy
description: Enforces safe domain and application exceptions with centralized RFC-7807 API mapping.
---

# Exception Hierarchy

Apply these rules whenever adding or changing domain, application, or API error handling.

## 1. Domain Exception Model
- Use one unchecked root, `PlatformException`, in `com.platform.core.domain.exception`.
- `PlatformException` carries a closed-set `ErrorCode` and exposes only its code's safe message.
- Keep the exception hierarchy independent of Spring, HTTP, persistence, and web concerns.
- Group domain errors under `BusinessRuleException` (422), `ResourceNotFoundException` (404), `ConflictException` (409), and `ExternalDependencyException` (502 or 503).
- Represent external dependency unavailability separately from gateway failures so the API mapping remains deterministic.
- Never include raw provider responses, credentials, personal data, or cause messages in a client-facing message. Causes may be retained for internal diagnostics.

## 2. Throwing Rules
- Domain and service code must not throw raw `RuntimeException` or `IllegalArgumentException`.
- All domain and application errors must extend `PlatformException` through an appropriate family.
- Translate lower-level failures at the boundary that understands them; preserve the cause without exposing its message.
- Do not add Spring, HTTP, or persistence dependencies to `com.platform.core.domain.exception`.

## 3. API Mapping
- Map exceptions centrally in `GlobalExceptionHandler` to RFC-7807 `ProblemDetail`.
- Every problem response includes the finite `errorCode` and the current `tid` from `LogContext`.
- Map the exception families to their documented HTTP statuses; never infer a response from raw exception text.
- Return only the `ErrorCode` safe message as `detail`. Keep unexpected failure details sanitized and log the exception through the repository's structured logging conventions.
- Preserve validation field information only when it is safe for clients.

## 4. Verification
- Add tests for each exception family's status, code, correlation ID, and safe detail.
- Add an ArchUnit guard preventing domain and service packages from depending on raw `RuntimeException` or `IllegalArgumentException`; exempt only the `PlatformException` root from the direct `RuntimeException` superclass check.
- Do not use error codes, transaction IDs, or exception messages as unbounded metric tags.

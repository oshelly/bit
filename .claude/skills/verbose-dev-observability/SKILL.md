---
name: verbose-dev-observability
description: Mandatory verbose local-development diagnostics - DEBUG/TRACE logging defaults in application.yml, the HttpDebugLoggingFilter, and step-by-step log.debug checkpoints in services and consumers - so any failure can be traced from the console alone.
---

# Verbose Development Observability

Goal: a developer who runs the service locally must be able to see what happened to any request (what came in, which queries ran with which parameters, which decisions were taken, what went out) from the console, with `TID` and `SID` on every line. This complements `observability-mdc/SKILL.md` (correlation and tags) and `exception-hierarchy/SKILL.md` (4xx `WARN` lines and specific `detail` messages).

## 1. Verbose Logging Defaults (`application.yml`)
`core-service/src/main/resources/application.yml` must keep this block, with production overriding the levels through environment variables:

```yaml
logging:
  level:
    com.platform.core: ${LOG_LEVEL_CORE:DEBUG}
    org.hibernate.SQL: ${LOG_LEVEL_SQL:DEBUG}
    org.hibernate.orm.jdbc.bind: ${LOG_LEVEL_SQL_BIND:TRACE}
    org.springframework.jdbc.core.JdbcTemplate: ${LOG_LEVEL_SQL:DEBUG}
    org.springframework.jdbc.core.StatementCreatorUtils: ${LOG_LEVEL_SQL_BIND:TRACE}
```

- JPA statements and their bound parameters come from `org.hibernate.SQL` and `org.hibernate.orm.jdbc.bind`; native `JdbcTemplate` statements and their parameters come from `JdbcTemplate` and `StatementCreatorUtils`.
- Integration tests turn the SQL and bind loggers down to `INFO` (`AbstractIntegrationTest`) to keep the build output readable. `com.platform.core` stays at `DEBUG` in tests.
- Production and shared environments must set `LOG_LEVEL_CORE=INFO`, `LOG_LEVEL_SQL=INFO`, and `LOG_LEVEL_SQL_BIND=INFO`. Bound parameters and request bodies can contain customer data.

## 2. `HttpDebugLoggingFilter` (package `com.platform.core.api`)
A lightweight `OncePerRequestFilter` that runs right after `CorrelationFilter` (so the MDC already holds `TID` and `SID`):
- Active only when its logger (`com.platform.core`) is enabled at `DEBUG`; otherwise it skips the request and costs one level check.
- Logs one `DEBUG` line for the incoming request: HTTP method, URI with query string, `Idempotency-Key`, and request body.
- Logs one `DEBUG` line for the outgoing response: status, duration in milliseconds, and response body. If the chain throws, it logs a `failed` line and rethrows.
- The body must reach the controller and the client unchanged (request body is cached once; response is copied back in `finally`).
- Truncates logged bodies at 2,000 characters (`... (truncated, N chars)`), skips `/actuator`, `/v3/api-docs`, and `/swagger-ui`.
- Covered by `HttpDebugLoggingFilterTest` (logging, MDC, pass-through, debug-off, skipped paths, truncation, failing chain).

## 3. Step-by-Step `log.debug` Checkpoints
Every core service, consumer, and relay logs the path it takes, so the decisions are visible even when no exception occurs:
- **Inputs** at the start of the use case (wallet ids, amounts, event ids, partition and offset).
- **Query outcomes**: found or not found, status and type of what was loaded, replay or duplicate detection and its verdict.
- **Gate and policy decisions**: ingress limit gate passed, limit committed, settlement policy accepted or rejected, reversal allowed or blocked and why (balances compared).
- **State transitions**: transaction inserted as `PENDING`, balances before and after, ledger and outbox rows appended, status moved to `COMPLETED` or `FAILED`.
- Use the existing `LogContext` tags (`flow`, `step`, `account_id`, ...) and parameterized messages (`LOGGER.debug("... {}", value)`); never string concatenation of expensive values. Polling loops (such as the outbox sweeper at 100 ms) log only when something happened.
- **Never log**: secrets, tokens, credentials, passwords, full card numbers, or personal data beyond the identifiers already allowed by `observability-mdc/SKILL.md`. Amounts and wallet or transaction ids are allowed.
- `INFO` stays reserved for business milestones (committed, replayed, acknowledged), `WARN` for 4xx and recoverable anomalies, `ERROR` for failures that need attention.

## 3a. Zero Empty-Poll Log Spam
Background schedulers (outbox sweeper, any `@Scheduled` poller) must be completely silent while idle:
- **SQL**: `SchedulerSqlLogSuppressionFilter` (a Logback `TurboFilter` registered in `logback-spring.xml`) denies `org.hibernate.SQL`, `org.hibernate.orm.jdbc.*`, and `org.springframework.jdbc.core.*` events below `WARN` on threads named `scheduling-*`. HTTP request threads keep full SQL `DEBUG`/`TRACE`. Do not move polling work to a differently named thread pool without a `scheduling-` prefix.
- **Application logs**: emit `log.debug`/`log.info` only when work was found (for example `claimedEvents > 0`). An empty poll cycle produces zero log lines; `WARN`/`ERROR` for real failures are always allowed.
- Covered by `SchedulerSqlLogSuppressionFilterTest`. Any new polling loop must follow this rule.

## 4. Verification
- A new service, consumer, or relay is not done until its use case has `DEBUG` checkpoints for inputs, outcomes, decisions, and transitions.
- `mvn test` must stay green; the verbose defaults must not change any behavior.

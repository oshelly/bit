---
name: observability-mdc
description: Mandatory structured logging, MDC correlation (TID/SID), dynamic functional/customer tags, and async context propagation standards.
---

# Observability & Structured MDC Logging Standards

Use `com.platform.observability.LogContext` for all diagnostic logging across HTTP, service, persistence, and Kafka layers. Never manipulate `org.slf4j.MDC` directly in business code.

## 1. Core Correlation Identifiers
- **`TID` (Transaction ID):** End-to-end business transaction identifier spanning synchronous HTTP calls and asynchronous Kafka events. Propagated via HTTP header `X-TID` and Kafka header `TID`.
- **`SID` (Session / Span ID):** Execution hop or session identifier. Propagated via HTTP header `X-SID` and Kafka header `SID`.
- `CorrelationFilter` (HTTP) and `KafkaContextInterceptor` (Kafka) automatically initialize `TID`/`SID` on entry and clear MDC on exit.

## 2. Dynamic Functional & Customer Tags
Attach business dimensions to MDC using `LogContext.withTag` or `LogContext.withTags` inside a `try-with-resources` block so tags are deterministically restored/removed upon scope exit:
- **Standard Tag Keys (use consistent `snake_case`):**
  - `customer_id`: Account holder / user identifier (never log raw PII like full names, passwords, or full card numbers).
  - `account_id`: Target or source wallet/account ID.
  - `flow`: High-level business workflow (e.g., `P2P_TRANSFER`, `DEPOSIT`, `SETTLEMENT`, `OUTBOX_RELAY`).
  - `step`: Current execution stage (e.g., `IDEMPOTENCY_CHECK`, `BALANCE_LOCK`, `LEDGER_COMMIT`, `KAFKA_PUBLISH`).
  - `idempotency_key`: Client/event deduplication key.
  - `event_type`: Kafka event type being produced or consumed.

## 3. Asynchronous & Thread-Pool Propagation (Java 21)
- MDC is `ThreadLocal`-backed and does not cross thread boundaries automatically.
- Wrap async tasks (`ExecutorService`, `CompletableFuture`, `@Async`) using `MdcTaskDecorator` or `LogContext.wrap(Runnable)` / `LogContext.wrap(Callable)` so `TID`, `SID`, and active tags propagate without leaking into thread pools.

## 4. Logging Hygiene & Levels
- **No Sensitive Data:** Never log credentials, tokens, secrets, PII, or full raw payloads containing sensitive customer data.
- **Levels:**
  - `INFO`: Key business state transitions (transfer initiated, settled, duplicate request short-circuited).
  - `WARN`: Recoverable anomalies (optimistic lock retry, duplicate idempotency key rejected, transient timeout).
  - `ERROR`: Unrecoverable failures, invariant violations, or messages routed to DLT (always include exception).

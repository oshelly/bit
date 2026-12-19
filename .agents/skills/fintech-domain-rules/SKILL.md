---
name: fintech-domain-rules
description: Mandatory financial engineering invariants, concurrency controls, ledger rules, and messaging guarantees for payment and wallet systems.
---

# Fintech & Payments Engineering Standards

Apply these rules whenever designing or implementing domain logic, persistence, APIs, or Kafka consumers/producers.

## 1. Monetary Precision & Arithmetic
- **NEVER use `double` or `float` for monetary amounts or exchange rates.**
- Always represent money using an immutable `Money` value object wrapping `BigDecimal` + ISO-4217 `Currency` (`ILS`, `USD`, `EUR`).
- Explicitly specify `RoundingMode` (default `RoundingMode.HALF_EVEN`) and scale (`4` decimal places, matching `NUMERIC(19,4)`) on every arithmetic operation.
- Enforce positive/non-negative amount invariants inside constructors and domain commands.

## 2. Double-Entry Ledger & Immutability
- **Append-Only Ledger:** Never mutate or delete historical financial transactions or ledger entries. Corrections must be modeled as explicit reversal/compensation entries.
- **Zero-Sum Invariant:** Every transfer or settlement transaction must generate balanced debit and credit ledger entries summing to zero per currency.
- **Account Balance Integrity:** Enforce non-negative balance invariants at both the domain layer and PostgreSQL constraint level (`CHECK (balance >= 0)`).

## 3. Idempotency & Race Condition Protection
- **Mandatory Idempotency:** Every state-mutating REST endpoint (`POST`/`PUT`/`PATCH`) and Kafka consumer must be idempotent.
  - REST APIs must accept an `Idempotency-Key` header, persist request hash + status + response payload in PostgreSQL (`idempotency_keys`), and return the cached response on duplicate retries (or `409 Conflict` if payload differs or request is in-flight).
  - Kafka consumers must deduplicate using `eventId` / `messageId` within the same database transaction as the business state update.
- **Concurrency Control:** Protect balance updates against lost updates using Optimistic Locking (`@Version`) with bounded retry or Pessimistic Locking (`SELECT ... FOR UPDATE`) with deterministic lock ordering (always lock accounts sorted by `accountId` ascending to prevent deadlocks).
- **Tight Transactions:** Keep `@Transactional` strictly around local DB operations; never perform remote HTTP or synchronous Kafka network calls inside a DB transaction.
- **Java 21 Virtual Threads:** Never wrap blocking I/O in `synchronized` blocks (prevents carrier-thread pinning); use `ReentrantLock` if in-memory locking is needed.

## 4. Reliable Messaging (Kafka & Outbox)
- **Transactional Outbox:** Write domain state changes + outbox event in a single local PostgreSQL ACID transaction. Never publish directly to Kafka inside a business DB transaction.
- **Ordering:** Partition Kafka messages by entity key (`accountId` or `walletId`) to guarantee strict per-entity ordering.
- **Consumer Safety:** Disable auto-commit (`enable.auto.commit=false`), use manual immediate acknowledgment, and configure Dead Letter Topics (DLT) with exponential backoff for poison pills.

## 5. Mandatory Concurrency & Failure Testing
- Every balance-modifying or idempotent flow MUST include an integration test (Testcontainers PostgreSQL/Kafka) verifying:
  1. **Duplicate Execution:** Sending the exact same `Idempotency-Key` or Kafka `eventId` twice applies the financial effect once.
  2. **Concurrent Contention:** Firing N parallel threads (`ExecutorService` + `CountDownLatch`) against the same account never produces negative balances or lost updates.

# System Design Blueprint

## 1. Core Financial & Operational Invariants
- **Idempotency:** Every state-mutating API call (`Idempotency-Key` header) and Kafka consumer (`eventId`) must execute at most once.
- **Strict Per-Entity Ordering:** Concurrent operations targeting the same account are serialized via `@Version` optimistic locking or deterministically sorted `SELECT FOR UPDATE` (`accountId` ascending) and Kafka `Partition Key` (`accountId`).
- **Monetary Precision:** Zero `double`/`float` usage. All monetary amounts use `BigDecimal` (`NUMERIC(19,4)`) with `RoundingMode.HALF_EVEN`. Double-entry ledger records are append-only and sum to zero per currency.
- **Fault Isolation:** Downstream latency/failures must not exhaust thread pools or corrupt local ACID state (Transactional Outbox + Resilience4j + Kafka DLT).

## 2. Scale & Right-Sizing Assumptions
- **Target Throughput:** [Fill during interview: e.g., 500 TPS steady / 2,000 TPS peak]
- **Latency Budget:** [Fill during interview: e.g., p99 < 150ms synchronous API]

## 3. End-to-End Architecture Flow (ASCII)
```text
[Client]
   |  POST /api/v1/transfers (Headers: Idempotency-Key, X-TID, X-SID)
   v
[API Controller] ---> [Idempotency Guard (PostgreSQL / Redis)]
   |
   v
[Domain Service] ---> (Optimistic Lock @Version / Sorted FOR UPDATE)
   |
   +---> [PostgreSQL: accounts + ledger_entries] (Single ACID Tx)
   +---> [PostgreSQL: outbox_events]             (Single ACID Tx)
   |
   v (Async Outbox Relay)
[Kafka Topic: ledger.events (Key: accountId, group.protocol: consumer)]
   |
   v
[Downstream Consumer] ---> [Deduplication Store] ---> [Settlement / Notification]
```

## 4. Database Schema Plan
*(Define tables, columns, constraints, and indexes here before creating Flyway scripts)*

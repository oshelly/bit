---
name: metrics-micrometer
description: Mandatory Micrometer & Prometheus metrics standards enforcing strictly bounded low-cardinality tags, automatic Spring Boot Actuator instrumentation, and custom domain counters/timers during feature development.
---

# Micrometer & Prometheus Metrics Standards

Apply this skill whenever adding or modifying business flows, REST endpoints, database operations, or Kafka consumers/producers.

## 1. Strict Bounded-Cardinality Rule (Zero Unbounded Tags)
- **NEVER** attach unbounded or high-cardinality identifiers as metric tags (`user_id`, `customer_id`, `account_id`, `transaction_id`, `idempotency_key`, `tid`, `sid`, timestamps, or raw exception messages). Unbounded tag values cause Prometheus time-series cardinality explosion and OOM crashes.
- **ONLY** use closed, finite sets of values (Java `Enum` constants or fixed string literals) for metric tags:
  - `flow`: e.g., `P2P_TRANSFER`, `DEPOSIT`, `WITHDRAWAL`, `SETTLEMENT`
  - `outcome`: `SUCCESS`, `DUPLICATE_SHORT_CIRCUIT`, `INSUFFICIENT_FUNDS`, `CONFLICT`, `FAILURE`
  - `currency`: ISO-4217 codes supported by the system (e.g., `ILS`, `USD`, `EUR`)
  - `channel`: e.g., `REST_API`, `KAFKA_CONSUMER`, `OUTBOX_RELAY`

## 2. Automatic Spring Boot Instrumentation
- Rely on Spring Boot Actuator + `micrometer-registry-prometheus` for automatic out-of-the-box metrics:
  - HTTP request latency & status codes (`http.server.requests`)
  - JVM memory, GC, and Virtual Threads (`jvm.*`, `executor.*`)
  - HikariCP DB connection pool (`hikaricp.connections.*`)
  - Kafka producer/consumer lag & throughput (`kafka.*`)
- Keep runtime protection enabled via `MeterFilter.ignoreTags(...)` and `MeterFilter.maximumAllowableTags(...)` in `MetricsConfig`.

## 3. Adding Domain Metrics During Feature Development
- Every new business use case or state transition MUST include domain-specific Micrometer instrumentation via `MeterRegistry` (or `DomainMetrics` helper):
  - **Counters (`Counter`):** Track business outcomes (`payments.transfers.total` tagged with `flow`, `currency`, `outcome`).
  - **Timers (`Timer`):** Track critical-path execution duration (`payments.transfers.duration` tagged with `flow`, `outcome`).
- Log unbounded IDs (`customer_id`, `account_id`, `TID`) via `LogContext` (MDC), never in Micrometer tags.

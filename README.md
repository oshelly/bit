# Bit P2P Payments Platform

A single-currency (`ILS`) peer-to-peer payments backend: phone-number registration with an automatic funded wallet, stateless JWT authentication, P2P transfers by phone number, payment requests (ask, accept, reject), a paginated transaction history, and asynchronous settlement through a transactional outbox and Kafka.

Modules:
- `logs-observability`: Spring Boot starter for `TID`/`SID` correlation and structured logging. No business logic.
- `core-service`: the application (`domain`, `service`, `repository`, `messaging`, `api`, `config`, `security`).

Capabilities: register and login, own wallet, transfers by phone (idempotent), payment requests (idempotent create, payer-only accept and reject, atomic transfer on accept), paginated history with counterparty, settlement with reversal on rejection.

## 1. How to Run the App

Prerequisites: Java 21, Maven 3.9+, Docker.

```bash
# 1. PostgreSQL 16 (localhost:5432, db fintech, user/password app) and Kafka 4.0 (localhost:9092)
docker compose up -d

# 2. Start the service on http://localhost:8080 (Flyway creates the schema V1..V6 on first start)
mvn -pl core-service -am spring-boot:run
```

Configuration (environment variables, defaults in `core-service/src/main/resources/application.yml`):

| Variable | Default | Meaning |
|---|---|---|
| `SPRING_DATASOURCE_URL`, `_USERNAME`, `_PASSWORD` | `jdbc:postgresql://localhost:5432/fintech`, `app`, `app` | PostgreSQL |
| `SPRING_KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka |
| `JWT_SECRET` | development-only value (a WARN is logged) | HS256 secret, at least 32 bytes. Production MUST inject it from a secret manager. |
| `JWT_TTL`, `JWT_ISSUER` | `1h`, `bit-p2p-app` | Token lifetime and issuer |
| `app.wallet.initial-balance` | `1000.0000` | Credit given at registration (`0` disables it) |

Useful URLs: Swagger UI `http://localhost:8080/swagger-ui.html`, OpenAPI `http://localhost:8080/v3/api-docs`, health `http://localhost:8080/actuator/health`, metrics `http://localhost:8080/actuator/prometheus`.

Swagger UI is the interactive API reference: every endpoint has a summary, business rules, all response codes with their `errorCode`, and ready-to-run request examples (pick one in the "Examples" dropdown of the request body). To try the protected endpoints: call `POST /api/v1/auth/register` with the prefilled example (change the phone number if it is taken), copy the `token` from the response, click **Authorize** and paste it (without `Bearer `). For transfers, payment requests and accept, also fill `Idempotency-Key` with any unique string (for example a UUID).

Try the API: open `api-tests.http` in IntelliJ and run it top to bottom (it registers two users, transfers, requests money, accepts and rejects, and asserts every response).

A local database created by an older version of the Flyway files must be recreated (`docker compose down -v`): the migrations are edited in place during development.

## 2. How to Run Tests

```bash
# Fast loop: unit tests only, no Docker, no JaCoCo
mvn test -Dtest="*Test,!*IntegrationTest" -Djacoco.skip=true

# Full gate: unit + Testcontainers integration tests (needs Docker) + JaCoCo coverage gate
mvn verify
```

- Unit tests use mocked ports and cover the domain rules, services (transfer, payment request lifecycle, history), exception mapping, security defaults and the ArchUnit layer rules.
- Integration tests (`*IntegrationTest`) run against real PostgreSQL and Kafka containers: schema constraints, concurrency (deadlock-free transfers, one transfer per concurrently accepted request), outbox, settlement and the REST API.
- `mvn verify` enforces 80% line and 75% branch coverage on `domain`, `service`, `api` and `security`.

## 3. API Versioning Strategy

URI versioning: every endpoint lives under `/api/v1`. A breaking change (removed or renamed field, changed meaning, new required input) ships as `/api/v2` served side by side, and `/api/v1` stays until it is announced as deprecated. Adding an optional request field or a response field is non-breaking and stays in `v1`. Actuator and API-docs paths are unversioned.

## 4. API Overview

All endpoints except `/api/v1/auth/**` need `Authorization: Bearer <token>`. Errors are RFC-7807 `application/problem+json` with `errorCode` and `tid`.

| Method and path | Idempotency | Success | Main errors |
|---|---|---|---|
| `POST /api/v1/auth/register` | natural (unique phone) | `201` | `400`, `409 PHONE_ALREADY_REGISTERED` |
| `POST /api/v1/auth/login` | n/a | `200` | `400`, `401` |
| `GET /api/v1/users/me`, `GET /api/v1/users/search?phone=` | n/a | `200` | `401`, `404` naming the phone |
| `GET /api/v1/wallets/me` | n/a | `200` | `404` |
| `POST /api/v1/transfers` | `Idempotency-Key` | `201`, `200` replay | `404`, `409`, `422` (`INSUFFICIENT_FUNDS`, `SELF_TRANSFER_NOT_ALLOWED`) |
| `GET /api/v1/transactions?page&size&from&to&type&status` | n/a | `200` page; optional filters `from`/`to` (inclusive ISO-8601 instants), `type`, `status` | `400` (size above 100, `from` after `to`, malformed filter) |
| `GET /api/v1/transactions/{id}` | n/a | `200` | `404` |
| `POST /api/v1/payment-requests` | `Idempotency-Key` | `201`, `200` replay | `404`, `409`, `422 SELF_TRANSFER_NOT_ALLOWED` |
| `GET /api/v1/payment-requests?page&size&role&status` | n/a | `200` page | `400` |
| `POST /api/v1/payment-requests/{id}/accept` | `Idempotency-Key` (replay by state) | `200` | `403`, `404`, `422 INVALID_STATE_TRANSITION`, `422 INSUFFICIENT_FUNDS` |
| `POST /api/v1/payment-requests/{id}/reject` | idempotent by state | `200` | `403`, `404`, `422 INVALID_STATE_TRANSITION` |

## 5. Architecture and ERD References

- `ARCHITECTURE.md`: layer diagram, class inventory, use-case wiring, database map.
- `DESIGN.md`: goals, invariants, flows, schema plan, trade-offs, decisions.
- `docs/diagrams.drawio`: pages "Architecture", "ERD" and "Payment request flow" (open with diagrams.net).

```text
users 1---1 wallets 1---* ledger_entries *---1 transactions 1---* outbox_events
users 1---* payment_requests (requester_id, payer_id)      payment_requests *---0..1 transactions
wallets 1---* transactions (initiator, source, target)
```

## 6. Important Design and Security Decisions

- **Double-entry, zero-sum ledger:** each transaction has one DEBIT and one CREDIT; a deferred trigger enforces `SUM(amount) = 0` and a trigger makes the ledger append-only (`DESIGN.md` 2.2).
- **Deadlock-free locking:** wallets are always locked in ascending `wallet_id` order in one statement (2.4). A payment request row is locked first, then the wallets; no other flow locks a request row, so no cycle exists.
- **Idempotency on the business record:** `UNIQUE (initiator_wallet_id, idempotency_key)` on transactions and `UNIQUE (requester_id, idempotency_key)` on payment requests, with a SHA-256 request hash: same key and same payload replays, a different payload is `409` (2.3).
- **Accepting a request is atomic:** the same ACID transaction locks the request, runs the shared `TransferExecutor`, links `transaction_id` and sets `ACCEPTED`. A failure (for example insufficient funds) rolls everything back and the request stays `PENDING`.
- **Transactional outbox:** events commit with the money movement and a sweeper publishes them to Kafka at least once; the consumer is idempotent (state-machine guard) and failed settlement produces a compensating reversal.
- **Dedicated `outbox_events` table vs. status column on `transactions`:** isolates background `FOR UPDATE SKIP LOCKED` polling, lease updates (`locked_until`) and PostgreSQL MVCC tuple bloat from the hot `transactions` OLTP table; supports multiple independent domain events per transaction (`1:N` for settlement, notifications and compensating reversals); allows aggressive retention and purging of published outbox rows without touching immutable financial audit records; and keeps the schema ready for zero-code WAL-based CDC (for example Debezium). Rationale in `DESIGN.md` section 6.
- **Authentication:** stateless JWT (HS256), BCrypt cost 12, identical `401` for an unknown phone and a wrong password (same hashing work). The sender, requester and payer are always the JWT user, never a body field.
- **Authorization and privacy:** only the payer can accept or reject a request (`403`); a transaction is visible only to its parties (`404` otherwise); history is derived from the caller's own wallet; phone numbers are masked in logs and no password, hash or token is ever logged.
- **Money:** `NUMERIC(19,4)`, `Money` value object, `ILS` only.

## 7. Assumptions

- One currency (`ILS`) and one wallet per user; `CURRENCY_MISMATCH` stays dormant until a second currency exists.
- Settlement is simulated by an internal consumer (`AcceptAllSettlementPolicy`); there is no bank or card rail.
- No KYC, no wallet closure, no withdrawals; the phone number is trusted as an identifier after registration (no verification).
- The development JWT secret and database credentials are for local use only.
- Migrations are edited in place before production; there is no live data to migrate.

## 8. Known Limitations

- No rate limiting, so `/auth/login` can be brute-forced and `/users/search` plus the phone-naming `404` allow phone enumeration.
- No daily or velocity limit on transfers; the only limits are balance and the per-amount maximum.
- Tokens cannot be revoked or refreshed; a lost token is valid until it expires.
- The phone number is not verified at registration (no OTP).
- A wrong HTTP method on a mapped path is reported as `500` by the catch-all handler instead of `405`.
- Blocked reversals go to the dead-letter topic with no replay tooling.
- A payment request has no expiry and a payer can be spammed with requests.
- Pagination is offset-based, so deep pages are slower and can shift while data changes.
- Verification: `mvn verify` is GREEN (368 core-service tests including all Testcontainers integration tests, JaCoCo gate met); it must be re-run after every change that touches SQL, because the fast unit tests mock the database.

## 9. What Should Improve (TBD)

- TBD: **TLS/SSL termination** (at an ingress or load balancer, HSTS, internal mTLS to PostgreSQL and Kafka).
- TBD: **SMS OTP** to verify phone ownership at registration and for sensitive actions.
- TBD: **Refresh Token Rotation** with short-lived access tokens, reuse detection and revocation.
- TBD: **Redis Velocity/Rate Limiting**: per-wallet daily outgoing cap and request rate limits for login and search (`DESIGN.md` section 5).
- TBD: **Cursor Pagination** (keyset on `created_at, id`) for transaction history and payment requests.
- TBD: Payment request expiry and per-payer request limits; dead-letter replay tooling; `405` mapping; a real settlement rail.
- TBD: **Microservices Decomposition with Database-per-Service:** Evolve the current Modular Monolith into independently deployable bounded-context microservices (**Identity & User Service**, **Wallet & Core Ledger Service**, **Payment Requests Service**, and **Notifications Service**), where each microservice owns its own isolated database schema (strictly no shared tables or cross-service joins) and coordinates cross-service workflows asynchronously via domain events over Kafka (Saga pattern) instead of distributed 2PC transactions.
- TBD: **Denormalized Transaction History Read Model (CQRS):** Maintain a dedicated, single-table flattened read projection (`transaction_history_view`) populated asynchronously via Kafka consumers, eliminating multi-table `JOIN` overhead across `transactions`, `wallets`, and `users` and maximizing read throughput at high scale.

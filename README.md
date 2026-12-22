# Bit P2P Payments Platform

A single-currency (`ILS`) peer-to-peer payments backend built as **three microservices with database-per-service** and a **CQRS read side**: `identity-service` (phone-number registration, login, JWT issuing), `core-service` (the wallet service: funded wallets, P2P transfers by phone number, payment requests, asynchronous settlement through a transactional outbox and Kafka) and `history-service` (paginated transaction history served from a denormalized read model projected from Kafka). A new user's wallet is provisioned asynchronously by a Kafka saga (`PROVISIONING` ---> `ACTIVE`).

Modules:
- `logs-observability`: Spring Boot starter for `TID`/`SID` correlation and structured logging. No business logic.
- `identity-service` (port 8081, PostgreSQL schema `identity`): users, credentials (BCrypt), JWT issuing, user lookup, saga state `PROVISIONING` ---> `ACTIVE`.
- `core-service` (the wallet service, port 8080, PostgreSQL schema `wallet`): wallets, double-entry ledger, transfers, payment requests, history events (outbox), settlement, wallet provisioning consumer; validates the JWT but never issues one; keeps a local `user_directory` read projection instead of a `users` table.
- `history-service` (port 8082, PostgreSQL schema `history`): the CQRS read side. `HistoryProjectorConsumer` upserts wallet-scoped events from `transactions.lifecycle.events` into the single denormalized table `history.transaction_history_view` (idempotent, never overwrites a terminal state); serves `GET /api/v1/transactions` and `/{id}` with zero joins and zero locks; validates the JWT.

Capabilities: register and login (identity-service), automatic funded wallet via the saga, own wallet, transfers by phone (idempotent), payment requests (idempotent create, payer-only accept and reject, atomic transfer on accept), paginated history with counterparty, settlement with reversal on rejection.

## 1. How to Run the App

Prerequisites: Java 21, Maven 3.9+, Docker.

```bash
# 1. PostgreSQL 16 (localhost:5432, db fintech, user/password app) and Kafka 4.0 (localhost:9092)
docker compose up -d

# 2. Start identity-service on http://localhost:8081 (Flyway creates the identity schema, V1..V2)
mvn -pl identity-service -am spring-boot:run

# 3. In a second terminal start core-service (wallet) on http://localhost:8080 (Flyway creates the wallet schema, V1..V6)
mvn -pl core-service -am spring-boot:run

# 4. In a third terminal start history-service on http://localhost:8082 (Flyway creates the history schema, V1)
mvn -pl history-service -am spring-boot:run
```

The three services share one PostgreSQL database (`fintech`) but each owns its own schema (`identity`, `wallet` and `history`), with no foreign key, join or query across them, and talk to each other only through Kafka (`identity.users.events`, `wallet.lifecycle.events` and `transactions.lifecycle.events`). The transaction history is a CQRS read model: it appears in history-service a moment after the transaction was created (eventual consistency, usually well under a second), and `GET /api/v1/transactions` answers an empty page until then. Start both: registration is accepted by identity-service, but the wallet (and the 1000 ILS credit) only appears once core-service consumed the event, usually within a second or two (until then the wallet endpoints answer `404`).

| Variable | Default | Meaning |
|---|---|---|
| `SPRING_DATASOURCE_URL`, `_USERNAME`, `_PASSWORD` | `jdbc:postgresql://localhost:5432/fintech`, `app`, `app` | PostgreSQL |
| `SPRING_KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka |
| `JWT_SECRET` | development-only value (a WARN is logged) | HS256 secret, at least 32 bytes. **Must be identical on all three services** (identity signs, core and history validate). Production MUST inject it from a secret manager. |
| `JWT_TTL`, `JWT_ISSUER` | `1h`, `bit-p2p-app` | Token lifetime and issuer (`JWT_ISSUER` must match on both services) |
| `WALLET_INITIAL_BALANCE` (`app.wallet.initial-balance`, core-service) | `1000.0000` | Credit given when the wallet is provisioned (`0` disables it) |
| `BCRYPT_STRENGTH` (identity-service) | `12` | BCrypt cost factor |

Useful URLs (replace the port with `8081` for identity-service or `8082` for history-service): Swagger UI `http://localhost:8080/swagger-ui.html`, OpenAPI `http://localhost:8080/v3/api-docs`, health `http://localhost:8080/actuator/health`, metrics `http://localhost:8080/actuator/prometheus`.

Swagger UI is the interactive API reference: every endpoint has a summary, business rules, all response codes with their `errorCode`, and ready-to-run request examples (pick one in the "Examples" dropdown of the request body). To try the wallet-side endpoints: call `POST /api/v1/auth/register` on identity-service (`http://localhost:8081/swagger-ui.html`; change the phone number if it is taken), copy the `token` from the response, open core-service's Swagger UI, click **Authorize** and paste it (without `Bearer `); one token works on all three services. For transfers, payment requests and accept, also fill `Idempotency-Key` with any unique string (for example a UUID).

Try the API: open `api-tests.http` in IntelliJ and run it top to bottom with both services running (it registers two users on identity-service, waits for their wallets (resend the `wallets/me` request until `200`), transfers, requests money, accepts and rejects, and asserts every response).

A local database created by an older version of the Flyway files (including the single-schema layout before the split, where `core-service` owned a `users` table in `public`) must be recreated (`docker compose down -v`): the migrations are edited in place during development.

## 2. How to Run Tests

```bash
# Fast loop: unit tests only, no Docker, no JaCoCo
mvn test -Dtest="*Test,!*IntegrationTest" -Djacoco.skip=true

# Full gate: unit + Testcontainers integration tests (needs Docker) + JaCoCo coverage gate
mvn verify
```

- Unit tests use mocked ports and cover the domain rules, services (wallet provisioning, transfer, payment request lifecycle, history), the `UserEventsConsumer` and outbox routing, exception mapping, security defaults and the ArchUnit layer rules.
- Integration tests (`*IntegrationTest`) run against real PostgreSQL and Kafka containers: schema constraints, concurrency (deadlock-free transfers, one transfer per concurrently accepted request), outbox, settlement and the REST API.
- `mvn verify` enforces 80% line and 75% branch coverage on `domain`, `service`, `api` and `security`.

## 3. API Versioning Strategy

URI versioning: every endpoint lives under `/api/v1`. A breaking change (removed or renamed field, changed meaning, new required input) ships as `/api/v2` served side by side, and `/api/v1` stays until it is announced as deprecated. Adding an optional request field or a response field is non-breaking and stays in `v1`. Actuator and API-docs paths are unversioned.

## 4. API Overview

All endpoints except `/api/v1/auth/**` (identity-service) need `Authorization: Bearer <token>`. Errors are RFC-7807 `application/problem+json` with `errorCode` and `tid`.

**identity-service (port 8081)**

| Method and path | Idempotency | Success | Main errors |
|---|---|---|---|
| `POST /api/v1/auth/register` | natural (unique phone) | `201` | `400`, `409 PHONE_ALREADY_REGISTERED` |
| `POST /api/v1/auth/login` | n/a | `200` | `400`, `401` |
| `GET /api/v1/users/me`, `GET /api/v1/users/search?phone=` | n/a | `200` | `401`, `404` naming the phone |

**core-service (wallet service, port 8080)**

| Method and path | Idempotency | Success | Main errors |
|---|---|---|---|
| `GET /api/v1/wallets/me` | n/a | `200` | `404` while the wallet is not provisioned yet |
| `POST /api/v1/transfers` | `Idempotency-Key` | `201`, `200` replay | `404` (sender wallet not provisioned, or unknown recipient phone), `409`, `422` (`INSUFFICIENT_FUNDS`, `SELF_TRANSFER_NOT_ALLOWED`) |
| `POST /api/v1/payment-requests` | `Idempotency-Key` | `201`, `200` replay | `404` (requester wallet not provisioned, or unknown payer phone), `409`, `422 SELF_TRANSFER_NOT_ALLOWED` |
| `GET /api/v1/payment-requests?page&size&role&status` | n/a | `200` page | `400` |
| `POST /api/v1/payment-requests/{id}/accept` | `Idempotency-Key` (replay by state) | `200` | `403`, `404`, `422 INVALID_STATE_TRANSITION`, `422 INSUFFICIENT_FUNDS` |
| `POST /api/v1/payment-requests/{id}/reject` | idempotent by state | `200` | `403`, `404`, `422 INVALID_STATE_TRANSITION` |

**history-service (port 8082, CQRS read model, eventually consistent)**

| Method and path | Idempotency | Success | Main errors |
|---|---|---|---|
| `GET /api/v1/transactions?page&size&from&to&type&status` | n/a | `200` page, newest first; optional filters `from`/`to` (inclusive ISO-8601 instants on `occurredAt`), `type`, `status` | `400` (size above 100, `from` after `to`, malformed filter) |
| `GET /api/v1/transactions/{id}` | n/a | `200` (own row: direction, status, counterparty, `failureReason`, `reversesTransactionId`) | `404` (unknown id or not yours) |

## 5. Architecture and ERD References

- `ARCHITECTURE.md`: layer diagram, class inventory, use-case wiring, database map.
- `DESIGN.md`: goals, invariants, flows, schema plan, trade-offs, decisions.
- `docs/diagrams.drawio`: pages "Architecture", "ERD", "Payment request flow", "Microservices (DB per service)" and "CQRS history (3 microservices)" (open with diagrams.net).

```text
schema identity (identity-service):   users 1---* outbox_events (no relation to schema wallet)

schema history (history-service):  transaction_history_view (ONE wide denormalized table, no relation to any other table or schema;
                                       PK (owner_wallet_id, transaction_id); one row per transaction per owner wallet)

schema wallet (core-service):
user_directory 1---1 wallets 1---* ledger_entries *---1 transactions 1---* outbox_events
user_directory 1---* payment_requests (requester_id, payer_id)      payment_requests *---0..1 transactions
wallets 1---* transactions (initiator, source, target)

Saga: identity.users ---(UserRegisteredEvent, identity.users.events)---> wallet.user_directory + wallet
      wallet ---(WalletProvisionedEvent, wallet.lifecycle.events)---> identity.users PROVISIONING ---> ACTIVE
```

## 6. Important Design and Security Decisions

- **Double-entry, zero-sum ledger:** each transaction has one DEBIT and one CREDIT; a deferred trigger enforces `SUM(amount) = 0` and a trigger makes the ledger append-only (`DESIGN.md` 2.2).
- **Deadlock-free locking:** wallets are always locked in ascending `wallet_id` order in one statement (2.4). A payment request row is locked first, then the wallets; no other flow locks a request row, so no cycle exists.
- **Idempotency on the business record:** `UNIQUE (initiator_wallet_id, idempotency_key)` on transactions and `UNIQUE (requester_id, idempotency_key)` on payment requests, with a SHA-256 request hash: same key and same payload replays, a different payload is `409` (2.3).
- **Accepting a request is atomic:** the same ACID transaction locks the request, runs the shared `TransferExecutor`, links `transaction_id` and sets `ACCEPTED`. A failure (for example insufficient funds) rolls everything back and the request stays `PENDING`.
- **Transactional outbox:** events commit with the money movement and a sweeper publishes them to Kafka at least once; the consumer is idempotent (state-machine guard) and failed settlement produces a compensating reversal.
- **Dedicated `outbox_events` table vs. status column on `transactions`:** isolates background `FOR UPDATE SKIP LOCKED` polling, lease updates (`locked_until`) and PostgreSQL MVCC tuple bloat from the hot `transactions` OLTP table; supports multiple independent domain events per transaction (`1:N` for settlement, notifications and compensating reversals); allows aggressive retention and purging of published outbox rows without touching immutable financial audit records; and keeps the schema ready for zero-code WAL-based CDC (for example Debezium). Rationale in `DESIGN.md` section 6.
- **Database-per-service and a Kafka saga:** `identity` and `wallet` are separate schemas with no cross-schema foreign key or query. Registration commits the user as `PROVISIONING` plus a `UserRegisteredEvent` outbox row; core-service upserts `wallet.user_directory`, creates the `CUSTOMER` `ILS` wallet, credits `app.wallet.initial-balance` from `SYSTEM_FUNDING` through the double-entry ledger and appends a `WalletProvisionedEvent` in the same ACID transaction; identity then marks the user `ACTIVE`. Redelivery is idempotent; bad events are dead-lettered (`DESIGN.md` sections 15 and 16).
- **Authentication:** stateless JWT (HS256) issued by identity-service and validated by core-service with the shared secret; BCrypt cost 12, identical `401` for an unknown phone and a wrong password (same hashing work). The sender, requester and payer are always the JWT user, never a body field.
- **Authorization and privacy:** only the payer can accept or reject a request (`403`); a transaction is visible only to its parties (`404` otherwise); history is derived from the caller's own wallet; phone numbers are masked in logs and no password, hash or token is ever logged.
- **Spring Data repositories behind hexagonal ports:** no service or adapter writes SQL text in `JdbcTemplate`. Every `domain.port` store (`UserStore`, `WalletStore`, `TransactionStore`, `LedgerStore`, `PaymentRequestStore`, `OutboxStore`, `HistoryStore`) is implemented by a thin `*StoreAdapter` that maps domain objects to rows and delegates to a Spring Data repository (`Repository` interfaces with derived queries or `@Query` with named parameters; native SQL only for PostgreSQL constructs such as `ON CONFLICT` and `FOR UPDATE SKIP LOCKED`). Wallets use Spring Data JPA (optimistic version and pessimistic locks); everything else uses Spring Data JDBC. ArchUnit keeps `domain` free of Spring.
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
- The wallet appears asynchronously after registration: for a moment a valid token gets `404` on the wallet endpoints, and a user whose event is dead-lettered stays `PROVISIONING` (no replay or compensation tooling yet).
- A wrong HTTP method on a mapped path is reported as `500` by the catch-all handler instead of `405`.
- Blocked reversals go to the dead-letter topic with no replay tooling.
- A payment request has no expiry and a payer can be spammed with requests.
- Pagination is offset-based, so deep pages are slower and can shift while data changes.
- Verification: `mvn verify` (Testcontainers integration tests and the JaCoCo gate of 80% lines and 75% branches per service) is GREEN for all four modules after the microservices split (Slices A, B and C), last run 2026-12-22: `history-service` 129 tests, `core-service` 364, `identity-service` 156, `logs-observability` 6. Slice D (Spring Data repository layer) was re-verified with a clean `mvn clean verify` on 2026-12-22: BUILD SUCCESS, same test counts, JaCoCo gates met.
   Run it again after every change that touches a `repository`, `messaging` or `db/migration` file.

## 9. What Should Improve (TBD)

- TBD: 
- TBD: **Unified API Gateway (e.g., Spring Cloud Gateway / Envoy):** Expose a single external entry point routing `/api/v1/auth/**` & `/api/v1/users/**` to `identity-service` (`8081`), `/api/v1/wallets/**`, `/api/v1/transfers/**` & `/api/v1/payment-requests/**` to `wallet-service` (`8080`), and `/api/v1/transactions/**` to `history-service` (`8082`), centralizing TLS termination, JWT edge validation, distributed rate limiting, and aggregated OpenAPI/Swagger documentation.
- TBD: **TLS/SSL termination** (at an ingress or load balancer, HSTS, internal mTLS to PostgreSQL and Kafka).
- TBD: **SMS OTP** to verify phone ownership at registration and for sensitive actions.
- TBD: **Refresh Token Rotation** with short-lived access tokens, reuse detection and revocation.
- TBD: **Asymmetric JWT (RS256) with a JWKS endpoint** so `identity-service` alone holds the signing key; today `identity-service` and `core-service` share the HS256 `JWT_SECRET` and `JWT_ISSUER` (`DESIGN.md` section 15).
- TBD: **Saga hardening:** a reconciliation or compensation path for users stuck in `PROVISIONING` and dead-letter replay tooling.
- TBD: **Redis Velocity/Rate Limiting**: per-wallet daily outgoing cap and request rate limits for login and search (`DESIGN.md` section 5).
- TBD: **Cursor Pagination** (keyset on `created_at, id`) for transaction history and payment requests.
- TBD: Payment request expiry and per-payer request limits; dead-letter replay tooling; `405` mapping; a real settlement rail.
- TBD: **Further Microservices Decomposition:** the **Identity & User Service** and **Wallet & Core Ledger Service** split with database-per-service is done; evolve the rest into independently deployable bounded-context microservices (**Payment Requests Service** and **Notifications Service**), where each microservice owns its own isolated database schema (strictly no shared tables or cross-service joins) and coordinates cross-service workflows asynchronously via domain events over Kafka (Saga pattern) instead of distributed 2PC transactions.
- TBD: **History read model hardening:** the CQRS read model (`history-service`, `DESIGN.md` section 17) is live; still open: event replay or backfill into `history.transaction_history_view`, refreshing a stored counterparty name when a user renames, and dead-letter replay tooling for `transactions.lifecycle.events.dlt`.

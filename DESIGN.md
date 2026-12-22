# System Design Blueprint

Single-currency (`ILS`) P2P payment app: phone-number registration with an automatic funded wallet, stateless JWT authentication, peer-to-peer (P2P) transfers by phone number, payment requests (ask, accept, reject), a paginated transaction history, and asynchronous settlement.

Modules: `logs-observability` (correlation and structured logging starter), `identity-service` (port 8081, schema `identity`: users, credentials, JWT issuing) and `core-service` (port 8080, schema `wallet`: wallets, ledger, transfers, payment requests, history, outbox, settlement; domain, service, repository, messaging, api, config). The two services are separate Spring Boot applications with database-per-service and a Kafka saga between them (sections 15 and 16). Sections 4, 11 and 13 describe the original single-database design; where they mention the `users` table, registration or login in `core-service`, sections 15 and 16 are authoritative.

---

## 1. System Goals, Scale & CAP Theorem Positioning

### 1.1 Functional Scope
| Capability | Description |
|---|---|
| User onboarding | `POST /api/v1/auth/register` on **identity-service** creates the user (phone number, name, BCrypt password hash) as `PROVISIONING`. **core-service** then provisions the user's one `ILS` wallet asynchronously from `UserRegisteredEvent` and credits `app.wallet.initial-balance` (default `1,000.0000`) from a `SYSTEM_FUNDING` wallet through the double-entry ledger; identity flips the user to `ACTIVE` on `WalletProvisionedEvent` (section 16). Until then the wallet endpoints answer `404`. |
| Authentication | Stateless JWT (`HS256`) issued by identity-service on register or login and validated by both services with the shared `JWT_SECRET` and `JWT_ISSUER`. Every core-service `/api/v1` endpoint needs `Authorization: Bearer <token>`. A user only spends from their own wallet and sees only their own history. |
| Deposit (internal) | `DepositService` credits a customer wallet from a system funding wallet. It has no public endpoint: its callers are the wallet provisioning saga (initial credit) and tests. Requires `Idempotency-Key`. |
| P2P transfer | Synchronously moves `ILS` between two customer wallets with double-entry ledger postings. Requires `Idempotency-Key`. |
| Async settlement | A transactional outbox relays a settlement event to Kafka 4.0. A consumer moves the transaction from `PENDING` to `COMPLETED` (or `FAILED` with reversal). |
| Payment requests | A requester asks another user (by phone) for money. Only the payer can accept (the transfer payer to requester runs atomically with the status change) or reject. Idempotent create, state-based replay on accept and reject (section 13). |
| Transaction history | `GET /api/v1/transactions` pages through the caller's own wallet history with direction (`INCOMING`, `OUTGOING`, `SYSTEM_CREDIT`) and counterparty (section 13.3). |

Out of scope: multi-currency, FX, withdrawals, wallet closure, roles and refresh tokens, rate limiting and velocity limits (TBD, section 5), cursor pagination, TLS termination, SMS OTP, payment request expiry, card or bank rails (settlement is simulated by an internal consumer).

### 1.2 Scale & Latency Targets
| Metric | Target |
|---|---|
| Steady throughput | `500 TPS` |
| Peak throughput | `2,000 TPS` |
| Synchronous transfer latency | `p99 < 150 ms` |
| Currency | `ILS` only, scale 4, `HALF_EVEN` |

### 1.3 TPS Right-Sizing
- One transfer writes about 6 rows: 2 wallet updates, 1 transaction, 2 ledger entries, 1 outbox. At `2,000 TPS` this is about `12,000` row writes per second, which fits a single well-provisioned PostgreSQL primary with synchronous replica(s). No sharding is needed at this scale.
- Connection pool sizing (Little's Law): in-transaction time is about `15 ms`, so concurrency is `2,000 x 0.015 = 30` connections. Use a HikariCP pool of `40-50`. Request threads are Java 21 virtual threads, so a blocked request holds no platform thread while it waits on a row lock.
- Hot-row bound: a single wallet holds its row lock for about `5 ms`, so one wallet sustains about `200 TPS`. This is acceptable for P2P wallets.
- **Funding-wallet hot spot:** every deposit debits a funding wallet. A single funding row would serialize all deposits. The design uses `N = 16` funding wallets and picks one deterministically by `hash(target wallet_id) mod N`. Lock ordering still applies (section 2.4).
- Outbox write rate equals the transaction rate. The sweeper batch size is `200` with a poll interval of `100 ms` per instance, which is more than the `2,000/s` peak across 2+ instances.

### 1.4 Latency Budget (`p99 < 150 ms`)
| Step | Budget |
|---|---|
| HTTP parse, validation, `CorrelationFilter` | 5 ms |
| Connection acquire | 5 ms |
| DB transaction: idempotency insert, phone lookups, ordered `FOR UPDATE`, updates, inserts, commit | 60 ms |
| Serialization and response | 5 ms |
| Slack for GC, contention, and network | 70 ms |

### 1.5 CAP Positioning
| Concern | Choice | Mechanism | Behavior under failure |
|---|---|---|---|
| Wallet balances, ledger, transaction state | **CP**: strong consistency, fail-closed | PostgreSQL ACID, single primary, `SELECT ... FOR UPDATE` | If the primary is unreachable or failing over, writes return `503`. The system never accepts a write it cannot durably commit. |
| Async settlement | **AP**: eventual consistency | Outbox, Sweeper, Kafka 4.0, idempotent consumer | If Kafka is down, transfers still succeed and stay `PENDING`. Outbox rows accumulate and drain on recovery. |

Settlement lag never affects balance correctness: funds move and are ledgered in the synchronous transaction. Only the `transactions.status` transition is eventual.

---

## 2. Core Invariants

### 2.1 Non-Negative Balance
- `wallets.balance` has `CHECK (balance >= 0)` for customer wallets, enforced by PostgreSQL. The domain layer rejects an overdraft earlier with `INSUFFICIENT_FUNDS` (HTTP 422).
- **Decision to confirm:** double-entry deposits need a counter-party. Funding wallets (`wallet_type = 'SYSTEM_FUNDING'`) represent money entering from outside the platform and legitimately run negative. The constraint is therefore `CHECK (wallet_type = 'SYSTEM_FUNDING' OR balance >= 0)`. Every `CUSTOMER` wallet is strictly non-negative.

### 2.2 Immutable Double-Entry Ledger
- `ledger_entries` is append-only. A trigger rejects `UPDATE` and `DELETE`. Corrections are new reversal transactions.
- Every transaction has exactly one `DEBIT` and one `CREDIT` entry. `UNIQUE (transaction_id, entry_type)` enforces this.
- Amounts are signed: `DEBIT` is negative and `CREDIT` is positive. A `DEFERRABLE INITIALLY DEFERRED` constraint trigger enforces `SUM(amount) = 0` per `transaction_id` at commit (`DEBIT + CREDIT = 0`).
- Reconciliation invariant: for every wallet, `wallets.balance = SUM(ledger_entries.amount)`. The integration tests assert this after every concurrency scenario.

### 2.3 Idempotency
- **Registration (natural idempotency):** `UNIQUE (phone_number)` on `users` and `UNIQUE (user_id)` on `wallets`. The service runs `INSERT INTO users ... ON CONFLICT (phone_number) DO NOTHING`; zero rows means `409 PHONE_ALREADY_REGISTERED` and the transaction rolls back, so a duplicate (or 12 concurrent duplicates) creates exactly one user, one wallet, and one credit. The initial credit is an ordinary deposit keyed `registration-credit:<userId>`. The surrogate `wallet_id` (UUID) is decoupled from the owning `user_id`, so every other table references `wallet_id`.
- **Deposit and transfer:** the `Idempotency-Key` header is mandatory (`400` if absent). The key is stored on the `transactions` row under `UNIQUE (initiator_wallet_id, idempotency_key)`, together with a SHA-256 `request_hash`.
  - Same key and same hash: return the stored result (`200`, no new financial effect).
  - Same key and different hash: `409 CONFLICT`.
  - Concurrent duplicate: the second insert blocks on the unique index until the first commits, then takes the replay path.
- No separate `idempotency_keys` table is used. The `transactions` row is the idempotency record, which avoids a separate idempotency table (payment requests keep their own key on `payment_requests`, section 13) and makes the key and the financial effect commit atomically.
- `POST /auth/register` is exempt from the `Idempotency-Key` header because the unique phone constraint is its idempotency guarantee. `POST /auth/login` creates no state. Both are deliberate deviations from the generic "every `POST` takes a key" rule.
- **Consumer idempotency:** the settlement consumer runs `UPDATE transactions SET status = 'COMPLETED' WHERE transaction_id = ? AND status = 'PENDING'`. The state-machine guard makes redelivery a no-op in the same transaction as the state change, which satisfies the "deduplicate in the same database transaction" rule without a fifth table.

### 2.4 Deadlock-Free Lock Ordering
- Every transaction that touches two wallets locks them in one statement: `SELECT ... FROM wallets WHERE wallet_id IN (:a, :b) ORDER BY wallet_id ASC FOR UPDATE`.
- Because all transactions acquire locks in ascending `wallet_id` order, a cycle in the wait-for graph is impossible. This also covers deposits (funding wallet plus customer wallet) and reversals.
- **Deposits (lock-free clearing-account optimization, approved):** a deposit takes `SELECT ... FOR UPDATE` only on the target `CUSTOMER` wallet. The `SYSTEM_FUNDING` wallet is never locked explicitly. Its balance is changed by a single atomic statement: `UPDATE wallets SET balance = balance - :amount, version = version + 1 WHERE wallet_id = :fundingWalletId RETURNING balance`. There is no read-modify-write cycle, so no lost update is possible and no application-level lock or lock ordering is needed for funding wallets.
  - *Precision note:* PostgreSQL still takes an implicit row lock for the `UPDATE`, held until commit. The optimization removes the explicit early lock and the read-modify-write window; it does not remove the row lock. The statement runs last in the transaction, so the hold time is a few milliseconds, and the 16 shards spread concurrent deposits across 16 independent rows.
  - *Deadlock safety:* funding wallets are only ever touched by deposits, always after the customer wallet lock and never together with a second explicit lock. A wait-for cycle would need a transaction holding a funding row while waiting for a customer row, which no code path does.
- Self-transfer (`source = target`) is rejected before any lock is taken (`BUSINESS_RULE_VIOLATION`).
- Outcome: no lost updates and no deadlocks, so no optimistic-retry path is required. The `version` column is kept as a defensive guard on `UPDATE`.

---

## 3. High-Level Architecture

### 3.1 Component Diagram
```text
[Client]
   |  POST /api/v1/transfers  (Idempotency-Key, X-TID, X-SID)
   v
[CorrelationFilter] ---> [REST Controller / DTO validation]
                                   |
                                   v
                         [TransferService]  (sender = JWT user, recipient resolved by phone)
                                   |
                                   v   (single local ACID transaction)
                         [PostgreSQL primary]
                            |-- transactions    (idempotency + state machine)
                            |-- wallets         (ordered FOR UPDATE, balance CHECK)
                            |-- ledger_entries  (append-only DEBIT + CREDIT)
                            |-- outbox_events   (settlement event)

   (asynchronous path)
[Outbox Sweeper] ---> (SELECT ... FOR UPDATE SKIP LOCKED + locked_until lease)
   |
   v
[Kafka 4.0: transactions.settlement (key = wallet_id)] ---> [Settlement Consumer]
                                                               |
                                                               v
                                       [PostgreSQL: transactions PENDING ---> COMPLETED / FAILED]
                                                               |
                                                               v  (on FAILED)
                                              [Reversal transaction + ledger entries]
```

### 3.2 End-to-End Transfer Execution Flow
```text
 1. Client ---> POST /api/v1/transfers {recipientPhoneNumber, amount, currency?}   Authorization: Bearer <JWT>
                Headers: Idempotency-Key (mandatory), X-TID, X-SID
 2. API    ---> validate (amount > 0, scale <= 4, currency ILS (default), phone normalized to E.164 [05XXXXXXXX ---> +9725XXXXXXXX])
 3. Service---> sender wallet = wallet of the JWT user (never from the body); recipient = user by phone ---> 404 naming the phone,
               recipient wallet; same user ---> 422 SELF_TRANSFER_NOT_ALLOWED; replay lookup (source wallet, Idempotency-Key)
 4. Service---> BEGIN transaction
 5. Service---> INSERT transactions (PENDING, idempotency_key, request_hash) ON CONFLICT DO NOTHING
               conflict ---> load existing row: same hash ---> return stored result (200); different hash ---> 409
 6. Service---> SELECT wallets WHERE wallet_id IN (source, target) ORDER BY wallet_id ASC FOR UPDATE
 7. Domain ---> check both wallets exist, source.currency == target.currency ---> else 422 CURRENCY_MISMATCH (rollback)
               then source.balance >= amount ---> else 422 INSUFFICIENT_FUNDS (rollback)
 8. (removed: the Redis daily limit is not part of the flow, see section 5)
 9. Service---> UPDATE wallets (source balance - amount, target balance + amount, version + 1)
10. Service---> INSERT ledger_entries (DEBIT -amount on source, CREDIT +amount on target)
11. Service---> INSERT outbox_events (TRANSFER_CREATED, aggregate_id = source wallet_id)
12. Service---> COMMIT ---> 201 Created {transactionId, status: PENDING}
13. Sweeper---> claim outbox rows (SKIP LOCKED + lease) ---> publish to Kafka (outside any DB transaction) ---> mark PUBLISHED
14. Consumer---> UPDATE transactions SET status = COMPLETED WHERE id = ? AND status = PENDING ---> manual ack
                settlement failure ---> status FAILED + reversal transaction (new ledger entries), never an edit of history
```

### 3.3 Deposit Flow (Differences)
- Entry point: `DepositService.deposit` with a mandatory idempotency key. Since Slice 1 there is no public endpoint; registration calls it with the key `registration-credit:<userId>` (section 11.1).
- Locks only the target `CUSTOMER` wallet (`FOR UPDATE`). The funding wallet (16 deterministic shards, `shard = floorMod(target wallet_id hashCode, 16)`) is debited by the atomic `UPDATE wallets SET balance = balance - :amount, version = version + 1 WHERE wallet_id = :fundingWalletId RETURNING balance`, with no explicit lock and no read-modify-write (section 2.4).
- Transaction order: existence check, idempotency insert (`ON CONFLICT DO NOTHING`), customer wallet lock, customer credit, funding debit, two ledger entries, outbox event, commit. The deferred zero-sum trigger is checked at commit.
- Ledger: `DEBIT` on the funding wallet, `CREDIT` on the customer wallet. Redis is not used.

### 3.4 API Surface
| Method and path | Idempotency | Success | Notable errors |
|---|---|---|---|
| `POST /api/v1/auth/register` `{phoneNumber, fullName, password, timeZone?}` | Natural (`UNIQUE (phone_number)`) | `201` `{userId, phoneNumber, fullName, timeZone, walletId, currency, balance, token, expiresAt}` | `400` (field named, value never echoed), `409 PHONE_ALREADY_REGISTERED`, `503` |
| `POST /api/v1/auth/login` `{phoneNumber, password}` | n/a | `200` `{token, expiresAt}` | `400`, `401 AUTHENTICATION_FAILED` (identical for unknown phone and wrong password) |
| `GET /api/v1/users/me` | n/a | `200` `{userId, phoneNumber, fullName, timeZone}` | `401` |
| `GET /api/v1/users/search?phone=` | n/a | `200` `{userId, fullName, phoneNumber}` | `400`, `404` naming the phone number |
| `GET /api/v1/wallets/me` | n/a | `200` `{walletId, currency, balance}` | `401`, `404` |
| `POST /api/v1/transfers` `{recipientPhoneNumber, amount, currency?}` (sender = JWT user) | `Idempotency-Key` | `201`, `200` replay | `400`, `404` (recipient phone not registered), `409`, `422` (`INSUFFICIENT_FUNDS`, `SELF_TRANSFER_NOT_ALLOWED`, `CURRENCY_MISMATCH`) |
| `GET /api/v1/transactions/{transactionId}` | n/a | `200` (caller owns the source or target wallet) | `404` (missing or not a party: identical) |
| `GET /api/v1/transactions?page&size&from&to&type&status` | n/a | `200` `{items, page, size, totalElements, totalPages}`, newest first; item `{transactionId, occurredAt, amount, currency, transactionType, direction, status, counterparty}`. Optional filters, all combined with AND: `from` / `to` (inclusive ISO-8601 instants on `created_at`), `type` (`DEPOSIT`, `TRANSFER`, `REVERSAL`), `status` (`PENDING`, `COMPLETED`, `FAILED`); totals describe the filtered result | `400` (`page < 0`, `size` outside 1..100, `from` after `to`, malformed instant, unknown `type` or `status`) |
| `POST /api/v1/payment-requests` `{payerPhoneNumber, amount, currency?, note?}` (requester = JWT user) | `Idempotency-Key` | `201`, `200` replay | `400`, `404` (payer phone), `409 IDEMPOTENCY_KEY_REUSED`, `422 SELF_TRANSFER_NOT_ALLOWED` |
| `GET /api/v1/payment-requests?page&size&role&status` | n/a | `200` page of the caller's requests (`role` `INCOMING`/`OUTGOING`/`ALL`) | `400` |
| `POST /api/v1/payment-requests/{requestId}/accept` | `Idempotency-Key` required; replay by state | `200` (`ACCEPTED`, `transactionId`) | `403` (not the payer), `404`, `422 INVALID_STATE_TRANSITION` (rejected), `422 INSUFFICIENT_FUNDS` |
| `POST /api/v1/payment-requests/{requestId}/reject` | idempotent by state | `200` (`REJECTED`) | `403`, `404`, `422 INVALID_STATE_TRANSITION` (accepted) |

Removed: `POST /api/v1/wallets`, `POST /api/v1/wallets/{walletId}/deposits`, `GET /api/v1/wallets/{walletId}` (anyone could read any balance). All endpoints except `/api/v1/auth/**`, API docs, `/actuator/health` and `/actuator/prometheus` need a bearer token; otherwise `401`.

New `ErrorCode` values (closed set, safe messages): `INVALID_STATE_TRANSITION` (422, Slice 3), `AUTHENTICATION_FAILED` (401), `ACCESS_DENIED` (403), `PHONE_ALREADY_REGISTERED` (409), `INSUFFICIENT_FUNDS`, `SELF_TRANSFER_NOT_ALLOWED` (422, replaces `DAILY_LIMIT_EXCEEDED`, which was removed with the Redis limit), `CURRENCY_MISMATCH`, `IDEMPOTENCY_KEY_REQUIRED`, `IDEMPOTENCY_KEY_REUSED`. `CURRENCY_MISMATCH` (422) is raised by the domain rule `TransferRules.requireSameCurrency` with the detail `Cannot transfer between different currencies: source is 'X' and target is 'Y'`; it is dormant while `ILS` is the only supported currency and activates when a second currency is added. They map onto the existing `BusinessRuleException` (422), `ConflictException` (409), and validation (400) families.

### 3.5 Observability & Metrics
- `LogContext` tags: `flow` (`DEPOSIT`, `P2P_TRANSFER`, `OUTBOX_RELAY`, `SETTLEMENT`), `step`, `user_id`, `account_id` (the `wallet_id`), `idempotency_key`, `event_type`.
- Micrometer, bounded tags only: `payments.transfers.total{flow,currency,outcome}`, `payments.transfers.duration{flow,outcome}`, `payments.outbox.pending` (gauge), `payments.outbox.retries.total{outcome}`. No wallet, customer, transaction, or key values in tags.

---

## 4. PostgreSQL Schema Plan (6 Tables)

One Flyway file per table in the `wallet` schema, in dependency order: `V1__user_directory.sql` (replaced `V1__users.sql` in Slice B), `V2__wallets.sql`, `V3__transactions.sql`, `V4__ledger_entries.sql`, `V5__outbox_events.sql`, `V6__payment_requests.sql`. During development, edit the owning file in place (no patch migrations). `spring.jpa.hibernate.ddl-auto=validate`. All timestamps are `TIMESTAMPTZ NOT NULL DEFAULT NOW()`. All money columns are `NUMERIC(19,4)`.

### 4.0 `user_directory` (Slice B; replaced the `users` table in this schema)
Purpose: local read model (projection) of the users owned by identity-service, fed by `UserRegisteredEvent`. It holds no credentials and `wallet` has no database-level dependency on the `identity` schema. The original `users` definition lives on in `identity.users` (section 15).

| Column | Type | Constraints |
|---|---|---|
| `user_id` | `UUID` | `PRIMARY KEY` |
| `phone_number` | `VARCHAR(20)` | `NOT NULL`, `UNIQUE`, `CHECK (phone_number ~ '^\+[1-9][0-9]{7,14}$')` (strict E.164, normalized before insert) |
| `full_name` | `VARCHAR(120)` | `NOT NULL`, `CHECK (length(btrim(full_name)) > 0)` |
| `time_zone` | `VARCHAR(64)` | `NOT NULL` (IANA id; copied onto the wallet) |
| `synced_at` | `TIMESTAMPTZ` | `NOT NULL` (when the projection row was last written) |

Index: `uq_user_directory_phone` serves `WHERE phone_number = ?` (transfer and payment request lookup). No `version` column. Concurrency: `INSERT ... ON CONFLICT (user_id) DO UPDATE` makes redelivery idempotent. `wallets.user_id`, `payment_requests.requester_id` and `payer_id` reference `user_directory(user_id)` locally.

### 4.1 `wallets`
Purpose: current balance per wallet and the lock target.

| Column | Type | Constraints |
|---|---|---|
| `wallet_id` | `UUID` | `PRIMARY KEY` (surrogate, generated by the platform) |
| `user_id` | `UUID` | `NULL REFERENCES users(user_id)`, `UNIQUE`, `CHECK ((wallet_type = 'SYSTEM_FUNDING' AND user_id IS NULL) OR (wallet_type = 'CUSTOMER' AND user_id IS NOT NULL))` (one wallet per user; the 16 funding wallets have no owner) |
| `currency` | `CHAR(3)` | `NOT NULL`, `CHECK (currency = 'ILS')` |
| `wallet_type` | `VARCHAR(20)` | `NOT NULL DEFAULT 'CUSTOMER'`, `CHECK (wallet_type IN ('CUSTOMER','SYSTEM_FUNDING'))` |
| `time_zone` | `VARCHAR(64)` | `NOT NULL DEFAULT 'Asia/Jerusalem'` (IANA zone id, validated by the API, immutable after creation) |
| `balance` | `NUMERIC(19,4)` | `NOT NULL DEFAULT 0`, `CHECK (wallet_type = 'SYSTEM_FUNDING' OR balance >= 0)` |
| `version` | `BIGINT` | `NOT NULL DEFAULT 0` |
| `created_at`, `updated_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT NOW()` |

Constraints and indexes:
- `uq_wallets_user UNIQUE (user_id)`: one wallet per user (PostgreSQL allows many NULLs, so the funding wallets do not collide). Serves `WHERE user_id = ?` for `/wallets/me`.
- The primary key serves `WHERE wallet_id IN (...) ORDER BY wallet_id FOR UPDATE`.
- Funding wallets are seeded by Flyway (`user_id` NULL, deterministic UUIDs `00000000-0000-0000-0000-00000000000<hex(shard)>`).

Locking: pessimistic, ascending `wallet_id`.

### 4.2 `transactions`
Purpose: the business transaction, its idempotency record, and the settlement state machine.

| Column | Type | Constraints |
|---|---|---|
| `transaction_id` | `UUID` | `PRIMARY KEY` |
| `transaction_type` | `VARCHAR(16)` | `NOT NULL`, `CHECK (transaction_type IN ('DEPOSIT','TRANSFER','REVERSAL'))` |
| `status` | `VARCHAR(16)` | `NOT NULL DEFAULT 'PENDING'`, `CHECK (status IN ('PENDING','COMPLETED','FAILED'))` |
| `initiator_wallet_id` | `UUID` | `NOT NULL REFERENCES wallets(wallet_id)` |
| `source_wallet_id` | `UUID` | `NOT NULL REFERENCES wallets(wallet_id)` |
| `target_wallet_id` | `UUID` | `NOT NULL REFERENCES wallets(wallet_id)`, `CHECK (source_wallet_id <> target_wallet_id)` |
| `amount` | `NUMERIC(19,4)` | `NOT NULL`, `CHECK (amount > 0)` |
| `currency` | `CHAR(3)` | `NOT NULL`, `CHECK (currency = 'ILS')` |
| `idempotency_key` | `VARCHAR(64)` | `NOT NULL` |
| `request_hash` | `CHAR(64)` | `NOT NULL` (SHA-256 hex of the canonical request) |
| `reverses_transaction_id` | `UUID` | `NULL REFERENCES transactions(transaction_id)`, `CHECK ((transaction_type = 'REVERSAL') = (reverses_transaction_id IS NOT NULL))` |
| `failure_reason` | `VARCHAR(64)` | `NULL`, `CHECK (status = 'FAILED' OR failure_reason IS NULL)` (closed code, never raw text) |
| `created_at`, `updated_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT NOW()` |
| `version` | `BIGINT` | `NOT NULL DEFAULT 0` |

State machine: `PENDING ---> COMPLETED` or `PENDING ---> FAILED`. Both terminal states are final. Transitions are guarded in SQL by `WHERE status = 'PENDING'`. Rejected requests (insufficient funds, self transfer) roll back and leave no row.

Indexes:
- `uq_transactions_initiator_idem UNIQUE (initiator_wallet_id, idempotency_key)`: serves the duplicate lookup in step 5 of the flow.
- `idx_transactions_pending (created_at) WHERE status = 'PENDING'` (partial): serves the ops query for stuck settlements, `WHERE status = 'PENDING' AND created_at < now() - interval ORDER BY created_at`. It stays tiny because most rows leave `PENDING`.
- `idx_transactions_source_created (source_wallet_id, created_at DESC)` and `idx_transactions_target_created (target_wallet_id, created_at DESC)`: serve the per-wallet history `WHERE source_wallet_id = ? OR target_wallet_id = ? ORDER BY created_at DESC` (PostgreSQL combines them with a BitmapOr). Added in Slice 4.

### 4.3 `ledger_entries`
Purpose: immutable double-entry journal.

| Column | Type | Constraints |
|---|---|---|
| `entry_id` | `BIGINT GENERATED ALWAYS AS IDENTITY` | `PRIMARY KEY` |
| `transaction_id` | `UUID` | `NOT NULL REFERENCES transactions(transaction_id)` |
| `wallet_id` | `UUID` | `NOT NULL REFERENCES wallets(wallet_id)` |
| `entry_type` | `VARCHAR(6)` | `NOT NULL`, `CHECK (entry_type IN ('DEBIT','CREDIT'))` |
| `amount` | `NUMERIC(19,4)` | `NOT NULL`, `CHECK ((entry_type = 'DEBIT' AND amount < 0) OR (entry_type = 'CREDIT' AND amount > 0))` |
| `balance_after` | `NUMERIC(19,4)` | `NOT NULL` (audit snapshot) |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT NOW()` |

Constraints and triggers:
- `uq_ledger_txn_entry_type UNIQUE (transaction_id, entry_type)`: exactly one `DEBIT` and one `CREDIT` per transaction.
- Immutability trigger: `BEFORE UPDATE OR DELETE` raises an exception.
- Zero-sum constraint trigger: `AFTER INSERT ... DEFERRABLE INITIALLY DEFERRED`, checks `SUM(amount) = 0` for the `transaction_id`.

Indexes:
- `idx_ledger_wallet_created (wallet_id, created_at DESC)`: serves the statement and reconciliation query `WHERE wallet_id = ? ORDER BY created_at DESC`.
- The `transaction_id` lookup is served by the leftmost column of `uq_ledger_txn_entry_type`.

### 4.4 `outbox_events`
Purpose: transactional outbox with lease-based claiming.

| Column | Type | Constraints |
|---|---|---|
| `event_id` | `UUID` | `PRIMARY KEY` (the consumer-visible `eventId`) |
| `aggregate_id` | `UUID` | `NOT NULL` (source `wallet_id`, used as the Kafka key) |
| `transaction_id` | `UUID` | `NOT NULL REFERENCES transactions(transaction_id)` |
| `event_type` | `VARCHAR(40)` | `NOT NULL` (`TRANSFER_CREATED`, `DEPOSIT_CREATED`, `REVERSAL_CREATED`) |
| `payload` | `JSONB` | `NOT NULL` |
| `status` | `VARCHAR(12)` | `NOT NULL DEFAULT 'PENDING'`, `CHECK (status IN ('PENDING','PUBLISHED','DEAD'))` |
| `locked_until` | `TIMESTAMPTZ` | `NULL` (lease expiry, doubles as backoff gate) |
| `retry_count` | `INT` | `NOT NULL DEFAULT 0`, `CHECK (retry_count >= 0)` |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT NOW()` |
| `published_at` | `TIMESTAMPTZ` | `NULL`, `CHECK ((status = 'PUBLISHED') = (published_at IS NOT NULL))` |

Index:
- `idx_outbox_claimable (created_at) WHERE status = 'PENDING'` (partial): serves the sweeper claim query `WHERE status = 'PENDING' AND (locked_until IS NULL OR locked_until < now()) ORDER BY created_at LIMIT :batch FOR UPDATE SKIP LOCKED`. Published rows drop out of the index, so it stays small.

Sweeper protocol:
1. Short transaction: select claimable rows with `FOR UPDATE SKIP LOCKED`, then set `locked_until = now() + lease` (default `30 s`), then commit.
2. Publish to Kafka outside any DB transaction (`acks=all`, `enable.idempotence=true`).
3. Success: set `status = 'PUBLISHED'` and `published_at`.
4. Failure: `retry_count + 1` and `locked_until = now() + min(base * 2^retry_count, cap)` (exponential backoff, default `base = 1 s`, `cap = 5 min`).
5. After `max_retries` (default `10`): `status = 'DEAD'`, raise an alert metric.
6. Crash between steps 1 and 3: the lease expires and another sweeper reclaims the row. Duplicate publication is possible (at-least-once) and absorbed by the idempotent consumer.

---

### 4.5 `payment_requests`
Purpose: a payer-directed request for money, with its own idempotency record and a state machine. The transfer it produces is an ordinary `transactions` row linked by `transaction_id`.

| Column | Type | Constraints |
|---|---|---|
| `request_id` | `UUID` | `PRIMARY KEY` |
| `requester_id`, `payer_id` | `UUID` | `NOT NULL REFERENCES users(user_id)`, `CHECK (requester_id <> payer_id)` |
| `amount` | `NUMERIC(19,4)` | `NOT NULL`, `CHECK (amount > 0)` |
| `currency` | `CHAR(3)` | `NOT NULL DEFAULT 'ILS'`, `CHECK (currency = 'ILS')` |
| `note` | `VARCHAR(255)` | `NULL` |
| `status` | `VARCHAR(20)` | `NOT NULL`, `CHECK (status IN ('PENDING','ACCEPTED','REJECTED'))` |
| `transaction_id` | `UUID` | `NULL REFERENCES transactions(transaction_id)`, `CHECK ((status = 'ACCEPTED') = (transaction_id IS NOT NULL))` |
| `idempotency_key` | `VARCHAR(64)` | `NOT NULL` (64, the same cap as `transactions`) |
| `request_hash` | `CHAR(64)` | `NOT NULL` (SHA-256 of payer, amount, currency and note) |
| `version` | `BIGINT` | `NOT NULL DEFAULT 0` |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT NOW()` |
| `resolved_at` | `TIMESTAMPTZ` | `NULL`, `CHECK ((status = 'PENDING') = (resolved_at IS NULL))` |

Indexes and the query each one serves:
- `uq_payment_requests_requester_idempotency UNIQUE (requester_id, idempotency_key)`: `ON CONFLICT DO NOTHING` insert and the replay lookup.
- `idx_payment_requests_payer (payer_id, status, created_at DESC)`: incoming list `WHERE payer_id = ? [AND status = ?] ORDER BY created_at DESC`.
- `idx_payment_requests_requester (requester_id, created_at DESC)`: outgoing list. `role=ALL` uses `payer_id = ? OR requester_id = ?` (BitmapOr).

Concurrency: `SELECT ... FOR UPDATE` on the request row serializes accept and reject; status changes are guarded `UPDATE ... WHERE status = 'PENDING'`.

---

## 5. Redis Velocity and Rate Limiting (TBD)

Status: **not implemented**. Slice 2 removed the Redis daily limit (counter, Lua script, ingress gate, compensation, warmup, circuit breaker, Redis starter and container) because it was never exercised by a real product need. P2P transfers currently have no per-day cap: the only limits are the sender's balance and the per-amount maximum of `Money`.

When velocity or rate limiting is built, the design to start from is:
- Per-wallet outgoing amount per local calendar day (the wallet's own immutable `time_zone`), key `limit:{wallet_id}:{yyyyMMdd}`, integer units of 1/10,000 ILS, TTL 25 h.
- A read-only ingress gate plus an authoritative atomic Lua commit under the source wallet row lock, compensated only on a definitive rollback (an unknown commit outcome must stay over-counted: fail-closed).
- Request-rate limiting for `/auth/login` and `/users/search` (enumeration through the phone-naming 404) as a separate Redis token bucket.
- It would reintroduce `DAILY_LIMIT_EXCEEDED` (422) and a dependency on Redis availability, to be decided then (fail-closed vs fail-open).

---

## 6. Key Architectural Trade-offs

| Decision | Chosen | Alternative | Why chosen | Cost accepted |
|---|---|---|---|---|
| Deadlock prevention | **Ascending `wallet_id` lock ordering** with `SELECT ... FOR UPDATE` | **FIFO queue** per wallet (a serialized command queue or actor) | No cycles are possible. There is no extra infrastructure, no queue to replicate, and latency is a single DB round trip. | Contending transfers on one hot wallet wait on the row lock (about `200 TPS` per wallet ceiling). Lock wait time counts against the latency budget. |
| Async publication | **Outbox Sweeper** with `FOR UPDATE SKIP LOCKED`, `locked_until` lease, and exponential backoff | **Direct Kafka publish** after commit (or inside the transaction) | The business state and the event commit atomically. A Kafka outage cannot lose events or fail transfers, and the sweeper never holds a DB transaction open during network I/O. | Added latency (about 100 ms to seconds) before settlement, a polling load on PostgreSQL, and at-least-once duplicates. |
| Settlement trigger | **Outbox events carry facts** (`TRANSFER_CREATED`). Funds move synchronously and the consumer only confirms settlement. | **Command-sourced consumer**: the API only records a command and a Kafka consumer moves the money | The `p99 < 150 ms` caller gets an authoritative result and a balance that is already correct. No async window exists where a debit is "accepted but not applied". | Settlement failure needs an explicit reversal flow instead of simply never applying the command. |
| Consumer deduplication | **State-machine guard** (`WHERE status = 'PENDING'`) | Separate `processed_events` table | The guard is naturally idempotent, runs in the same transaction, and keeps the schema at 5 tables. | Only valid because each event maps to exactly one terminal transition. A new event type with additive effects would need a dedup table. |
| Ordering | **Kafka key = `wallet_id`**, with per-transaction idempotent handlers | Strict global per-entity ordering | Settlement transitions are independent per `transaction_id`, so they commute. | `SKIP LOCKED` with multiple sweepers can publish two events for one wallet out of order after a retry. This is harmless for the current consumer, but any future order-sensitive consumer would need a sequence number. |
| Idempotency record | **On `transactions`** (`UNIQUE (initiator_wallet_id, idempotency_key)`) | Dedicated `idempotency_keys` table | The key and the financial effect commit atomically. One fewer table and no extra write. | Rejected requests (422) are not cached, so a retry re-executes the validation. Only successful outcomes are replayed. |
| Funding counter-party | **Sharded `SYSTEM_FUNDING` wallets**, exempt from `balance >= 0`, debited by a lock-free atomic `UPDATE ... SET balance = balance - :amount` with no explicit `FOR UPDATE` | A single funding wallet, a one-sided ledger for deposits, or explicit ordered locks on the funding wallet | Keeps every transaction strictly double-entry and zero-sum with all foreign keys intact. No read-modify-write and no early explicit lock, so deposits only contend on the customer wallet and, briefly at the end of the transaction, on one of 16 shards. | The balance constraint is relaxed for system wallets only. The implicit row lock of the `UPDATE` remains until commit, so contention is reduced (16 shards, last statement), not eliminated (section 2.4). |
| Outbox storage | **Dedicated `outbox_events` table** (`FOR UPDATE SKIP LOCKED` claim, `locked_until` lease, `retry_count`, `DEAD` state) | Outbox status columns on `transactions` | Isolates the background polling, lease updates (`locked_until`) and the PostgreSQL MVCC tuple bloat they create from the hot `transactions` OLTP table. Supports several independent domain events per transaction (`1:N`: settlement, notifications, compensating reversals). Published outbox rows can be purged aggressively without touching the immutable financial audit records. Keeps the schema ready for zero-code WAL-based CDC (for example Debezium). | One extra table and one extra insert per transaction (in the same ACID transaction), and a join when an event must be matched to its transaction. |

---

## 7. Decisions (All APPROVED)
1. **APPROVED:** Relax `CHECK (balance >= 0)` for `SYSTEM_FUNDING` wallets only (section 2.1), with 16 deterministic sharded funding wallets kept in `wallets` to preserve foreign keys. Deposits debit them with a lock-free atomic `UPDATE` and never take an explicit `FOR UPDATE` on them (sections 2.4, 3.3, 6).
2. **APPROVED:** Add the immutability trigger and the deferred zero-sum constraint trigger on `ledger_entries` (section 4.3).
3. **SUPERSEDED (Slice 2):** the Redis `Lua` limit commit was removed together with Redis; velocity limiting is TBD (section 5).
4. **APPROVED:** Exempt `POST /wallets` from the `Idempotency-Key` header (natural idempotency).
5. **APPROVED:** Settlement failure produces a `REVERSAL` transaction (section 3.2, step 14).

## 8. Implementation Notes (Milestone 1)
- Ports (`WalletStore`, `TransactionStore`, `LedgerStore`, `OutboxStore`) live in `com.platform.core.domain.port` as pure Java interfaces. `repository` implements them and `service` depends only on the ports. This is how the ArchUnit rule "service must not depend on repository" is satisfied.
- `InvalidRequestException` (HTTP 400) is added as a fifth exception family for input errors (`INVALID_REQUEST`, `IDEMPOTENCY_KEY_REQUIRED`) because domain code may not throw `IllegalArgumentException`.
- (Superseded by Slice 1, section 11.) The reserved customer id prefix is gone: funding wallets have no owner (`user_id` NULL), so no caller can reach one by name.
- `Money` rejects more than 4 decimal places instead of silently rounding, and caps a single amount at 12 integer digits so `NUMERIC(19,4)` can never overflow.

## 9. Implementation Notes (Milestone 2, APPROVED refinements)
- **Replay first:** the transfer flow looks up `(source wallet, Idempotency-Key)` before opening the DB transaction, so a retry of a stored transfer returns `200`. Cost: one indexed read per transfer. (Slice 2: the Redis ingress gate no longer exists.)
- **Metrics:** transfers reuse `payments.transactions.*` with `flow=P2P_TRANSFER`. (The limit counters were removed in Slice 2.)
- **Deferred to Milestone 3:** `GET /api/v1/transactions/{id}`.


## 10. Implementation Notes (Milestone 3, Slice 3A: Outbox Sweeper + Query Endpoint)
- **Claim in one statement:** `WITH candidates AS MATERIALIZED (... FOR UPDATE SKIP LOCKED) UPDATE ... SET locked_until = NOW() + lease RETURNING ...`. Claimed rows are leased and committed before any Kafka I/O. Time comes from the database clock (`NOW()`), so sweeper instances never disagree.
- **Failure accounting:** `retry_count + 1` and `locked_until = NOW() + min(1s * 2^(n-1), 5min)`; the 10th failure sets `status = 'DEAD'`, increments `payments.outbox.dead.total` and logs at ERROR. `DEAD` rows are never claimed again.
- **At-least-once:** if the acknowledgement write fails after a successful publish, the lease expires and the event is republished with the same `event-id` header. The settlement consumer (Slice 3B) deduplicates.
- **Ordering:** unchanged from section 6. Per-wallet order can invert across sweepers after a retry; settlement transitions are independent per transaction.
- **TID propagation:** the request `TID` is stored in `outbox_events.tid` (column added to `V4` in place). The sweeper restores it in the MDC around each send and the producer interceptor writes it to the `TID` header.
- **Kafka client:** `kafka.version` is `4.0.0` in the root `pom.xml`; Spring Boot 3.5.3 manages 3.9.1. The context, the producer, and the existing suite work with 4.0.0. The consumer protocol (`group.protocol: consumer`) is verified in Slice 3B; fallback is `classic`.
- **Producer reliability:** `acks=all`, idempotence on, `max.block.ms=5000`, `request.timeout.ms=5000`, `delivery.timeout.ms=10000`, so an outage fails fast into the retry path instead of blocking a sweep.
- **Test isolation:** the sweeper is disabled in integration contexts (`platform.outbox.sweeper.enabled=false`); one test class enables it and discards its context. Pre-production note: `V4` was edited in place, so a local database created before this change must be recreated (Flyway checksum).
- **Query endpoint:** `GET /api/v1/transactions/{transactionId}` is available. Malformed ids now return `400 INVALID_REQUEST` instead of `500`.
- **400 diagnostics (permanent standard, see `exception-hierarchy/SKILL.md`):** every 400 is logged at WARN and carries a specific `detail` and an `errors` map naming the offending field, header or parameter. Malformed JSON bodies now return 400 instead of 500.


## 11. Implementation Notes (Slice 1: Users, Authentication, Security and Auto-Wallet Onboarding)

### 11.1 Registration (one ACID transaction) (superseded by sections 15 and 16: registration moved to identity-service and wallet creation to the Kafka saga)
```text
POST /api/v1/auth/register {phoneNumber, fullName, password, timeZone?}
  ---> validate: PhoneNumber.of (strip separators, 05XXXXXXXX ---> +9725XXXXXXXX, strict E.164),
       User.requireFullName (1..120), PasswordPolicy (8..72 bytes), Wallet.parseTimeZone
  ---> PasswordHasher.hash (BCrypt 12)                         [outside any DB transaction: never holds a connection]
  ---> BEGIN
         INSERT users ... ON CONFLICT (phone_number) DO NOTHING        0 rows ---> 409 PHONE_ALREADY_REGISTERED (rollback)
         INSERT wallets (user_id, time_zone = user's zone, balance 0)
         DepositService.deposit(wallet, app.wallet.initial-balance, "registration-credit:<userId>")   [skipped when the amount is 0]
            ---> lock wallet, credit, atomic debit of a SYSTEM_FUNDING shard, LedgerPosting (DEBIT -x, CREDIT +x), outbox DEPOSIT_CREATED
       COMMIT                                                   deferred trigger checks SUM(amount) = 0
  ---> TokenIssuer.issue(userId)                                [after commit]
  <--- 201 {userId, phoneNumber, fullName, timeZone, walletId, currency, balance, token, expiresAt}   Cache-Control: no-store
```
A failure of the credit (for example a database error) rolls back the user and the wallet too; the phone number can register again afterwards. Concurrent registrations of one phone block on the unique index; exactly one commits.

### 11.2 Security
- **Stateless JWT (HS256):** `spring-boot-starter-oauth2-resource-server` (Nimbus). Claims: `sub` = user id, `iss`, `iat`, `exp`, `jti`. No phone, name or other personal data. The decoder accepts only HS256, verifies the signature, expiry and issuer, and rejects `alg=none`.
- **Secret handling:** `app.security.jwt.secret` = `${JWT_SECRET:...}`. The checked-in default is a clearly marked development value (at least 256 bits; startup fails below 32 bytes and logs a WARN while it is in use). **Production must inject `JWT_SECRET` from a secret manager** (environment variable or mounted secret); never commit a real secret. `JWT_TTL` (default `1h`) and `JWT_ISSUER` are configurable.
- **Filter chain:** public `/api/v1/auth/**`, `/swagger-ui/**`, `/swagger-ui.html`, `/v3/api-docs/**`, `/actuator/health/**`, `/actuator/prometheus`, `/error`; every other `/api/v1/**` needs authentication; anything else is denied. CSRF, sessions, form login and HTTP Basic are off. `CorrelationFilter` runs first, so security failures carry the request `tid`.
- **Failures as RFC-7807:** `ProblemAuthenticationEntryPoint` (401, `WWW-Authenticate: Bearer`) and `ProblemAccessDeniedHandler` (403) write the same body shape as `GlobalExceptionHandler` (`errorCode`, `tid`) and the same single WARN line. The 401 detail is always `Authentication failed.`: the reason a token failed is never revealed.
- **Passwords:** `BCryptPasswordEncoder(12)` (`app.security.bcrypt-strength`, tests use 4). Login does a dummy BCrypt match when the phone is unknown, so an unknown phone and a wrong password return the same `401` after the same work. The password, its hash and the raw phone never appear in a log line; `HttpDebugLoggingFilter` redacts every body under `/api/v1/auth/` and `/api/v1/users/` and masks `phone=` in query strings. Caveat: with the development SQL bind tracing on (`StatementCreatorUtils` at TRACE) the local console shows the BCrypt hash and the phone as SQL parameters; the password never reaches SQL.
- **Ownership (approved, reshaped in Slice 2):** the transfer sender is always the JWT user: there is no source wallet in the request, so spending from another user's wallet is impossible by construction (the former `403` ownership guard is gone). `GET /transactions/{id}` returns `404` unless the caller owns the source or target wallet, so existence is not revealed.
- **Known gaps (deferred):** no rate limiting on `/auth/login` and `/users/search` (the 404 that names the phone makes enumeration possible), no account lockout, no token revocation or refresh, `405` for a wrong method on a mapped path is still reported as `500` by the catch-all handler.

### 11.3 Observability
- Log tags: `flow` (`USER_REGISTRATION`, `AUTH`), `step`. Phone numbers are logged only masked (`+97250*****67`); `ResourceNotFoundException.userByPhone` carries the full number in the response `detail` but a masked `logDetail()` for the WARN line.
- Metric: `payments.auth.total{operation=REGISTER|LOGIN, outcome=SUCCESS|DUPLICATE|BAD_CREDENTIALS|FAILURE}` (bounded; no phone, user or token tags). The initial credit also counts in `payments.transactions.total{flow=DEPOSIT}`.

### 11.4 Decisions (APPROVED)
6. **APPROVED:** `wallets.user_id` is nullable only for `SYSTEM_FUNDING` wallets, enforced by `ck_wallets_owner`.
7. **APPROVED:** remove `GET /api/v1/wallets/{walletId}`; add ownership guards on transfers and transaction reads.
8. **APPROVED:** `/actuator/health` and `/actuator/prometheus` are unauthenticated.
9. **APPROVED:** strict E.164 regex with local Israeli `05XXXXXXXX` normalization; no phone library.
10. **APPROVED:** JaCoCo gate (80% line, 75% branch) on the business packages `domain`, `service`, `api`, `security` (`mvn verify`; infrastructure adapters are covered by Testcontainers tests but not gated).
11. **APPROVED:** development-only default JWT secret in `application.yml`; production injects `JWT_SECRET`.
- Flyway files were renumbered in place (`users` is now `V1`): a database created before this slice must be recreated (checksum change).

## 12. Slice 2: Transfer by Phone Number, API Packages, Redis Removal (APPROVED)
- **Contract:** `POST /api/v1/transfers {recipientPhoneNumber, amount, currency?}` with a mandatory `Idempotency-Key`. The sender is the JWT subject; `sourceWalletId` and `targetWalletId` are gone from the request. `currency` is optional (default `ILS`); anything else is a `400` because `Money` supports `ILS` only, so `CURRENCY_MISMATCH` (domain rule between the two locked wallets) stays dormant until a second currency exists.
- **Resolution order (no money moves before all of it succeeds):** idempotency key (400) ---> amount and phone (400, phone normalized to E.164) ---> sender wallet of the JWT user (404) ---> recipient user by phone (404 naming the phone, masked in the log line) ---> recipient wallet ---> same wallet (422 `SELF_TRANSFER_NOT_ALLOWED`) ---> replay lookup on `(sender wallet, key)` ---> one ACID transaction (ordered `FOR UPDATE`, `CURRENCY_MISMATCH`, `INSUFFICIENT_FUNDS`, balances, zero-sum ledger, outbox event).
- **Idempotency:** `request_hash` covers the resolved wallet ids, amount and currency, so the same key with another recipient or amount is `409 IDEMPOTENCY_KEY_REUSED`.
- **Redis removed:** the daily limit, `RedisWarmup`, the Lua script, `spring-boot-starter-data-redis`, the Resilience4j circuit-breaker configuration and dependency (its only user), the Redis container in `docker-compose.yml` and in the tests. `Wallet.DEFAULT_ZONE` replaces `DailyLimit.DEFAULT_ZONE`. Trade-off accepted: no per-day cap until section 5 is built.
- **API packages:** `api.controller` (REST controllers), `api.advice` (`GlobalExceptionHandler`), `api.dto`, `api.filter` (`HttpDebugLoggingFilter`), `api.security` (`CurrentUser`, `Problem*` security handlers). Pinned by `ArchitectureTest`.
- **Tests:** fast `TransferServiceTest` (mocked ports, 13 cases); the Testcontainers tests were adapted in this slice and run GREEN in the `mvn verify` after Slice 4.

## 13. Slices 3 and 4: Payment Requests and Transaction History (APPROVED)

### 13.1 Payment request lifecycle
```text
 requester ---> POST /payment-requests {payerPhoneNumber, amount, note?}  Idempotency-Key
                 payer = user by phone (404 naming the phone) ; payer == requester ---> 422 SELF_TRANSFER_NOT_ALLOWED
                 replay on (requester_id, key): same SHA-256 ---> 200 | different ---> 409 IDEMPOTENCY_KEY_REUSED
                 INSERT status PENDING ---> 201

 payer     ---> POST /payment-requests/{id}/accept   Idempotency-Key (required)
                 BEGIN
                   SELECT payment_requests ... FOR UPDATE            404 if missing
                   caller != payer                                    403 ACCESS_DENIED
                   ACCEPTED                                           ---> COMMIT, 200 replay (no second transfer)
                   REJECTED                                           ---> 422 INVALID_STATE_TRANSITION
                   TransferExecutor (payer ---> requester, key "payment-request:<id>"):
                     INSERT transactions ON CONFLICT DO NOTHING ; SELECT wallets ... ORDER BY wallet_id FOR UPDATE ;
                     CURRENCY_MISMATCH / INSUFFICIENT_FUNDS ---> ROLLBACK (request stays PENDING) ;
                     UPDATE wallets x2 ; INSERT ledger_entries x2 (zero-sum) ; INSERT outbox_events (TRANSFER_CREATED)
                   UPDATE payment_requests SET status = 'ACCEPTED', transaction_id = ?, resolved_at = NOW() WHERE status = 'PENDING'
                 COMMIT ---> 200

 payer     ---> POST /payment-requests/{id}/reject
                 BEGIN ; FOR UPDATE ; 403 if not the payer ;
                 REJECTED ---> 200 replay | ACCEPTED ---> 422 INVALID_STATE_TRANSITION | PENDING ---> REJECTED ---> 200
```

### 13.2 Decisions
1. **One shared money mover:** `TransferExecutor` is used by `TransferService` and by accept, so a payment request transfer has exactly the invariants of a direct transfer (ordered locks, zero-sum ledger, outbox). Accept is not a second implementation.
2. **Lock order:** request row first, then both wallets in ascending `wallet_id`. Only payment request flows lock a request row, and they always do it first, so no wait-for cycle can form with transfers, deposits or settlement.
3. **Replay of accept by state, not by key:** the request has one `idempotency_key` column (the creator's). The accept header is validated (required, at most 64 characters) but the replay is decided by the locked status: `ACCEPTED` returns the stored result. Money cannot move twice because the transfer key is the deterministic `payment-request:<requestId>` and the status check runs under the row lock. Rejected accepts are not cached, so a retry after `INSUFFICIENT_FUNDS` can succeed after the payer tops up.
4. **Authorization:** only the payer can accept or reject (`403`), checked after the row lock and before anything is read or written. The requester, the payer and every caller identity come from the JWT, never from the body. A missing request is `404`; a request of strangers is `403`, because the 128-bit id is unguessable and the spec asks for `403`.
5. **Idempotency key length stays 64** (same validator and column size as `transactions`) instead of the originally proposed 128.
6. **Migration number:** `V6__payment_requests.sql` (`V5` is the outbox).

### 13.3 Transaction history
- `GET /api/v1/transactions?page=0&size=20[&from=][&to=][&type=][&status=]`, `size` 1..100, offset pagination, `ORDER BY created_at DESC, transaction_id DESC` (the id breaks ties so pages are stable).
- **Filters (Slice 5):** every criterion is optional and they combine with AND. `from` and `to` are inclusive bounds on `created_at` (`>=` and `<=`); `from == to` selects one instant; only `from` or only `to` is allowed; `from` after `to` is `400 INVALID_REQUEST` naming `from`, raised by `TransactionHistoryFilter.of` before any query. `type` and `status` are closed enums, so an unknown value is a `400` from the type-mismatch diagnostics, never SQL text. The SQL parenthesizes the wallet condition `(source_wallet_id = ? OR target_wallet_id = ?)` so the extra `AND` terms constrain both sides, binds every value as a parameter, and uses the same `WHERE` for the `COUNT(*)`, so `totalElements` and `totalPages` describe the filtered result. The existing `(source|target_wallet_id, created_at DESC)` indexes serve the range; no schema change.
- The wallet is the caller's own; there is no wallet parameter. Direction: the caller's wallet is the source then `OUTGOING`; else the source is a `SYSTEM_FUNDING` wallet then `SYSTEM_CREDIT` (deposits and the registration credit, `counterparty` is `null`); else `INCOMING`. The counterparty phone and name come from the other wallet's owner.
- Accepted limitation: offset pagination degrades on very deep pages and can shift while rows are added; cursor (keyset) pagination is TBD (README section 9).

### 13.4 Observability and metrics
- Logs: `flow=PAYMENT_REQUEST`, `step` in `CREATE`, `ACCEPT`, `REJECT`, `STATE_LOCK`, `ACCEPT_TRANSFER`; DEBUG checkpoints for each gate decision; phone numbers masked.
- Metric: `payments.payment_requests.total{operation=CREATE|ACCEPT|REJECT|LIST, outcome}` (closed enums). An accepted request also increments `payments.transactions.total{flow=P2P_TRANSFER}`.

### 13.5 Verification status
- Fast unit tests GREEN (213 in `core-service`): `PaymentRequestServiceTest`, `PaymentRequestStatusTest`, `TransactionDirectionTest`, `TransactionHistoryServiceTest`, plus the unchanged `TransferServiceTest` after the `TransferExecutor` extraction.
- `PaymentRequestApiIntegrationTest` and `TransactionHistoryApiIntegrationTest` (including 8 concurrent accepts producing one transfer) ran GREEN in `mvn verify` (2026-12-21: 368 core-service tests, 0 failures, JaCoCo gate met).

## 14. What Should Improve (TBD)

Not implemented. The full list lives in `README.md` section 9 (TLS/SSL termination, SMS OTP, refresh token rotation, Redis velocity and rate limiting (section 5 above), cursor pagination, payment request expiry, and more). The architectural items below affect the design in this document:

- **Microservices Decomposition with Database-per-Service (Identity and Wallet split done in Slices A and B, sections 15 and 16; the remaining Payment Requests and Notifications services are still TBD):** Evolve the current Modular Monolith into independently deployable bounded-context microservices (**Identity & User Service**, **Wallet & Core Ledger Service**, **Payment Requests Service**, and **Notifications Service**), where each microservice owns its own isolated database schema (strictly no shared tables or cross-service joins) and coordinates cross-service workflows asynchronously via domain events over Kafka (Saga pattern) instead of distributed 2PC transactions.
- **Unified API Gateway (e.g., Spring Cloud Gateway / Envoy):** Expose a single external entry point routing `/api/v1/auth/**` & `/api/v1/users/**` to `identity-service` (`8081`), `/api/v1/wallets/**`, `/api/v1/transfers/**` & `/api/v1/payment-requests/**` to `wallet-service` (`8080`), and `/api/v1/transactions/**` to `history-service` (`8082`), centralizing TLS termination, JWT edge validation, distributed rate limiting, and aggregated OpenAPI/Swagger documentation.
- **Denormalized Transaction History Read Model (CQRS):** Maintain a dedicated, single-table flattened read projection (`transaction_history_view`) populated asynchronously via Kafka consumers, eliminating multi-table `JOIN` overhead across `transactions`, `wallets`, and `users` and maximizing read throughput at high scale.

---

## 15. Microservices Split, Slice A: `identity-service` and the User Provisioning Saga (APPROVED)

1. **Scope:** a new module `identity-service` (port 8081) owns registration, login, `/users/me` and `/users/search` and the PostgreSQL schema `identity` (`users`, `outbox_events`; database-per-service on a shared server, Flyway confined to that schema). `core-service` is untouched in this slice.
2. **Saga (choreography, no distributed transaction):**
```text
 register ---> [ users(PROVISIONING) + outbox(USER_REGISTERED) ]  one local ACID transaction
          ---> sweeper ---> Kafka identity.users.events ---> wallet side creates the wallet (Slice B)
          <--- Kafka wallet.lifecycle.events (WalletProvisionedEvent) <--- wallet side
          ---> UPDATE users SET status='ACTIVE' WHERE status='PROVISIONING'   (idempotent)
```
3. **Consistency:** the user and the event commit together (transactional outbox); delivery is at-least-once; activation is a guarded `UPDATE`, so redelivery and unknown users are acknowledged no-ops. A `PROVISIONING` user can log in and watch `GET /api/v1/users/me` change to `ACTIVE`.
4. **Authentication across services:** both services share `JWT_SECRET` and `JWT_ISSUER` (`bit-p2p-app`) with HS256, so one token works on both. Duplicating the domain code (phone, password policy, exceptions) instead of a shared library is deliberate: only `logs-observability` is shared.
5. **TBD:** RS256 with a JWKS endpoint so the signing key is never shared; a compensation path for a user stuck in `PROVISIONING`. (The wallet-side consumer and producer and the removal of the duplicated `users` table from `core-service` were delivered in Slice B, section 16.)

---

## 16. Microservices Split, Slice B: `core-service` as the Wallet Service (APPROVED)

1. **Scope:** `core-service` now owns only the PostgreSQL schema `wallet` (`user_directory`, `wallets`, `transactions`, `ledger_entries`, `outbox_events`, `payment_requests`; Flyway `schemas=wallet`, `default-schema=wallet`, own `flyway_schema_history`) and no longer has registration, login, user endpoints, password hashing or token issuing (`AuthController`, `UserController`, `RegistrationService`, `AuthService`, `UserService`, `BcryptPasswordHasher` and `JwtTokenIssuer` were removed). It keeps JWT validation as an OAuth2 resource server (`JwtDecoder` with the shared `JWT_SECRET` and `JWT_ISSUER`).
2. **No cross-schema dependency:** the `users` table and every `REFERENCES users(...)` are gone. A local read model `wallet.user_directory (user_id PK, phone_number UNIQUE, full_name, time_zone, synced_at)` is referenced by `wallets.user_id` and `payment_requests.requester_id` / `payer_id`. All runtime SQL is qualified `wallet.<table>` (JPA: `@Table(schema = "wallet")`), and the ledger trigger function qualifies its table, so nothing relies on `search_path`. `outbox_events.transaction_id` became nullable because `WALLET_PROVISIONED` is not a ledger event.
3. **Provisioning saga, wallet side (choreography, at-least-once, idempotent):**
```text
 [Kafka identity.users.events] UserRegisteredEvent {userId, phoneNumber, fullName, timeZone}
   ---> UserEventsConsumer ---> WalletProvisioningService.provision      ONE ACID transaction:
          upsert wallet.user_directory                                   (ON CONFLICT (user_id) DO UPDATE)
          INSERT wallet.wallets CUSTOMER ILS (zone from the event)       (ON CONFLICT (user_id) DO NOTHING: 0 rows = redelivery, stop here)
          DepositService.deposit(app.wallet.initial-balance)             SYSTEM_FUNDING --- DEBIT/CREDIT ---> wallet, key registration-credit:<userId>
          INSERT wallet.outbox_events WALLET_PROVISIONED {userId, walletId, provisionedAt}
        COMMIT ---> ack the Kafka offset
   ---> OutboxSweeper ---> [Kafka wallet.lifecycle.events] key = userId  ---> identity: users.status PROVISIONING ---> ACTIVE
```
4. **Failure handling:** a crash before the commit leaves nothing behind and Kafka redelivers; a crash after the commit but before the ack redelivers an event that finds the wallet and does nothing; an unreadable or invalid event is not acknowledged, retried three times (500 ms doubling) and dead-lettered to `identity.users.events.dlt`. The outbox sweeper routes by event type (`WALLET_PROVISIONED` to `wallet.lifecycle.events`, ledger events to `transactions.settlement`).
5. **User-visible behavior:** between registration and provisioning (normally well under two seconds) a valid token gets `404 RESOURCE_NOT_FOUND` ("Wallet of user <id> was not found.", `ResourceNotFoundException.walletOfUser`) from `GET /api/v1/wallets/me`, `POST /api/v1/transfers` (sender side) and `POST /api/v1/payment-requests` (requester side); no extra state is invented to hide the window.
6. **Trade-offs:** eventual consistency instead of a distributed transaction; a duplicated phone-number projection (the price of no cross-service joins); a shared HS256 secret until RS256/JWKS. A user whose event is dead-lettered stays `PROVISIONING` until an operator replays it (no replay tooling yet).
7. **Observability:** `flow=WALLET_PROVISIONING` with `step` `CONSUME` and `PROVISION`, metric `payments.wallet.provisioning.total{outcome=PROVISIONED|ALREADY_PROVISIONED|FAILURE}`, and the original `TID` restored from the Kafka headers.
8. **Verification status:** the fast unit tests are GREEN (`mvn test -Dtest="*Test,!*IntegrationTest" -Djacoco.skip=true`). The integration tests were updated for the `wallet` schema (qualified SQL, `user_directory` fixtures, test-side token minting) and a `WalletProvisioningIntegrationTest` was added, but they have **not been run**; `mvn verify` is the pending final gate. A local database created before this slice must be recreated (`docker compose down -v`) because the migrations were edited in place.
## 17. Microservices Split, Slice C: `history-service` and the CQRS Read Model (APPROVED)

Goal: serve the transaction history without the multi-table `JOIN` over `transactions`, `wallets` and `user_directory`, without touching the ledger's locks, and without a synchronous call between services.

```text
core-service (wallet schema)                         Kafka                               history-service (history schema)
 state change (deposit, transfer, settlement)
  ---> wallet.outbox_events (same ACID tx)
  ---> OutboxSweeper ------------------------> transactions.lifecycle.events -------> HistoryProjectorConsumer
        key = OWNER wallet_id                  (6 partitions, per-wallet order)        ---> INSERT ... ON CONFLICT DO UPDATE
                                                      |  3 retries                           WHERE status = 'PENDING'
                                                      +--> transactions.lifecycle.events.dlt   ---> history.transaction_history_view
                                                                                          GET /api/v1/transactions[/{id}]  (zero joins, zero locks)
```

**Decisions (APPROVED):**
1. **Two projection events per transfer,** one per wallet, each keyed by its own `wallet_id`: the sender's row is `OUTGOING`, the recipient's row is `INCOMING`. A single event keyed by the sender could not give the recipient a strictly ordered stream. A deposit yields one `SYSTEM_CREDIT` event (the funding wallet has no history).
2. **The recipient sees `INCOMING` `PENDING` immediately** when the transfer is created; it turns `COMPLETED` or `FAILED` when settlement finishes. A rejected transfer also announces its compensating `REVERSAL` (`COMPLETED`, `reverses_transaction_id` set) to both wallets.
3. **No backfill:** local data is disposable. Replaying the event history into the read model is TBD (README section 9).
4. **Denormalized at write time:** the event carries `ownerUserId` and the counterparty (`counterpartyUserId`, `counterpartyPhone`, `counterpartyFullName`), resolved by `HistoryEventPublisher` from `wallet.user_directory` inside the same transaction as the state change. `history-service` never calls back and has no cross-schema key. The row is a snapshot: a later change of a user's name is not rewritten (TBD).
5. **Idempotent, order-safe upsert:** `INSERT ... ON CONFLICT (owner_wallet_id, transaction_id) DO UPDATE ... WHERE status = 'PENDING'`. A redelivered or stale `PENDING` event can never overwrite `COMPLETED` or `FAILED`, and a terminal row never changes again. The guard is one atomic statement, so it needs no lock and no read-before-write. Only `status`, `failure_reason` and the counterparty columns are updated; amount, time, type and direction are immutable.
6. **Delivery:** manual acknowledgment after the upsert; a database error is retried 3 times with exponential backoff and then dead-lettered with the same key; an unreadable payload is dead-lettered immediately. Payloads are never logged (they carry a name and a phone number).
7. **Eventual consistency is accepted** for reads (usually well under a second). The money path is unaffected: a projector outage never blocks transfers, events simply queue in the outbox and Kafka.
8. **Read API moved** from `core-service` to `history-service` (port 8082), same contract; `GET /api/v1/transactions/{id}` now returns the history shape (adds `counterparty`, `failureReason`, `reversesTransactionId`; the source and target wallet ids are no longer exposed). A user without a wallet now gets an empty page instead of `404`. The caller's own rows only; a foreign and an unknown id share one `404`.
9. **Spring Data over raw SQL (CLAUDE.md rule 12):** the only SQL is in `HistoryViewRepository` (`@Query` with named parameters; native only for the upsert). The optional filters are `(CAST(:p AS type) IS NULL OR column = :p)` in one query; if the planner ever picks a poor generic plan for it, split into per-filter queries.

**Schema:** `history.transaction_history_view` (`V1__history_view.sql`): `owner_user_id`, `owner_wallet_id`, `transaction_id`, `occurred_at`, `amount NUMERIC(19,4)`, `currency CHAR(3)`, `transaction_type`, `direction`, `status`, `counterparty_user_id`, `counterparty_phone`, `counterparty_full_name`, `failure_reason`, `reverses_transaction_id`; primary key `(owner_wallet_id, transaction_id)`; indexes `(owner_user_id, occurred_at DESC, transaction_id DESC)` and `(owner_user_id, transaction_type, status, occurred_at DESC)`; CHECK constraints for the closed enums; no foreign key.

**Observability:** logs `flow=HISTORY_PROJECTION`, `step=CONSUME|UPSERT`, DEBUG checkpoints on every event; metrics `history.projection.total{outcome=APPLIED|IGNORED}` and `history.query.duration{endpoint=LIST|GET}`.

**Verification status:** `mvn verify` GREEN on 2026-12-22 for all four modules (Testcontainers integration tests and the JaCoCo gates: `history-service` 129 tests, `core-service` 364, `identity-service` 156, `logs-observability` 6). `HistoryProjectionIntegrationTest` confirmed the Spring Data JDBC upsert state guard, the filtered page query, the Kafka projector and the dead-letter path against real PostgreSQL and Kafka.


## 18. Microservices Split, Slice D: Spring Data Repositories and Clean Code (APPROVED)

1. **Scope:** `identity-service` and `core-service` no longer use `JdbcTemplate` anywhere in production code. Each port keeps its interface in `domain.port`; the `*StoreAdapter` classes are now thin translators (domain object to row, `Instant` to UTC `OffsetDateTime`, `CHAR` columns trimmed) over Spring Data repositories. The topology is unchanged: `identity-service:8081` (schema `identity`), `wallet-service` = `core-service:8080` (schema `wallet`), `history-service:8082` (schema `history`).
2. **Technology choice:** the same pattern as `history-service` (section 17): Spring Data JDBC `Repository<Row, Id>` interfaces, with `\@Table` record rows, derived finders for simple lookups and `\@Query` with named parameters (`:paramName`) for everything else. `\@Modifying` statements return the affected row count and the adapter turns "exactly one row" into the boolean the port promises (guarded `UPDATE ... WHERE status = 'PENDING'`, `INSERT ... ON CONFLICT DO NOTHING`). `core-service` keeps Spring Data JPA for wallets (`\@Version`, `PESSIMISTIC_WRITE`, ordered multi-wallet lock), and now also runs the wallet `ON CONFLICT` insert and the funding-wallet debit as `\@Modifying` native queries there. Both Spring Data modules coexist: repositories are assigned by their domain type (`\@Entity` to JPA, `\@Table` to JDBC) and share the one `JpaTransactionManager`, so a service transaction spans both.
3. **Repositories and rows:** `core-service`: `TransactionRepository`, `LedgerEntryRepository` (insert only: the ledger is append-only), `PaymentRequestRepository`, `OutboxEventRepository`, `UserDirectoryRepository`, `WalletJpaRepository`. `identity-service`: `UserRepository`, `OutboxEventRepository`.
4. **Behavior changes that look like refactoring but are not 1:1:** (a) `debitFundingWallet` was one `UPDATE ... RETURNING balance`; it is now a guarded `UPDATE` (which takes the row lock) followed by a `SELECT balance` in the same transaction, which returns the same post-debit value because the lock is held. (b) The payment request page query used a dynamically built `WHERE`; it is now one static query with `includeIncoming` / `includeOutgoing` flags (`ALL` sets both) and a nullable `status`. (c) The outbox `recordFailure` decision (`DEAD` or backoff) moved from SQL-adjacent code into the adapter calling `markDead` or `scheduleRetry` after `lockProgress` (`SELECT ... FOR UPDATE`); the sequence is the same.
5. **Clean code:** compound conditions in `identity-service`, `core-service` and `logs-observability` were extracted into named booleans (`isShardOutOfRange`, `isForeignEventType`, `isOverdrawnCustomer`, ...), and cryptic names (`tx`, `r`, `w`, `t`, `c`, `i`, `o`) replaced by domain names. `history-service` already followed the rule.
6. **Observability:** unchanged. SQL is still visible at DEBUG through the `JdbcTemplate` and `StatementCreatorUtils` loggers because Spring Data JDBC runs on `NamedParameterJdbcTemplate`.
7. **Verification status:** the fast unit tests (`mvn test -Dtest="*Test,!*IntegrationTest" -Djacoco.skip=true`) are GREEN for all four modules, including the ArchUnit layer rules. `mvn clean verify` is also GREEN (2026-12-22, BUILD SUCCESS): the Testcontainers integration tests executed the new SQL against PostgreSQL and Kafka (`core-service` 364 tests, `identity-service` 156, `history-service` 129, `logs-observability` 6) and every JaCoCo gate was met.

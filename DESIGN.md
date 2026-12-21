# System Design Blueprint

Single-currency (`ILS`) P2P payment app: phone-number registration with an automatic funded wallet, stateless JWT authentication, peer-to-peer (P2P) transfers between owned wallets, and asynchronous settlement.

Modules: `logs-observability` (correlation and structured logging starter) and `core-service` (domain, service, repository, messaging, api, config).

---

## 1. System Goals, Scale & CAP Theorem Positioning

### 1.1 Functional Scope
| Capability | Description |
|---|---|
| User onboarding | `POST /api/v1/auth/register` creates a user (phone number, name, BCrypt password hash) and its one `ILS` wallet, and credits `app.wallet.initial-balance` (default `1,000.0000`) from a `SYSTEM_FUNDING` wallet, all in one ACID transaction. No KYC, no wallet closure. |
| Authentication | Stateless JWT (`HS256`) from register or login. Every `/api/v1` endpoint except `/api/v1/auth/**` needs `Authorization: Bearer <token>`. A user only spends from their own wallet and only reads transactions they are a party to. |
| Deposit (internal) | `DepositService` credits a customer wallet from a system funding wallet. It has no public endpoint any more: its only callers are registration (initial credit) and tests. Requires an idempotency key. |
| P2P transfer | Synchronously moves `ILS` between two customer wallets with double-entry ledger postings. Requires `Idempotency-Key`. |
| Async settlement | A transactional outbox relays a settlement event to Kafka 4.0. A consumer moves the transaction from `PENDING` to `COMPLETED` (or `FAILED` with reversal). |

Out of scope: multi-currency, FX, withdrawals, wallet closure, roles and refresh tokens, rate limiting, transaction history API, card or bank rails (settlement is simulated by an internal consumer).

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
| Redis ingress gate (read-only, 20 ms client timeout) | 5 ms |
| Connection acquire | 5 ms |
| DB transaction: idempotency insert, ordered `FOR UPDATE`, Redis Lua commit, updates, inserts, commit | 60 ms |
| Serialization and response | 5 ms |
| Slack for GC, contention, and network | 70 ms |

### 1.5 CAP Positioning
| Concern | Choice | Mechanism | Behavior under failure |
|---|---|---|---|
| Wallet balances, ledger, transaction state | **CP**: strong consistency, fail-closed | PostgreSQL ACID, single primary, `SELECT ... FOR UPDATE` | If the primary is unreachable or failing over, writes return `503`. The system never accepts a write it cannot durably commit. |
| Daily limit counter | Fail-closed on unavailability | Redis atomic Lua | If Redis is unreachable, transfers return `503 EXTERNAL_DEPENDENCY_UNAVAILABLE`. A limit that cannot be checked is treated as exceeded. |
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
- No separate `idempotency_keys` table is used. The `transactions` row is the idempotency record, which keeps the design at 5 tables and makes the key and the financial effect commit atomically.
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
                         [TransferService]  ---> [Redis: daily limit gate (read-only)]
                                   |
                                   v   (single local ACID transaction)
                         [PostgreSQL primary]
                            |-- transactions    (idempotency + state machine)
                            |-- wallets         (ordered FOR UPDATE, balance CHECK)
                            |-- ledger_entries  (append-only DEBIT + CREDIT)
                            |-- outbox_events   (settlement event)
                                   |
                                   v   (inside the lock, before commit)
                         [Redis: Lua atomic limit commit]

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
 1. Client ---> POST /api/v1/transfers {sourceWalletId, targetWalletId, amount}
                Headers: Idempotency-Key (mandatory), X-TID, X-SID
 2. API    ---> validate (amount > 0, scale <= 4, currency ILS, source != target)
 3. API    ---> Redis ingress gate: read source wallet time_zone (no lock), then GET limit:{source}:{yyyyMMdd in that zone};
               if used + amount > 5,000.0000 ---> 422 DAILY_LIMIT_EXCEEDED
               (read-only, no DB lock held; Redis down ---> 503)
 4. Service---> BEGIN transaction
 5. Service---> INSERT transactions (PENDING, idempotency_key, request_hash) ON CONFLICT DO NOTHING
               conflict ---> load existing row: same hash ---> return stored result (200); different hash ---> 409
 6. Service---> SELECT wallets WHERE wallet_id IN (source, target) ORDER BY wallet_id ASC FOR UPDATE
 7. Domain ---> check both wallets exist, source.currency == target.currency ---> else 422 CURRENCY_MISMATCH (rollback)
               then source.balance >= amount ---> else 422 INSUFFICIENT_FUNDS (rollback)
 8. Service---> Redis Lua commit, key built with the locked source wallet's time_zone (authoritative limit decision)
               limit exceeded ---> 422 DAILY_LIMIT_EXCEEDED (rollback)
 9. Service---> UPDATE wallets (source balance - amount, target balance + amount, version + 1)
10. Service---> INSERT ledger_entries (DEBIT -amount on source, CREDIT +amount on target)
11. Service---> INSERT outbox_events (TRANSFER_CREATED, aggregate_id = source wallet_id)
12. Service---> COMMIT ---> 201 Created {transactionId, status: PENDING}
               definitive rollback after step 8 ---> compensation: Redis DECRBY (section 5.5)
13. Sweeper---> claim outbox rows (SKIP LOCKED + lease) ---> publish to Kafka (outside any DB transaction) ---> mark PUBLISHED
14. Consumer---> UPDATE transactions SET status = COMPLETED WHERE id = ? AND status = PENDING ---> manual ack
                settlement failure ---> status FAILED + reversal transaction (new ledger entries), never an edit of history
```

### 3.3 Deposit Flow (Differences)
- Entry point: `DepositService.deposit` with a mandatory idempotency key. Since Slice 1 there is no public endpoint; registration calls it with the key `registration-credit:<userId>` (section 11.1).
- Locks only the target `CUSTOMER` wallet (`FOR UPDATE`). The funding wallet (16 deterministic shards, `shard = floorMod(target wallet_id hashCode, 16)`) is debited by the atomic `UPDATE wallets SET balance = balance - :amount, version = version + 1 WHERE wallet_id = :fundingWalletId RETURNING balance`, with no explicit lock and no read-modify-write (section 2.4).
- Transaction order: existence check, idempotency insert (`ON CONFLICT DO NOTHING`), customer wallet lock, customer credit, funding debit, two ledger entries, outbox event, commit. The deferred zero-sum trigger is checked at commit.
- Ledger: `DEBIT` on the funding wallet, `CREDIT` on the customer wallet. Deposits do not count toward the daily limit and skip Redis.

### 3.4 API Surface
| Method and path | Idempotency | Success | Notable errors |
|---|---|---|---|
| `POST /api/v1/auth/register` `{phoneNumber, fullName, password, timeZone?}` | Natural (`UNIQUE (phone_number)`) | `201` `{userId, phoneNumber, fullName, timeZone, walletId, currency, balance, token, expiresAt}` | `400` (field named, value never echoed), `409 PHONE_ALREADY_REGISTERED`, `503` |
| `POST /api/v1/auth/login` `{phoneNumber, password}` | n/a | `200` `{token, expiresAt}` | `400`, `401 AUTHENTICATION_FAILED` (identical for unknown phone and wrong password) |
| `GET /api/v1/users/me` | n/a | `200` `{userId, phoneNumber, fullName, timeZone}` | `401` |
| `GET /api/v1/users/search?phone=` | n/a | `200` `{userId, fullName, phoneNumber}` | `400`, `404` naming the phone number |
| `GET /api/v1/wallets/me` | n/a | `200` `{walletId, currency, balance}` | `401`, `404` |
| `POST /api/v1/transfers` | `Idempotency-Key` | `201`, `200` replay | `400`, `403` (source wallet is not the caller's), `404`, `409`, `422` (insufficient funds, daily limit, currency mismatch), `503` |
| `GET /api/v1/transactions/{transactionId}` | n/a | `200` (caller owns the source or target wallet) | `404` (missing or not a party: identical) |

Removed: `POST /api/v1/wallets`, `POST /api/v1/wallets/{walletId}/deposits`, `GET /api/v1/wallets/{walletId}` (anyone could read any balance). All endpoints except `/api/v1/auth/**`, API docs, `/actuator/health` and `/actuator/prometheus` need a bearer token; otherwise `401`.

New `ErrorCode` values (closed set, safe messages): `AUTHENTICATION_FAILED` (401), `ACCESS_DENIED` (403), `PHONE_ALREADY_REGISTERED` (409), `INSUFFICIENT_FUNDS`, `DAILY_LIMIT_EXCEEDED`, `CURRENCY_MISMATCH`, `IDEMPOTENCY_KEY_REQUIRED`, `IDEMPOTENCY_KEY_REUSED`. `CURRENCY_MISMATCH` (422) is raised by the domain rule `TransferRules.requireSameCurrency` with the detail `Cannot transfer between different currencies: source is 'X' and target is 'Y'`; it is dormant while `ILS` is the only supported currency and activates when a second currency is added. They map onto the existing `BusinessRuleException` (422), `ConflictException` (409), and validation (400) families.

### 3.5 Observability & Metrics
- `LogContext` tags: `flow` (`DEPOSIT`, `P2P_TRANSFER`, `OUTBOX_RELAY`, `SETTLEMENT`), `step`, `user_id`, `account_id` (the `wallet_id`), `idempotency_key`, `event_type`.
- Micrometer, bounded tags only: `payments.transfers.total{flow,currency,outcome}`, `payments.transfers.duration{flow,outcome}`, `payments.limit.compensation.total{outcome}`, `payments.outbox.pending` (gauge), `payments.outbox.retries.total{outcome}`. No wallet, customer, transaction, or key values in tags.

---

## 4. PostgreSQL Schema Plan (5 Tables)

One Flyway file per table, in dependency order: `V1__users.sql`, `V2__wallets.sql`, `V3__transactions.sql`, `V4__ledger_entries.sql`, `V5__outbox_events.sql`. During development, edit the owning file in place (no patch migrations). `spring.jpa.hibernate.ddl-auto=validate`. All timestamps are `TIMESTAMPTZ NOT NULL DEFAULT NOW()`. All money columns are `NUMERIC(19,4)`.

### 4.0 `users`
Purpose: identity and credentials; the login identifier is the phone number.

| Column | Type | Constraints |
|---|---|---|
| `user_id` | `UUID` | `PRIMARY KEY` |
| `phone_number` | `VARCHAR(20)` | `NOT NULL`, `UNIQUE`, `CHECK (phone_number ~ '^\+[1-9][0-9]{7,14}$')` (strict E.164, normalized before insert) |
| `full_name` | `VARCHAR(120)` | `NOT NULL`, `CHECK (length(btrim(full_name)) > 0)` |
| `password_hash` | `VARCHAR(255)` | `NOT NULL` (BCrypt, cost 12; never exposed in a DTO, log or `toString`) |
| `time_zone` | `VARCHAR(64)` | `NOT NULL DEFAULT 'Asia/Jerusalem'` (IANA id) |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT NOW()` |

Index: `uq_users_phone` serves `WHERE phone_number = ?` (login, search, duplicate guard). Insert-only in this slice, so there is no `version` column. Concurrency: `INSERT ... ON CONFLICT (phone_number) DO NOTHING`.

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

State machine: `PENDING ---> COMPLETED` or `PENDING ---> FAILED`. Both terminal states are final. Transitions are guarded in SQL by `WHERE status = 'PENDING'`. Rejected requests (insufficient funds, limit exceeded) roll back and leave no row.

Indexes:
- `uq_transactions_initiator_idem UNIQUE (initiator_wallet_id, idempotency_key)`: serves the duplicate lookup in step 5 of the flow.
- `idx_transactions_pending (created_at) WHERE status = 'PENDING'` (partial): serves the ops query for stuck settlements, `WHERE status = 'PENDING' AND created_at < now() - interval ORDER BY created_at`. It stays tiny because most rows leave `PENDING`.
- `idx_transactions_source_created (source_wallet_id, created_at DESC)`: serves future per-wallet history. Include only if the history API is approved.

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

## 5. Redis Daily Limit Design

### 5.1 Rules
- Limit: `5,000.0000 ILS` of outgoing P2P transfers per source wallet per calendar day. Deposits are not limited.
- Calendar day: the local date in the source wallet's own `wallets.time_zone` (default `Asia/Jerusalem`; DST-aware via `ZoneId`, not a fixed offset). The zone is set at wallet creation (`timeZone`, an exact IANA region id; offsets such as `+02:00` and aliases such as `UTC+2` are rejected with `400`) and never changes, so a wallet's counter day cannot be shifted to bypass the limit. The target wallet's zone is irrelevant.
- Key: `limit:{wallet_id}:{yyyyMMdd}`. The date is computed in the source wallet's zone.
- Value: an integer count of `1/10,000 ILS` units (`5,000.0000` is `50,000,000`). Integers keep the Lua script free of floating point.
- TTL: `25 h`, set when the key is created. This covers the longest possible local day (a 25-hour DST fall-back day) in any zone, and old keys expire without cleanup.

### 5.2 Double-Check Pattern
| Stage | Where | Operation | Purpose |
|---|---|---|---|
| 1. Ingress Gate | Before the DB transaction | Read-only `GET`; reject if `used + amount > limit` | Cheap fast-fail. Rejected traffic never touches PostgreSQL. Advisory only. |
| 2. Atomic Commit | Inside the DB transaction, after wallet locks and the balance check | One Lua script: read, check, `INCRBY`, set TTL on first write | The authoritative decision. Serialized per wallet by the PostgreSQL row lock plus Redis single-threaded script execution. |

### 5.3 Lua Commit Script (Behavior)
```text
KEYS[1] = limit:{wallet_id}:{yyyyMMdd}
ARGV[1] = amount in 1/10,000 units    ARGV[2] = limit in units    ARGV[3] = TTL seconds (90,000)

used = tonumber(GET KEYS[1]) or 0
if used + amount > limit  --->  return -1            (rejected)
new = INCRBY KEYS[1] amount
if new == amount          --->  EXPIRE KEYS[1] ttl   (first write sets the TTL)
return new
```

### 5.4 Why the Commit Runs Inside the DB Lock
The source wallet row lock serializes concurrent transfers from the same wallet, so the Lua commit order matches the commit order of the database for that wallet. The ingress gate alone is a check-then-act race, so it is only a fast-fail.

### 5.5 Failure Handling and Compensation
| Failure | Handling |
|---|---|
| Lua rejects (limit exceeded) | Roll back, return `422 DAILY_LIMIT_EXCEEDED`. No counter change. |
| DB transaction definitively rolls back after a successful Lua commit (constraint violation, serialization error, exception before commit) | Compensation: `DECRBY key amount`. Best effort with retry. |
| Commit outcome is unknown (connection lost during `COMMIT`) | **No compensation.** The transaction may have committed, and decrementing would under-count and let a customer exceed the limit. The counter stays over-counted (fail-closed). |
| Compensation itself fails, or the process crashes after the Lua commit and before the DB commit | The counter is over-counted. The customer is limited more strictly until the key expires (at most 25 h). `payments.limit.compensation.total{outcome=FAILURE}` raises an alert. |
| Redis unavailable | Ingress gate and commit both fail closed with `503 EXTERNAL_DEPENDENCY_UNAVAILABLE`, using a `20 ms` client timeout and a Resilience4j circuit breaker. |

Invariant: the Redis counter is always greater than or equal to the true committed daily total. It may over-count. It never under-counts, so the limit can never be exceeded.

Idempotent replays return before step 8 (the Lua commit), so a retried request never increments the counter twice.

---

## 6. Key Architectural Trade-offs

| Decision | Chosen | Alternative | Why chosen | Cost accepted |
|---|---|---|---|---|
| Daily limit enforcement | **Double-Check**: read-only ingress gate plus atomic Lua commit inside the DB lock, with compensation | **Pre-Reservation**: reserve in Redis first, then run the DB transaction, then confirm or release | The commit is serialized under the wallet row lock, so there is no reservation lifecycle, no reservation TTL, and no leaked reservations. The gate sheds over-limit traffic before it uses a DB connection. | A remote Redis call happens inside the DB transaction (bounded by a `20 ms` timeout), which extends row-lock hold time. Compensation can over-count after crashes. Both are fail-closed. |
| Deadlock prevention | **Ascending `wallet_id` lock ordering** with `SELECT ... FOR UPDATE` | **FIFO queue** per wallet (a serialized command queue or actor) | No cycles are possible. There is no extra infrastructure, no queue to replicate, and latency is a single DB round trip. | Contending transfers on one hot wallet wait on the row lock (about `200 TPS` per wallet ceiling). Lock wait time counts against the latency budget. |
| Async publication | **Outbox Sweeper** with `FOR UPDATE SKIP LOCKED`, `locked_until` lease, and exponential backoff | **Direct Kafka publish** after commit (or inside the transaction) | The business state and the event commit atomically. A Kafka outage cannot lose events or fail transfers, and the sweeper never holds a DB transaction open during network I/O. | Added latency (about 100 ms to seconds) before settlement, a polling load on PostgreSQL, and at-least-once duplicates. |
| Settlement trigger | **Outbox events carry facts** (`TRANSFER_CREATED`). Funds move synchronously and the consumer only confirms settlement. | **Command-sourced consumer**: the API only records a command and a Kafka consumer moves the money | The `p99 < 150 ms` caller gets an authoritative result and a balance that is already correct. No async window exists where a debit is "accepted but not applied". | Settlement failure needs an explicit reversal flow instead of simply never applying the command. |
| Consumer deduplication | **State-machine guard** (`WHERE status = 'PENDING'`) | Separate `processed_events` table | The guard is naturally idempotent, runs in the same transaction, and keeps the schema at 5 tables. | Only valid because each event maps to exactly one terminal transition. A new event type with additive effects would need a dedup table. |
| Ordering | **Kafka key = `wallet_id`**, with per-transaction idempotent handlers | Strict global per-entity ordering | Settlement transitions are independent per `transaction_id`, so they commute. | `SKIP LOCKED` with multiple sweepers can publish two events for one wallet out of order after a retry. This is harmless for the current consumer, but any future order-sensitive consumer would need a sequence number. |
| Idempotency record | **On `transactions`** (`UNIQUE (initiator_wallet_id, idempotency_key)`) | Dedicated `idempotency_keys` table | The key and the financial effect commit atomically. One fewer table and no extra write. | Rejected requests (422) are not cached, so a retry re-executes the validation. Only successful outcomes are replayed. |
| Funding counter-party | **Sharded `SYSTEM_FUNDING` wallets**, exempt from `balance >= 0`, debited by a lock-free atomic `UPDATE ... SET balance = balance - :amount` with no explicit `FOR UPDATE` | A single funding wallet, a one-sided ledger for deposits, or explicit ordered locks on the funding wallet | Keeps every transaction strictly double-entry and zero-sum with all foreign keys intact. No read-modify-write and no early explicit lock, so deposits only contend on the customer wallet and, briefly at the end of the transaction, on one of 16 shards. | The balance constraint is relaxed for system wallets only. The implicit row lock of the `UPDATE` remains until commit, so contention is reduced (16 shards, last statement), not eliminated (section 2.4). |

---

## 7. Decisions (All APPROVED)
1. **APPROVED:** Relax `CHECK (balance >= 0)` for `SYSTEM_FUNDING` wallets only (section 2.1), with 16 deterministic sharded funding wallets kept in `wallets` to preserve foreign keys. Deposits debit them with a lock-free atomic `UPDATE` and never take an explicit `FOR UPDATE` on them (sections 2.4, 3.3, 6).
2. **APPROVED:** Add the immutability trigger and the deferred zero-sum constraint trigger on `ledger_entries` (section 4.3).
3. **APPROVED:** Keep the Redis `Lua` commit inside the DB transaction with a `20 ms` timeout, accepting a remote call in the transaction (section 5.4). This deviates from the generic "no remote calls inside a DB transaction" rule.
4. **APPROVED:** Exempt `POST /wallets` from the `Idempotency-Key` header (natural idempotency).
5. **APPROVED:** Settlement failure produces a `REVERSAL` transaction (section 3.2, step 14).

## 8. Implementation Notes (Milestone 1)
- Ports (`WalletStore`, `TransactionStore`, `LedgerStore`, `OutboxStore`) live in `com.platform.core.domain.port` as pure Java interfaces. `repository` implements them and `service` depends only on the ports. This is how the ArchUnit rule "service must not depend on repository" is satisfied.
- `InvalidRequestException` (HTTP 400) is added as a fifth exception family for input errors (`INVALID_REQUEST`, `IDEMPOTENCY_KEY_REQUIRED`) because domain code may not throw `IllegalArgumentException`.
- (Superseded by Slice 1, section 11.) The reserved customer id prefix is gone: funding wallets have no owner (`user_id` NULL), so no caller can reach one by name.
- `Money` rejects more than 4 decimal places instead of silently rounding, and caps a single amount at 12 integer digits so `NUMERIC(19,4)` can never overflow.

## 9. Implementation Notes (Milestone 2, APPROVED refinements)
- **Replay before gate:** the transfer flow looks up `(source wallet, Idempotency-Key)` before the Redis ingress gate, so a retry of an already completed transfer returns `200` even when the wallet has since reached its daily limit. Cost: one indexed read per transfer.
- **Compensation trigger:** the counter is compensated from a transaction synchronization (`afterCompletion`) only on `STATUS_ROLLED_BACK`. A commit-time failure that Spring reports as a transaction exception (unknown outcome) is not compensated, and neither is a failed or timed-out Lua call. This implements the fail-closed rule in section 5.5 and is pinned by `TransferCompensationSemanticsTest`.
- **Redis adapter placement:** `RedisDailyLimitStore` lives in `com.platform.core.repository.redis`. The `RedisScript` bean and the `Clock` bean are wired in `config`.
- **Configurable timeout:** `spring.data.redis.timeout` is `${REDIS_COMMAND_TIMEOUT:200ms}` and the separate socket `spring.data.redis.connect-timeout` is `${REDIS_CONNECT_TIMEOUT:500ms}` (a shared 20 ms value made the Lettuce handshake fail on Windows Docker Desktop with "Connection initialization timed out"). A cold JVM exceeded 20 ms on the first Redis call (connection plus script load) and produced a spurious `503`, so `RedisWarmup` opens the connection and loads the script at startup. Integration tests run with a `2s` timeout to keep them independent of machine load; the production command default stays `200ms`.
- **Metrics:** transfers reuse `payments.transactions.*` with `flow=P2P_TRANSFER`. New bounded counters: `payments.limit.compensation.total{outcome}` and `payments.limit.gate.rejections.total{flow}`.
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

### 11.1 Registration (one ACID transaction)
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
- **Ownership (approved):** `TransferService` requires the source wallet to belong to the caller, checked before the idempotency replay (`403 ACCESS_DENIED`, identical for unknown and funding wallets). `GET /transactions/{id}` returns `404` unless the caller owns the source or target wallet, so existence is not revealed.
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

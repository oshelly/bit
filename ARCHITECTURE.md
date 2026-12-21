# Architecture Map (Implemented Code)

Bird's-eye blueprint of what is **implemented today** (wallets, deposits, P2P transfers with the Redis daily limit, outbox sweeper to Kafka, idempotent settlement consumer with reversal and dead-letter handling, transaction query, Flyway `V1`..`V4`, exception hierarchy). The intended design lives in `DESIGN.md`. Maintained per `.claude/skills/architecture-map-sync/SKILL.md`.

Status: Milestone 3 complete (Slice 3B GREEN, 198 tests): outbox sweeper, settlement consumer (`PENDING -> COMPLETED`, reversal, DLT), and transaction query are in. See section 6 for what is still open.

---

## 1. Layer & Class Dependency Diagram

```text
 MODULE logs-observability (Spring Boot auto-configuration starter, no business logic)
   CorrelationFilter ---> LogContext (TID / SID in MDC)       KafkaContextInterceptor ---> LogContext
   MdcTaskDecorator  ---> LogContext                          ObservabilityAutoConfiguration ---> (registers the beans above)
        ^
        | used by api / service / messaging
        |
 MODULE core-service
 ------------------------------------------------------------------------------------------------------
  [HTTP Client]
       |
       v
  +-------------------------------+
  | api                           |  WalletController, DepositController, TransferController,
  |                               |  TransactionController, GlobalExceptionHandler, dto/*
  +-------------------------------+
       |  ---> service only (never repository, never messaging)
       v
  +-------------------------------+
  | service                       |  WalletService, DepositService, TransferService, OutboxService, SettlementService,
  |                               |  TransactionQueryService, DomainMetrics, IdempotencyKeys (Flow, Outcome)
  +-------------------------------+
       ^
       |  messaging ---> service (allowed); nothing else may depend on messaging
  +-------------------------------+
  | messaging                     |  OutboxSweeper (@Scheduled) ---> KafkaTemplate ---> [Kafka 4.0]
  |                               |  SettlementConsumer (@KafkaListener) ---> SettlementService; blocked ---> DLT
  +-------------------------------+     topic transactions.settlement, key = wallet_id
       |
       v
  [service layer below]
       |  ---> domain (model, rules, exceptions) and domain.port interfaces ONLY
       v
  +-------------------------------+
  | domain                        |  Money, Wallet, TransactionStatus, LedgerPosting, FundingWallets, SettlementPolicy,
  |                               |  TransferCommand, DailyLimit, LimitReservation, OutboxRetryPolicy, ...
  |   domain.port  (interfaces)   |  WalletStore, TransactionStore, LedgerStore, OutboxStore, DailyLimitStore
  |   domain.exception            |  PlatformException family, ErrorCode
  +-------------------------------+
       ^
       |  implements ports  (repository ---> domain; domain never ---> repository)
  +-------------------------------+
  | repository                    |  WalletStoreAdapter, TransactionStoreAdapter, LedgerStoreAdapter,
  |                               |  OutboxStoreAdapter, WalletEntity, WalletJpaRepository
  |   repository.redis            |  RedisDailyLimitStore (circuit breaker, fail-closed)
  +-------------------------------+
       |                    |
       v                    v
  [PostgreSQL 16]      [Redis 7]  limit:{wallet_id}:{yyyyMMdd}  (Lua atomic commit, 25h TTL)
  wallets, transactions, ledger_entries, outbox_events   (Flyway V1..V4)

  config: MetricsConfig (MeterFilter), KafkaConfig (listener factory, topic), OpenApiConfig,
          ClockConfig (Clock bean), RedisLimitConfig (Lua RedisScript bean), RedisWarmup,
          OutboxConfig (OutboxSettings, @EnableScheduling)
  messaging: OutboxSweeper (producer) and SettlementConsumer (manual ack, dead-letter on a blocked reversal).
  Kafka: kafka-clients 4.0.0 (root pom property kafka.version); producer acks=all, idempotence on; consumer group.protocol=consumer, manual ack.
  Topics: transactions.settlement (6 partitions), transactions.settlement.dlt (6 partitions).

 ArchUnit-enforced rules (ArchitectureTest):
   domain     ---X--->  api, service, repository, messaging, config, org.springframework.*, jakarta.persistence.*
   service    ---X--->  api, repository, messaging, config
   repository ---X--->  api, service, messaging, config
   api        ---X--->  repository, messaging
   domain + service ---X---> java.lang.RuntimeException, java.lang.IllegalArgumentException (PlatformException root exempt)
```

---

## 2. Package-by-Package Class Inventory

### 2.1 `com.platform.core.domain` (pure Java)
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `Money` | domain | Immutable `ILS` amount, scale 4, rejects >4 decimals, other currencies, and 12+ integer digits | `InvalidRequestException` |
| `Wallet` | domain | Immutable wallet snapshot; `credit`/`debit` return new instances; customer wallets cannot go negative; carries an immutable `ZoneId timeZone` (`parseTimeZone` accepts only exact IANA region ids) | `Money`, `WalletType`, `FundingWallets`, `DailyLimit`, `BusinessRuleException`, `InvalidRequestException` |
| `WalletType` | domain | Enum `CUSTOMER`, `SYSTEM_FUNDING` | none |
| `FundingWallets` | domain | 16 deterministic funding wallet ids, shard selection `floorMod(hashCode, 16)`, reserved customer-id prefix check | `InvalidRequestException` |
| `Transaction` | domain | Record of a business transaction, its idempotency data, `failureReason` and `reversesTransactionId`; factories `pendingDeposit`, `pendingTransfer`, `reversalOf` (COMPLETED, key `reversal:<originalId>`, initiated by the original recipient) | `Money`, `TransactionType`, `TransactionStatus` |
| `TransactionType` | domain | Enum `DEPOSIT`, `TRANSFER`, `REVERSAL` | none |
| `TransactionStatus` | domain | State machine `PENDING -> COMPLETED / FAILED`, terminal states final | `BusinessRuleException` |
| `EntryType` | domain | Enum `DEBIT`, `CREDIT` | none |
| `LedgerEntryDraft` | domain | Signed ledger line (DEBIT negative, CREDIT positive) | `Money`, `EntryType` |
| `LedgerPosting` | domain | Balanced debit and credit pair; `deposit(...)`, `transfer(...)` and `reversal(...)` (debit original recipient, credit original sender) factories; `isBalanced()` | `LedgerEntryDraft`, `Money` |
| `OutboxEvent` | domain | Record of an outbox row to append (`DEPOSIT_CREATED`, `TRANSFER_CREATED`), including the request `tid` | none |
| `ClaimedOutboxEvent` | domain | Record of an outbox row leased by a sweeper (event, payload, `tid`, `retryCount`) | none |
| `OutboxStatus` | domain | Enum `PENDING`, `PUBLISHED`, `DEAD` | none |
| `OutboxRetryPolicy` | domain | Pure backoff `min(base * 2^(failures-1), cap)` and exhaustion after `maxRetries` failures | `Duration` |
| `OutboxSettings` | domain | Record of sweeper tuning: batch size, lease, publish timeout, retry policy | `OutboxRetryPolicy` |
| `SettlementPolicy` | domain | Interface `accepts(Transaction)`: decides whether simulated settlement succeeds | `Transaction` |
| `RequestHash` | domain | SHA-256 fingerprint of a canonical deposit, transfer or reversal request to detect idempotency-key reuse | `Money` |
| `TransferCommand` | domain | Validated transfer request: ids and positive amount (400), source differs from target (422) | `Money`, `InvalidRequestException`, `BusinessRuleException` |
| `DailyLimit` | domain | Limit constants (`5,000.0000 ILS`, `DEFAULT_ZONE = Asia/Jerusalem`, 25h TTL), Redis key `limit:{walletId}:{yyyyMMdd}` via `keyFor(walletId, zone, instant)` using the wallet's own zone, money to 1/10,000 units | `Money` |
| `TransferRules` | domain | Pure cross-wallet transfer invariant `requireSameCurrency` (`CURRENCY_MISMATCH`, 422); called by `TransferService` right after both wallets are locked | `Wallet`, `BusinessRuleException` |
| `LimitReservation` | domain | Record `(key, units)` of a confirmed counter increment; the only thing compensation may undo | none |

### 2.2 `com.platform.core.domain.exception`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `PlatformException` | domain | Unchecked root; carries a closed `ErrorCode` and exposes only its safe message | `ErrorCode` |
| `ErrorCode` | domain | Closed set of error codes with safe client messages (`INVALID_REQUEST`, `VALIDATION_FAILED`, `IDEMPOTENCY_KEY_REQUIRED`, `BUSINESS_RULE_VIOLATION`, `INSUFFICIENT_FUNDS`, `DAILY_LIMIT_EXCEEDED`, `CURRENCY_MISMATCH`, `RESOURCE_NOT_FOUND`, `CONFLICT`, `IDEMPOTENCY_KEY_REUSED`, `EXTERNAL_DEPENDENCY_FAILURE`, `EXTERNAL_DEPENDENCY_UNAVAILABLE`, `INTERNAL_ERROR`) | none |
| `InvalidRequestException` | domain | Input errors, HTTP 400. Carries a safe, specific `detail()` and an `errors()` field map built by factories (`field`, `unsupportedValue`, `invalidType`, `missingHeader`, `missingParameter`, `validationFailed`, `malformedBody`); echoed client values are sanitized and truncated to 20 characters | `PlatformException` |
| `BusinessRuleException` | domain | Business rule violations, HTTP 422 (default `BUSINESS_RULE_VIOLATION`, or `INSUFFICIENT_FUNDS`, `DAILY_LIMIT_EXCEEDED`, `CURRENCY_MISMATCH` with a specific detail) | `PlatformException` |
| `ResourceNotFoundException` | domain | Missing resources, HTTP 404; factories `wallet(id)` and `transaction(id)` carry a specific `detail` naming the id (`PlatformException.detail()` defaults to the code's safe message) | `PlatformException` |
| `ConflictException` | domain | State conflicts, HTTP 409 (default `CONFLICT`, or `IDEMPOTENCY_KEY_REUSED`) | `PlatformException` |
| `ExternalDependencyException` | domain | Dependency failure 502 or unavailable 503 | `PlatformException` |

### 2.3 `com.platform.core.domain.port` (interfaces implemented by `repository`)
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `WalletStore` | domain port | Insert-if-absent, find by customer or id, type-only lookup, `FOR UPDATE` load, ordered multi-wallet lock (`findAllByIdForUpdate`), save balance, atomic funding debit | `Wallet`, `Money`, `WalletType` |
| `DailyLimitStore` | domain port | Ingress gate `checkWithinLimit(walletId, zone, amount)` (read-only), atomic `commit(walletId, zone, amount)` returning a `LimitReservation`, `compensate` | `Money`, `LimitReservation` |
| `TransactionStore` | domain port | `insertIfAbsent` on `(initiator_wallet_id, idempotency_key)` (also stores `reverses_transaction_id`), lookup by key, lookup by id, `markCompletedIfPending`, `markFailedIfPending` (state-machine guarded `UPDATE`s) | `Transaction` |
| `LedgerStore` | domain port | Append one ledger entry with its `balance_after` | `LedgerEntryDraft`, `Money` |
| `OutboxStore` | domain port | Append an event; `claimBatch` (lease, `SKIP LOCKED`), `markPublished`, `recordFailure` (backoff or `DEAD`), `countPending` | `OutboxEvent`, `ClaimedOutboxEvent`, `OutboxRetryPolicy`, `OutboxStatus` |

### 2.4 `com.platform.core.service`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `WalletService` | service | Create wallet (naturally idempotent) and read wallet; hides funding wallets; rejects reserved prefix and non-`ILS` | `WalletStore`, `TransactionTemplate`, `DomainMetrics`, `LogContext` |
| `DepositService` | service | One DB transaction per deposit: key check, idempotency insert, customer lock, credit, funding debit, ledger, outbox | `WalletStore`, `TransactionStore`, `LedgerStore`, `OutboxStore`, `TransactionTemplate`, `DomainMetrics`, `LogContext` |
| `TransferService` | service | P2P transfer: replay lookup, ingress gate, one DB transaction (ordered wallet lock, Lua limit commit, balances, ledger, outbox); compensates the counter only on a definitive rollback via `afterCompletion(STATUS_ROLLED_BACK)` | `WalletStore`, `TransactionStore`, `LedgerStore`, `OutboxStore`, `DailyLimitStore`, `TransactionTemplate`, `DomainMetrics`, `LogContext` |
| `OutboxService` | service | Short transactions around outbox rows: `claimBatch`, `markPublished`, `recordFailure`, gauge refresh. Never performs Kafka I/O | `OutboxStore`, `OutboxSettings`, `TransactionTemplate`, `DomainMetrics` |
| `SettlementService` | service | `settle(transactionId)`: accepted ---> `UPDATE ... WHERE status = 'PENDING'`; rejected transfer ---> one DB transaction with ordered wallet locks, `FAILED` original, `COMPLETED` `REVERSAL` and two compensating ledger entries, or `REVERSAL_BLOCKED` when the recipient cannot cover it; rejected deposit ---> `REVERSAL_BLOCKED`. Never refunds the Redis daily limit | `TransactionStore`, `WalletStore`, `LedgerStore`, `SettlementPolicy`, `TransactionTemplate`, `DomainMetrics` |
| `AcceptAllSettlementPolicy` | service | Default `SettlementPolicy` bean that accepts every settlement (tests override it with `@Primary`) | `SettlementPolicy` |
| `SettlementOutcome` | service | Enum `COMPLETED`, `ALREADY_SETTLED`, `REVERSED`, `REVERSAL_BLOCKED` (tag values) | none |
| `TransactionQueryService` | service | Reads a transaction by id (404 when absent) | `TransactionStore` |
| `IdempotencyKeys` | service | Validates the mandatory `Idempotency-Key` (present, at most 64 chars); shared by deposits and transfers | `InvalidRequestException` |
| `DomainMetrics` | service | Records `payments.transactions.total{flow,currency,outcome}`, `payments.transactions.duration{flow,outcome}`, `payments.limit.compensation.total{outcome}`, `payments.limit.gate.rejections.total{flow}`, `payments.outbox.published.total{outcome}`, `payments.outbox.dead.total`, gauge `payments.outbox.pending`, `payments.settlement.total{outcome}`, `payments.settlement.duration{outcome}`, `payments.settlement.reversal.blocked` | `MeterRegistry` |
| `Flow` | service | Enum `WALLET_CREATION`, `DEPOSIT`, `P2P_TRANSFER`, `SETTLEMENT` (tag values) | none |
| `Outcome` | service | Enum `SUCCESS`, `DUPLICATE_SHORT_CIRCUIT`, `INSUFFICIENT_FUNDS`, `DAILY_LIMIT_EXCEEDED`, `CONFLICT`, `FAILURE` (tag values) | none |
| `WalletCreation` | service | Result record `(wallet, created)` | `Wallet` |
| `DepositResult` | service | Result record `(transaction, replayed)` | `Transaction` |
| `TransferResult` | service | Result record `(transaction, replayed)` | `Transaction` |

### 2.5 `com.platform.core.repository`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `WalletEntity` | repository | JPA mapping of `wallets` with `@Version`; converts to domain `Wallet` | `Wallet`, `Money` |
| `WalletJpaRepository` | repository | Spring Data repository: by customer and currency, type projection, `PESSIMISTIC_WRITE` lookup | `WalletEntity` |
| `WalletStoreAdapter` | repository | Implements `WalletStore`; native `INSERT ... ON CONFLICT DO NOTHING`; ordered `FOR UPDATE` on several wallets; atomic `UPDATE ... RETURNING balance` on funding wallets | `WalletJpaRepository`, `JdbcTemplate` |
| `RedisDailyLimitStore` (`repository.redis`) | repository | Implements `DailyLimitStore` with the Lua script; every Redis call runs through the `redis-limit` circuit breaker and fails closed (`EXTERNAL_DEPENDENCY_UNAVAILABLE`); compensation retries 3 times | `StringRedisTemplate`, `RedisScript<Long>`, `CircuitBreakerRegistry`, `Clock`, `DailyLimit` |
| `TransactionStoreAdapter` | repository | Implements `TransactionStore`; native `INSERT ... ON CONFLICT (initiator_wallet_id, idempotency_key) DO NOTHING`; guarded status `UPDATE`s | `JdbcTemplate` |
| `LedgerStoreAdapter` | repository | Implements `LedgerStore`; inserts into `ledger_entries` | `JdbcTemplate` |
| `OutboxStoreAdapter` | repository | Implements `OutboxStore`; one-statement claim (`WITH ... FOR UPDATE SKIP LOCKED` then `UPDATE ... RETURNING`), publish acknowledgement, failure and `DEAD` accounting, pending count; inserts `payload` as `jsonb` | `JdbcTemplate` |

### 2.6 `com.platform.core.api` and `api.dto`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `WalletController` | api | `POST /api/v1/wallets` (201 or 200), `GET /api/v1/wallets/{walletId}` | `WalletService`, DTOs |
| `DepositController` | api | `POST /api/v1/wallets/{walletId}/deposits`, reads `Idempotency-Key`, 201 or 200 on replay | `DepositService`, `Money` |
| `TransferController` | api | `POST /api/v1/transfers`, reads `Idempotency-Key`, 201 or 200 on replay | `TransferService`, `Money` |
| `TransferRequest`, `TransferResponse` | api | Transfer request and response records | `Transaction` |
| `HttpDebugLoggingFilter` | api | Development aid, active only while `com.platform.core` is `DEBUG`: logs request method, URI, `Idempotency-Key`, body, then response status, duration and body (truncated at 2,000 chars, actuator and API-doc paths skipped) with `TID`/`SID` from the MDC; runs right after `CorrelationFilter` | `OncePerRequestFilter` |
| `TransactionController` | api | `GET /api/v1/transactions/{transactionId}` | `TransactionQueryService` |
| `TransactionResponse` | api | Transaction view: type, status, wallets, amount, `failureReason`, `reversesTransactionId` | `Transaction` |
| `GlobalExceptionHandler` | api | Maps `PlatformException` families and framework errors to RFC-7807 `ProblemDetail` with `errorCode` and `tid`. Every 4xx is logged once at `WARN "API error [CODE]: detail"` with the `TID` in the MDC. Every 400 (domain, bean validation, malformed JSON, wrong type, missing header or parameter, raw `IllegalArgumentException`) returns a specific `detail` plus an `errors` map; a 404 names the missing resource and id (`ResourceNotFoundException.wallet(id)`, `.transaction(id)`), never raw exception text, class names, SQL or request values | `ErrorCode`, `InvalidRequestException`, `LogContext` |
| `CreateWalletRequest`, `WalletResponse` | api | Wallet request (`customerId`, `currency?`, `timeZone?`) and response (adds `timeZone`) records | `Wallet` |
| `DepositRequest`, `DepositResponse` | api | Deposit request and response records | `Transaction` |

### 2.7 `com.platform.core.config` and bootstrap
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `CoreServiceApplication` | bootstrap | Spring Boot entry point | none |
| `MetricsConfig` | config | `MeterFilter`s: ignore high-cardinality tags, cap tag values for `payments.*` | `MeterFilter` |
| `KafkaConfig` | config | Listener container factory with `KafkaContextInterceptor` and a `DefaultErrorHandler` (3 retries, 500 ms exponential backoff, then `DeadLetterPublishingRecoverer` to the DLT); topics `transactions.settlement` and `transactions.settlement.dlt` (6 partitions each) | `KafkaContextInterceptor`, `NewTopic` |
| `OutboxConfig` | config | `OutboxSettings` bean from `platform.outbox.*` properties (batch 200, lease 30s, backoff 1s to 5m, 10 retries); `@EnableScheduling` | `OutboxSettings`, `OutboxRetryPolicy` |
| `OpenApiConfig` | config | OpenAPI metadata | springdoc |
| `ClockConfig` | config | `Clock` bean (UTC) injected into the limit store so tests can control time | `Clock` |
| `RedisLimitConfig` | config | `RedisScript<Long>` bean loading `redis/daily_limit_commit.lua` | `RedisScript` |
| `RedisWarmup` | config | `ApplicationRunner` that opens the Redis connection and loads the Lua script at startup (never blocks startup on failure) | `StringRedisTemplate`, `RedisScript` |
| `daily_limit_commit.lua` (resource) | resource | Atomic check, `INCRBY`, and TTL on the counter; returns `-1` when the limit would be exceeded | none |

### 2.7b `com.platform.core.messaging`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `OutboxSweeper` | messaging | `@Scheduled` relay (`platform.outbox.sweeper.enabled`, poll `100ms`). `sweepOnce()`: claim a leased batch, publish each event to `transactions.settlement` (key `wallet_id`, headers `event-id`, `event-type`, plus `TID`/`SID` from the producer interceptor) outside any DB transaction, then acknowledge or record the failure. At-least-once | `OutboxService`, `KafkaTemplate`, `OutboxSettings`, `LogContext` |
| `SettlementConsumer` | messaging | `@KafkaListener` on `transactions.settlement` (`platform.settlement.consumer.enabled`, manual ack). Restores `TID`/`SID` from the Kafka headers into `LogContext`, reads `transactionId` from the payload, calls `SettlementService.settle`, and acknowledges only afterwards. `REVERSAL_BLOCKED` ---> synchronous publish to `transactions.settlement.dlt` (header `settlement-failure`) before the ack. Any exception skips the ack and goes to the `DefaultErrorHandler` | `SettlementService`, `KafkaTemplate`, `LogContext` |

### 2.8 Module `logs-observability`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `LogContext` | observability | `TID`/`SID` and scoped MDC tags; `wrap` for async propagation | SLF4J `MDC` |
| `CorrelationFilter` | observability | Initializes and clears `TID`/`SID` per HTTP request (`X-TID`, `X-SID`) | `LogContext` |
| `KafkaContextInterceptor` | observability | Propagates `TID`/`SID` through Kafka headers | `LogContext` |
| `MdcTaskDecorator` | observability | Carries MDC across thread pools | `LogContext` |
| `ObservabilityAutoConfiguration` | observability | Registers the starter beans | the classes above |

### 2.9 Tests
| Test | Covers |
|---|---|
| `MoneyTest`, `WalletTest`, `TransactionStatusTest`, `LedgerPostingTest` | Pure domain rules, funding shards, request hash |
| `ErrorCodeMappingTest` | HTTP status, `errorCode`, `tid`, safe detail per exception family (incl. `CURRENCY_MISMATCH` 422) |
| `TransferRulesTest` | Same-currency rule and its `CURRENCY_MISMATCH` detail |
| `TransferExistingWalletsIntegrationTest` | Regression: transfers between existing wallets never answer 404; unfunded source is 422; unknown source or target is a 404 naming the wallet id |
| `HttpDebugLoggingFilterTest`, `VerboseLoggingDefaultsTest` | Debug filter logging, MDC, pass-through, debug-off, skipped paths, truncation, failing chain; verbose `application.yml` defaults |
| `GlobalExceptionHandlerTest` | Exact 400 `detail` and `errors` map for every source (validation, domain field, header, parameter, path type, malformed body, hostile value), no leaked internals, the single `WARN` log line with `TID`, no `WARN` for 422 or 404 |
| `BadRequestDiagnosticsIntegrationTest` | The same diagnostics on the real wallet, deposit, transfer and transaction endpoints, including malformed JSON (previously a 500) |
| `ArchitectureTest` | Layer and exception ArchUnit rules |
| `SchemaIntegrationTest` | Constraints, 16 seeded funding wallets, ledger immutability and zero-sum triggers, outbox rules |
| `WalletApiIntegrationTest` | Natural idempotency, concurrent creation, reserved prefix, 404s |
| `DepositApiIntegrationTest` | Double-entry, idempotent replay, key reuse 409, concurrency, reconciliation, metrics |
| `AbstractIntegrationTest`, `AbstractApiIntegrationTest` | Singleton PostgreSQL, Kafka, and Redis containers; HTTP helpers |
| `CoreServiceApplicationTests` | Health and OpenAPI smoke |
| `DailyLimitTest`, `TransferCommandTest`, `TransferPostingTest` | Limit key and DST day boundaries per zone (Jerusalem, New York, Tokyo), transfer validation, transfer posting and hash |
| `RedisDailyLimitStoreIntegrationTest` | Lua atomicity, exact limit, TTL set once, compensation by reservation key, day rollover, per-zone counters and reset at the wallet's local midnight, 50-thread race |
| `TransferCompensationSemanticsTest` | Compensation fires only on a definitive rollback, never on an unknown commit outcome (stub transaction manager) |
| `TransferApiIntegrationTest` | Transfer happy path, replay, key reuse, insufficient funds, limit, replay at the limit, metrics |
| `TransferConcurrencyIntegrationTest` | A to B and B to A deadlock-free, wallet drain, daily limit race with counter equal to ledger, duplicate keys, platform invariants |
| `TransferFailureIntegrationTest` | Counter restored after a failure before commit and after a commit-time rejection, no compensation after a failed limit commit, fail-closed gate |
| `AbstractTransferIntegrationTest` | Transfer helpers, Redis counter reads, concurrency runner with a deadlock timeout |
| `OutboxRetryPolicyTest` | Backoff doubling, cap, overflow safety, exhaustion |
| `OutboxServiceIntegrationTest` | Oldest-first claim and lease, 8 concurrent claimers never overlap, lease expiry recovery, backoff schedule, `DEAD` after 10 retries, publish acknowledgement |
| `OutboxSweeperIntegrationTest` | Real Kafka: key, headers, original `TID`, no republish, Kafka outage with backoff and recovery, `DEAD` after 10 failures, at-least-once redelivery with the same `event-id`, pending gauge |
| `OutboxSweeperScheduledIntegrationTest` | The `@Scheduled` loop publishes without a manual trigger (own context, discarded after the class) |
| `TransactionApiIntegrationTest` | `GET /api/v1/transactions/{id}` for transfers and deposits, status changes, 404, malformed id 400 |
| `OutboxFixture`, `TopicReader` | Direct outbox row insertion and a Kafka topic reader for tests |
| `ReversalPostingTest` | Reversal ledger posting direction and balance, `Transaction.reversalOf` fields and deterministic key |
| `SettlementServiceIntegrationTest` | Accept and idempotent redelivery, reversal with compensating ledger and no Redis refund, exact-balance boundary, blocked reversal (state unchanged, metric), rejected deposit, unknown id, 8 concurrent deliveries produce one reversal |
| `SettlementConsumerTest` | Payload parsing, `TID` restore and clear, ack ordering, DLT-before-ack, no ack on DLT or service failure, malformed payload |
| `SettlementConsumerIntegrationTest` | Real Kafka (own context, discarded after the class): accept, redelivery no-op, reversal and re-reversal guard, blocked reversal to the DLT, rejected deposit to the DLT, duplicate deliveries, `TID` in consumer logs |
| `SettlementEndToEndIntegrationTest` | Live scheduled sweeper plus consumer through the REST API: `DEPOSIT -> TRANSFER -> COMPLETED`, and a rejected transfer shown as `FAILED` plus a `COMPLETED` `REVERSAL` |
| `RejectingSettlementPolicy`, `SettlementTestConfig` | `@Primary` test policy that rejects chosen transactions or recipient wallets |

---

## 3. End-to-End Use-Case Wiring Map

### 3.1 Create Wallet
```text
POST /api/v1/wallets {customerId, currency?, timeZone?}
  ---> WalletController.create
  ---> WalletService.createWallet            [TransactionTemplate, metrics flow=WALLET_CREATION, LogContext customer_id/flow/step]
  ---> domain: Money.of(0, currency) (ILS only), Wallet.parseTimeZone (null = Asia/Jerusalem; unknown id: 400 INVALID_REQUEST "timeZone: ..."),
       FundingWallets.isReservedCustomerId, Wallet.newCustomerWallet(customerId, zone)
  ---> WalletStore.insertIfAbsent            ---> WalletStoreAdapter ---> INSERT wallets ... ON CONFLICT (customer_id, currency) DO NOTHING
  ---> WalletStore.findByCustomerIdAndCurrency ---> WalletJpaRepository ---> SELECT wallets
  <--- 201 (created) | 200 (existing)   Errors: 400 INVALID_REQUEST / VALIDATION_FAILED, 422 BUSINESS_RULE_VIOLATION
```

### 3.2 Get Wallet
```text
GET /api/v1/wallets/{walletId}
  ---> WalletController.get ---> WalletService.getWallet ---> WalletStore.findById ---> SELECT wallets
  <--- 200 | 404 RESOURCE_NOT_FOUND (also for SYSTEM_FUNDING wallets)
```

### 3.3 Deposit
```text
POST /api/v1/wallets/{walletId}/deposits {amount}   Header: Idempotency-Key (mandatory)
  ---> DepositController.deposit
  ---> DepositService.deposit                [metrics flow=DEPOSIT, LogContext account_id/idempotency_key/flow/step]
       validate key (400 IDEMPOTENCY_KEY_REQUIRED / INVALID_REQUEST), Money.requirePositive
  ---> TransactionTemplate (single local ACID transaction)
       1. WalletStore.findTypeById                       ---> SELECT wallet_type (no entity loaded)         404 if missing or not CUSTOMER
       2. FundingWallets.walletIdFor, RequestHash.deposit, Transaction.pendingDeposit
       3. TransactionStore.insertIfAbsent                ---> INSERT transactions ... ON CONFLICT DO NOTHING
            conflict ---> findByIdempotencyKey ---> same hash: replay (200) | different hash: 409 IDEMPOTENCY_KEY_REUSED
       4. WalletStore.findByIdForUpdate                  ---> SELECT wallets ... FOR UPDATE (target CUSTOMER wallet only)
       5. Wallet.credit ---> WalletStore.saveBalance     ---> UPDATE wallets (@Version)
       6. WalletStore.debitFundingWallet                 ---> UPDATE wallets SET balance = balance - :amount ... RETURNING balance (no explicit lock)
       7. LedgerPosting.deposit ---> LedgerStore.append x2 ---> INSERT ledger_entries (DEBIT -a on funding, CREDIT +a on customer)
       8. OutboxStore.append                             ---> INSERT outbox_events (DEPOSIT_CREATED, status PENDING)
       COMMIT ---> deferred trigger checks SUM(amount) = 0 per transaction
  <--- 201 {transactionId, status: PENDING} | 200 on replay
  Redis: not used.  Kafka: not used yet (outbox row waits for the Milestone 3 sweeper).
```

### 3.4 P2P Transfer
```text
POST /api/v1/transfers {sourceWalletId, targetWalletId, amount}   Header: Idempotency-Key (mandatory)
  ---> TransferController.transfer
  ---> TransferService.transfer               [metrics flow=P2P_TRANSFER, LogContext account_id/idempotency_key/flow/step]
       IdempotencyKeys.require ---> TransferCommand.of (400 / 422 self-transfer) ---> RequestHash.transfer
  1. Replay first:    TransactionStore.findByIdempotencyKey(source, key)    same hash: 200 | different hash: 409
  2. Ingress gate:    WalletStore.findById(source) (no lock, for time_zone) ---> DailyLimitStore.checkWithinLimit(source, zone, amount)
                      ---> Redis GET limit:{source}:{yyyyMMdd in the source wallet's zone}
                      over limit: 422 DAILY_LIMIT_EXCEEDED (counter payments.limit.gate.rejections.total) | Redis down: 503
  3. TransactionTemplate (single local ACID transaction):
       a. WalletStore.findTypeById x2                        404 unless both are CUSTOMER wallets
       b. TransactionStore.insertIfAbsent                    INSERT transactions ... ON CONFLICT DO NOTHING (conflict: replay path)
       c. WalletStore.findAllByIdForUpdate([s, t])           ONE statement: SELECT wallets WHERE wallet_id IN (...) ORDER BY wallet_id ASC FOR UPDATE
       d. TransferRules.requireSameCurrency(source, target)  422 CURRENCY_MISMATCH before any balance change or Redis call
          Wallet.debit(source) / Wallet.credit(target)       422 INSUFFICIENT_FUNDS before any Redis call
       e. DailyLimitStore.commit(source, source.timeZone, amount) ---> Redis Lua (atomic check + INCRBY + TTL 25h) under the source row lock
                                                             over limit: 422 | Redis failure: 503 (outcome unknown, never compensated)
       f. registerCompensation(LimitReservation)             afterCompletion(STATUS_ROLLED_BACK) ---> DailyLimitStore.compensate ---> Redis DECRBY
       g. WalletStore.saveBalance x2 ---> LedgerPosting.transfer ---> LedgerStore.append x2 ---> OutboxStore.append (TRANSFER_CREATED)
     COMMIT ---> deferred trigger checks SUM(amount) = 0
       definitive rollback (exception or DB rejection at commit): counter compensated
       unknown outcome (TransactionException at commit): counter left over-counted (fail-closed)
  <--- 201 {transactionId, status: PENDING} | 200 on replay
  Kafka: the outbox row is relayed asynchronously by the sweeper (section 3.5).
```

### 3.5 Outbox Sweeper (asynchronous relay)
```text
@Scheduled OutboxSweeper.scheduledSweep (every 100ms, only if platform.outbox.sweeper.enabled) ---> sweepOnce()
  1. OutboxService.claimBatch ---> TransactionTemplate ---> OutboxStore.claimBatch
       WITH candidates AS MATERIALIZED (SELECT event_id FROM outbox_events WHERE status='PENDING'
            AND (locked_until IS NULL OR locked_until < NOW()) ORDER BY created_at LIMIT :batch FOR UPDATE SKIP LOCKED)
       UPDATE outbox_events SET locked_until = NOW() + lease ... RETURNING ...        COMMIT (lease held, rows free for other sweepers only after expiry)
  2. For each event (no DB transaction open):  LogContext.init(event.tid) ---> KafkaTemplate.send(transactions.settlement, key=wallet_id)
       headers: event-id, event-type, TID, SID (producer interceptor)       producer: acks=all, idempotence, 5s block, 10s delivery timeout
  3. Await each ack (publish-timeout 5s):
       success ---> OutboxService.markPublished ---> UPDATE ... SET status='PUBLISHED', published_at=NOW() WHERE status='PENDING'
                    (if this write fails the lease expires and the event is republished: at-least-once, same event-id)
       failure ---> OutboxService.recordFailure ---> retry_count + 1, locked_until = NOW() + min(1s * 2^(n-1), 5min)
                    10th failure ---> status 'DEAD', payments.outbox.dead.total, ERROR log (manual attention)
  4. OutboxService.refreshPendingGauge ---> payments.outbox.pending
```

### 3.6 Get Transaction
```text
GET /api/v1/transactions/{transactionId}
  ---> TransactionController.get ---> TransactionQueryService.get ---> TransactionStore.findById ---> SELECT transactions
  <--- 200 {transactionId, type, status, sourceWalletId, targetWalletId, amount, currency, failureReason, reversesTransactionId, createdAt}
       404 RESOURCE_NOT_FOUND | 400 INVALID_REQUEST (malformed id)
```

### 3.7 Settlement Consumer (asynchronous, idempotent)
```text
[Kafka transactions.settlement] ---> SettlementConsumer.onEvent   (group.protocol=consumer, manual ack, only if platform.settlement.consumer.enabled)
  0. KafkaContextInterceptor + LogContext.init(TID, SID from headers); tags flow=SETTLEMENT, step, account_id, event_type
  1. SettlementService.settle(transactionId)                         metrics payments.settlement.total{outcome}, .duration
       TransactionStore.findById        404 ResourceNotFoundException ---> no ack ---> DefaultErrorHandler (3 retries, 500 ms doubling) ---> DLT
       status != PENDING ---> ALREADY_SETTLED (redelivery is a no-op)
       SettlementPolicy.accepts ---> TransactionStore.markCompletedIfPending
                                     UPDATE transactions SET status='COMPLETED' ... WHERE transaction_id=? AND status='PENDING'   ---> COMPLETED
       rejected TRANSFER ---> TransactionTemplate:
            WalletStore.findAllByIdForUpdate([sender, recipient])    ORDER BY wallet_id ASC FOR UPDATE (same order as transfers)
            re-read status under the lock (concurrent delivery ---> ALREADY_SETTLED)
            recipient.balance < amount ---> REVERSAL_BLOCKED (nothing written)
            else markFailedIfPending(reason SETTLEMENT_REJECTED) ---> insert REVERSAL (COMPLETED, key reversal:<id>, unique reverses_transaction_id)
                 ---> saveBalance x2 ---> LedgerPosting.reversal ---> LedgerStore.append x2 (zero-sum)      ---> REVERSED
       rejected DEPOSIT ---> REVERSAL_BLOCKED (a deposit is never reversed)
       Redis daily limit: never refunded.
  2. REVERSAL_BLOCKED ---> payments.settlement.reversal.blocked, ERROR log, synchronous publish to transactions.settlement.dlt
                           (same key, header settlement-failure=REVERSAL_BLOCKED); the original transaction stays PENDING
  3. Acknowledgment.acknowledge() only after the commit (or after the DLT publish succeeded)
  Failure before the ack (database error, DLT publish failure): record is redelivered; every step above is idempotent.
```

---

## 4. Database Map

| Flyway file | Table | Mapped by | Notes |
|---|---|---|---|
| `V1__wallets.sql` | `wallets` | `WalletEntity` (JPA, `ddl-auto=validate`) | `CHECK (wallet_type = 'SYSTEM_FUNDING' OR balance >= 0)`, `UNIQUE (customer_id, currency)`, `time_zone VARCHAR(64) NOT NULL DEFAULT 'Asia/Jerusalem'` (immutable, `updatable = false`), seeds 16 funding wallets |
| `V2__transactions.sql` | `transactions` | `TransactionStoreAdapter` (JDBC) | `UNIQUE (initiator_wallet_id, idempotency_key)`, status state machine check, partial index on `PENDING`; `uq_transactions_reverses` (partial unique on `reverses_transaction_id`: a transaction is reversed at most once) |
| `V3__ledger_entries.sql` | `ledger_entries` | `LedgerStoreAdapter` (JDBC) | Signed amounts, `UNIQUE (transaction_id, entry_type)`, immutability trigger, deferred zero-sum trigger |
| `V4__outbox_events.sql` | `outbox_events` | `OutboxStoreAdapter` (JDBC) | `locked_until`, `retry_count`, `tid` (request correlation id), partial claim index |

---

## 5. Observability Wiring (Implemented)
- Dev verbosity: `application.yml` defaults `com.platform.core`, `org.hibernate.SQL`, `org.hibernate.orm.jdbc.bind`, `JdbcTemplate` and `StatementCreatorUtils` to DEBUG/TRACE (override with `LOG_LEVEL_CORE`, `LOG_LEVEL_SQL`, `LOG_LEVEL_SQL_BIND`; tests keep SQL tracing at INFO); services, consumer and sweeper log step-by-step `debug` checkpoints.
- Logs: `LogContext` tags `flow`, `step` (`IDEMPOTENCY_CHECK`, `LIMIT_GATE`, `BALANCE_LOCK`, `LIMIT_COMMIT`, `LEDGER_COMMIT`, `DEPOSIT_COMMIT`, `WALLET_INSERT`), `account_id`, `customer_id`, `idempotency_key` in the services; `TID`/`SID` from `CorrelationFilter`.
- Metrics: `payments.transactions.total{flow,currency,outcome}`, `payments.transactions.duration{flow,outcome}`, `payments.limit.compensation.total{outcome}`, `payments.limit.gate.rejections.total{flow}`, `payments.settlement.total{outcome}`, `payments.settlement.duration{outcome}`, `payments.settlement.reversal.blocked` via `DomainMetrics`. Bounded by `MetricsConfig`. Settlement logs carry `flow=SETTLEMENT`, `step` (`CONSUME`, `SETTLE`, `SETTLE_REVERSE`, `SETTLE_DLT`), `transaction_id`, `event_type`, and the original `TID`.
- Resilience: Resilience4j circuit breaker `redis-limit` (`application.yml`) around every Redis call; Redis socket connect timeout `spring.data.redis.connect-timeout` = `REDIS_CONNECT_TIMEOUT`, default `500ms`; command timeout `spring.data.redis.timeout` = `REDIS_COMMAND_TIMEOUT`, default `200ms` (kept separate so the connection handshake cannot fail on a command-sized timeout).
- Errors: every failure goes through `GlobalExceptionHandler` as `ProblemDetail` with `errorCode` and `tid`; every 4xx is also logged at `WARN` (`API error [CODE]: detail`) with the `TID` in the MDC.

## 6. Not Yet Implemented
- A real settlement rail: `AcceptAllSettlementPolicy` simulates it, so the reversal path is exercised only by tests that override the policy.
- Automated handling of the dead-letter topic (replay or operator tooling). Blocked reversals stay `PENDING` and are visible in `transactions.settlement.dlt` and `payments.settlement.reversal.blocked`.
- Authentication, multi-currency, withdrawals (out of scope in `DESIGN.md`).

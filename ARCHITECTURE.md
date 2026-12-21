# Architecture Map (Implemented Code)

Bird's-eye blueprint of what is **implemented today** (users and JWT authentication, registration with an automatic funded wallet, ownership-guarded P2P transfers with the Redis daily limit, outbox sweeper to Kafka, idempotent settlement consumer with reversal and dead-letter handling, transaction query, Flyway `V1`..`V5`, exception hierarchy). The intended design lives in `DESIGN.md`. Maintained per `.claude/skills/architecture-map-sync/SKILL.md`.

Status: Slice 1 complete (users, authentication, security and auto-wallet onboarding; `mvn verify` GREEN, 348 tests, JaCoCo 93.8% line and 79.6% branch on the business packages). Earlier milestones (outbox sweeper, settlement consumer, transaction query) are unchanged. See section 6 for what is still open.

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
  [HTTP Client]  ---> Authorization: Bearer <JWT HS256>
       |
       v
  +-------------------------------+
  | Spring Security filter chain  |  SecurityConfig (stateless, oauth2-resource-server) ---> 401/403 via
  | (config + api handlers)       |  ProblemAuthenticationEntryPoint / ProblemAccessDeniedHandler ---> ProblemResponseWriter
  +-------------------------------+
       |
       v
  +-------------------------------+
  | api                           |  AuthController, UserController, WalletController (/me), TransferController,
  |                               |  TransactionController, GlobalExceptionHandler, CurrentUser, dto/*
  +-------------------------------+
       |  ---> service only (never repository, never messaging)
       v
  +-------------------------------+
  | service                       |  RegistrationService, AuthService, UserService, WalletService, DepositService,
  |                               |  TransferService, OutboxService, SettlementService, TransactionQueryService,
  |                               |  DomainMetrics, IdempotencyKeys (Flow, Outcome, AuthOperation, AuthOutcome)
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
  | domain                        |  Money, Wallet, User, PhoneNumber, PasswordPolicy, RegistrationSettings, IssuedToken,
  |                               |  TransactionStatus, LedgerPosting, FundingWallets, SettlementPolicy,
  |                               |  TransferCommand, DailyLimit, LimitReservation, OutboxRetryPolicy, ...
  |   domain.port  (interfaces)   |  UserStore, PasswordHasher, TokenIssuer, WalletStore, TransactionStore, LedgerStore,
  |                               |  OutboxStore, DailyLimitStore
  |   domain.exception            |  PlatformException family, ErrorCode
  +-------------------------------+
       ^
       |  implements ports  (repository ---> domain; domain never ---> repository)
  +-------------------------------+
  | repository                    |  UserStoreAdapter, WalletStoreAdapter, TransactionStoreAdapter, LedgerStoreAdapter,
  |                               |  OutboxStoreAdapter, WalletEntity, WalletJpaRepository
  |   repository.redis            |  RedisDailyLimitStore (circuit breaker, fail-closed)
  +-------------------------------+
       |                    |
       v                    v
  [PostgreSQL 16]      [Redis 7]  limit:{wallet_id}:{yyyyMMdd}  (Lua atomic commit, 25h TTL)
  users, wallets, transactions, ledger_entries, outbox_events   (Flyway V1..V5)

  security (implements domain ports; domain and service never depend on it):
    BcryptPasswordHasher ---> PasswordHasher        JwtTokenIssuer ---> TokenIssuer        JwtKeys, JwtProperties (HS256 secret >= 32 bytes)

  config: MetricsConfig (MeterFilter), KafkaConfig (listener factory, topic), OpenApiConfig,
          ClockConfig (Clock bean), RedisLimitConfig (Lua RedisScript bean), RedisWarmup,
          OutboxConfig (OutboxSettings, @EnableScheduling), SecurityConfig (filter chain, JwtDecoder, TokenIssuer,
          PasswordHasher beans), RegistrationConfig (RegistrationSettings from app.wallet.initial-balance)
  messaging: OutboxSweeper (producer) and SettlementConsumer (manual ack, dead-letter on a blocked reversal).
  Kafka: kafka-clients 4.0.0 (root pom property kafka.version); producer acks=all, idempotence on; consumer group.protocol=consumer, manual ack.
  Topics: transactions.settlement (6 partitions), transactions.settlement.dlt (6 partitions).

 ArchUnit-enforced rules (ArchitectureTest):
   domain     ---X--->  api, service, repository, messaging, config, org.springframework.*, jakarta.persistence.*
   service    ---X--->  api, repository, messaging, config
   repository ---X--->  api, service, messaging, config
   api        ---X--->  repository, messaging
   domain + service ---X---> java.lang.RuntimeException, java.lang.IllegalArgumentException (PlatformException root exempt)
   domain + service ---X---> com.platform.core.security, org.springframework.security.*, com.nimbusds.* (service only for the last two)
   classes named *Response ---X---> any field whose name contains "password"
```

---

## 2. Package-by-Package Class Inventory

### 2.1 `com.platform.core.domain` (pure Java)
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `Money` | domain | Immutable `ILS` amount, scale 4, rejects >4 decimals, other currencies, and 12+ integer digits | `InvalidRequestException` |
| `Wallet` | domain | Immutable wallet snapshot; `credit`/`debit` return new instances; customer wallets cannot go negative; carries the owning `userId` (required for `CUSTOMER`, `null` for `SYSTEM_FUNDING`) and an immutable `ZoneId timeZone` (`parseTimeZone` accepts only exact IANA region ids) | `Money`, `WalletType`, `FundingWallets`, `DailyLimit`, `BusinessRuleException`, `InvalidRequestException` |
| `User` | domain | Immutable registered user (`userId`, `PhoneNumber`, name, BCrypt hash, zone); `newUser` validates the name (1..120); `toString` hides the hash and masks the phone | `PhoneNumber`, `InvalidRequestException` |
| `PhoneNumber` | domain | Strict E.164 value object: strips separators, rewrites local `05XXXXXXXX` to `+9725XXXXXXXX`, rejects everything else without echoing the input; `masked()` (`+97250*****67`) is what logs use; `of(raw, field)` names the request field in the error | `InvalidRequestException` |
| `PasswordPolicy` | domain | Password must be 8..72 UTF-8 bytes (BCrypt truncates past 72) | `InvalidRequestException` |
| `RegistrationSettings` | domain | Record `(Money initialBalance)`, non-negative; `hasInitialCredit()` (zero disables the credit) | `Money`, `InvalidRequestException` |
| `IssuedToken` | domain | Record `(token, expiresAt)`; `toString` never prints the token | none |
| `WalletType` | domain | Enum `CUSTOMER`, `SYSTEM_FUNDING` | none |
| `FundingWallets` | domain | 16 deterministic funding wallet ids and shard selection `floorMod(hashCode, 16)` | `InvalidRequestException` |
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
| `PlatformException` | domain | Unchecked root; carries a closed `ErrorCode`, exposes only its safe message, and `logDetail()` (equal to `detail()` unless a subclass must mask personal data in logs) | `ErrorCode` |
| `ErrorCode` | domain | Closed set of error codes with safe client messages (`INVALID_REQUEST`, `VALIDATION_FAILED`, `IDEMPOTENCY_KEY_REQUIRED`, `BUSINESS_RULE_VIOLATION`, `INSUFFICIENT_FUNDS`, `DAILY_LIMIT_EXCEEDED`, `CURRENCY_MISMATCH`, `RESOURCE_NOT_FOUND`, `CONFLICT`, `IDEMPOTENCY_KEY_REUSED`, `EXTERNAL_DEPENDENCY_FAILURE`, `EXTERNAL_DEPENDENCY_UNAVAILABLE`, `AUTHENTICATION_FAILED`, `ACCESS_DENIED`, `PHONE_ALREADY_REGISTERED`, `INTERNAL_ERROR`) | none |
| `InvalidRequestException` | domain | Input errors, HTTP 400. Carries a safe, specific `detail()` and an `errors()` field map built by factories (`field`, `unsupportedValue`, `invalidType`, `missingHeader`, `missingParameter`, `validationFailed`, `malformedBody`); echoed client values are sanitized and truncated to 20 characters | `PlatformException` |
| `BusinessRuleException` | domain | Business rule violations, HTTP 422 (default `BUSINESS_RULE_VIOLATION`, or `INSUFFICIENT_FUNDS`, `DAILY_LIMIT_EXCEEDED`, `CURRENCY_MISMATCH` with a specific detail) | `PlatformException` |
| `ResourceNotFoundException` | domain | Missing resources, HTTP 404; factories `wallet(id)`, `walletOfUser(id)`, `transaction(id)` and `userByPhone(phone)` carry a specific `detail`; `userByPhone` names the full number in the response but overrides `logDetail()` with the masked number | `PlatformException`, `PhoneNumber` |
| `UnauthorizedException` | domain | Authentication failure, HTTP 401, one fixed message for every cause | `PlatformException` |
| `ForbiddenException` | domain | Authenticated but not allowed (not the owner of the source wallet), HTTP 403 | `PlatformException` |
| `ConflictException` | domain | State conflicts, HTTP 409 (default `CONFLICT`, or `IDEMPOTENCY_KEY_REUSED`, `PHONE_ALREADY_REGISTERED`) | `PlatformException` |
| `ExternalDependencyException` | domain | Dependency failure 502 or unavailable 503 | `PlatformException` |

### 2.3 `com.platform.core.domain.port` (interfaces implemented by `repository`)
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `UserStore` | domain port | `insertIfAbsent` (false when the phone is taken), `findById`, `findByPhone` | `User`, `PhoneNumber` |
| `PasswordHasher` | domain port | `hash`, `matches`, `matchesAgainstDummy` (equal hashing work for an unknown account) | none |
| `TokenIssuer` | domain port | `issue(userId)` returns an `IssuedToken` | `IssuedToken` |
| `WalletStore` | domain port | Insert-if-absent (one wallet per user), find by user or id, type-only lookup, `FOR UPDATE` load, ordered multi-wallet lock (`findAllByIdForUpdate`), save balance, atomic funding debit | `Wallet`, `Money`, `WalletType` |
| `DailyLimitStore` | domain port | Ingress gate `checkWithinLimit(walletId, zone, amount)` (read-only), atomic `commit(walletId, zone, amount)` returning a `LimitReservation`, `compensate` | `Money`, `LimitReservation` |
| `TransactionStore` | domain port | `insertIfAbsent` on `(initiator_wallet_id, idempotency_key)` (also stores `reverses_transaction_id`), lookup by key, lookup by id, `markCompletedIfPending`, `markFailedIfPending` (state-machine guarded `UPDATE`s) | `Transaction` |
| `LedgerStore` | domain port | Append one ledger entry with its `balance_after` | `LedgerEntryDraft`, `Money` |
| `OutboxStore` | domain port | Append an event; `claimBatch` (lease, `SKIP LOCKED`), `markPublished`, `recordFailure` (backoff or `DEAD`), `countPending` | `OutboxEvent`, `ClaimedOutboxEvent`, `OutboxRetryPolicy`, `OutboxStatus` |

### 2.4 `com.platform.core.service`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `RegistrationService` | service | `register`: validate input, BCrypt-hash outside the transaction, then ONE transaction: `UserStore.insertIfAbsent` (0 rows ---> 409), `WalletService.createWalletForUser`, `DepositService.deposit` of the initial credit keyed `registration-credit:<userId>`; token issued after commit | `UserStore`, `WalletService`, `DepositService`, `PasswordHasher`, `TokenIssuer`, `RegistrationSettings`, `TransactionTemplate`, `DomainMetrics` |
| `AuthService` | service | `login`: lookup by phone, BCrypt match, token; unknown phone and wrong password both throw the same `UnauthorizedException` after the same hashing work | `UserStore`, `PasswordHasher`, `TokenIssuer`, `DomainMetrics` |
| `UserService` | service | `me(userId)` (valid token of a missing user ---> 401) and `searchByPhone` (404 naming the phone) | `UserStore` |
| `WalletService` | service | Package-private `createWalletForUser` (only used inside the registration transaction) and `walletOf(userId)`; there is no public creation path | `WalletStore` |
| `DepositService` | service | One DB transaction per deposit: key check, idempotency insert, customer lock, credit, funding debit, ledger, outbox | `WalletStore`, `TransactionStore`, `LedgerStore`, `OutboxStore`, `TransactionTemplate`, `DomainMetrics`, `LogContext` |
| `TransferService` | service | P2P transfer: ownership guard (source wallet must belong to the caller, else `ForbiddenException`, before the replay lookup), replay lookup, ingress gate, one DB transaction (ordered wallet lock, Lua limit commit, balances, ledger, outbox); compensates the counter only on a definitive rollback via `afterCompletion(STATUS_ROLLED_BACK)` | `WalletStore`, `TransactionStore`, `LedgerStore`, `OutboxStore`, `DailyLimitStore`, `TransactionTemplate`, `DomainMetrics`, `LogContext` |
| `OutboxService` | service | Short transactions around outbox rows: `claimBatch`, `markPublished`, `recordFailure`, gauge refresh. Never performs Kafka I/O | `OutboxStore`, `OutboxSettings`, `TransactionTemplate`, `DomainMetrics` |
| `SettlementService` | service | `settle(transactionId)`: accepted ---> `UPDATE ... WHERE status = 'PENDING'`; rejected transfer ---> one DB transaction with ordered wallet locks, `FAILED` original, `COMPLETED` `REVERSAL` and two compensating ledger entries, or `REVERSAL_BLOCKED` when the recipient cannot cover it; rejected deposit ---> `REVERSAL_BLOCKED`. Never refunds the Redis daily limit | `TransactionStore`, `WalletStore`, `LedgerStore`, `SettlementPolicy`, `TransactionTemplate`, `DomainMetrics` |
| `AcceptAllSettlementPolicy` | service | Default `SettlementPolicy` bean that accepts every settlement (tests override it with `@Primary`) | `SettlementPolicy` |
| `SettlementOutcome` | service | Enum `COMPLETED`, `ALREADY_SETTLED`, `REVERSED`, `REVERSAL_BLOCKED` (tag values) | none |
| `TransactionQueryService` | service | Reads a transaction for a caller; visible only to the owners of its source or target wallet, otherwise the same 404 as a missing id | `TransactionStore`, `WalletStore` |
| `LoginResult`, `RegistrationResult` | service | Result records `(user, token)` and `(user, wallet, token)` | `User`, `Wallet`, `IssuedToken` |
| `AuthOperation`, `AuthOutcome` | service | Enums `REGISTER`/`LOGIN` and `SUCCESS`/`DUPLICATE`/`BAD_CREDENTIALS`/`FAILURE` (tag values) | none |
| `IdempotencyKeys` | service | Validates the mandatory `Idempotency-Key` (present, at most 64 chars); shared by deposits and transfers | `InvalidRequestException` |
| `DomainMetrics` | service | Records `payments.transactions.total{flow,currency,outcome}`, `payments.transactions.duration{flow,outcome}`, `payments.limit.compensation.total{outcome}`, `payments.limit.gate.rejections.total{flow}`, `payments.outbox.published.total{outcome}`, `payments.outbox.dead.total`, gauge `payments.outbox.pending`, `payments.settlement.total{outcome}`, `payments.settlement.duration{outcome}`, `payments.settlement.reversal.blocked`, `payments.auth.total{operation,outcome}` | `MeterRegistry` |
| `Flow` | service | Enum `USER_REGISTRATION`, `DEPOSIT`, `P2P_TRANSFER`, `SETTLEMENT` (tag values) | none |
| `Outcome` | service | Enum `SUCCESS`, `DUPLICATE_SHORT_CIRCUIT`, `INSUFFICIENT_FUNDS`, `DAILY_LIMIT_EXCEEDED`, `CONFLICT`, `FAILURE` (tag values) | none |
| `DepositResult` | service | Result record `(transaction, replayed)` | `Transaction` |
| `TransferResult` | service | Result record `(transaction, replayed)` | `Transaction` |

### 2.5 `com.platform.core.repository`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `UserStoreAdapter` | repository | Implements `UserStore` with plain JDBC on the insert-only `users` table; `INSERT ... ON CONFLICT (phone_number) DO NOTHING` | `JdbcTemplate` |
| `WalletEntity` | repository | JPA mapping of `wallets` with `@Version` (nullable `user_id`); converts to domain `Wallet` | `Wallet`, `Money` |
| `WalletJpaRepository` | repository | Spring Data repository: by user id, type projection, `PESSIMISTIC_WRITE` lookup | `WalletEntity` |
| `WalletStoreAdapter` | repository | Implements `WalletStore`; native `INSERT ... ON CONFLICT (user_id) DO NOTHING`; ordered `FOR UPDATE` on several wallets; atomic `UPDATE ... RETURNING balance` on funding wallets | `WalletJpaRepository`, `JdbcTemplate` |
| `RedisDailyLimitStore` (`repository.redis`) | repository | Implements `DailyLimitStore` with the Lua script; every Redis call runs through the `redis-limit` circuit breaker and fails closed (`EXTERNAL_DEPENDENCY_UNAVAILABLE`); compensation retries 3 times | `StringRedisTemplate`, `RedisScript<Long>`, `CircuitBreakerRegistry`, `Clock`, `DailyLimit` |
| `TransactionStoreAdapter` | repository | Implements `TransactionStore`; native `INSERT ... ON CONFLICT (initiator_wallet_id, idempotency_key) DO NOTHING`; guarded status `UPDATE`s | `JdbcTemplate` |
| `LedgerStoreAdapter` | repository | Implements `LedgerStore`; inserts into `ledger_entries` | `JdbcTemplate` |
| `OutboxStoreAdapter` | repository | Implements `OutboxStore`; one-statement claim (`WITH ... FOR UPDATE SKIP LOCKED` then `UPDATE ... RETURNING`), publish acknowledgement, failure and `DEAD` accounting, pending count; inserts `payload` as `jsonb` | `JdbcTemplate` |

### 2.6 `com.platform.core.api` and `api.dto`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `AuthController` | api | `POST /api/v1/auth/register` (201, `Cache-Control: no-store`) and `POST /api/v1/auth/login` (200) | `RegistrationService`, `AuthService`, DTOs |
| `UserController` | api | `GET /api/v1/users/me` and `GET /api/v1/users/search?phone=` | `UserService`, `CurrentUser` |
| `WalletController` | api | `GET /api/v1/wallets/me` only (there is no creation or lookup-by-id endpoint) | `WalletService`, `CurrentUser` |
| `CurrentUser` | api | Extracts the user id from the verified JWT subject (a malformed subject is a 401) | `Jwt`, `UnauthorizedException` |
| `ProblemResponseWriter` | api | Writes an RFC-7807 body (`errorCode`, `tid`) and the single WARN line for failures raised inside the security filter chain | `ObjectMapper`, `LogContext` |
| `ProblemAuthenticationEntryPoint` | api | 401 with `WWW-Authenticate: Bearer` and the fixed `Authentication failed.` detail for every token failure | `ProblemResponseWriter` |
| `ProblemAccessDeniedHandler` | api | 403 `ACCESS_DENIED` for an authenticated caller on a denied path | `ProblemResponseWriter` |
| `TransferController` | api | `POST /api/v1/transfers`, reads `Idempotency-Key` and the caller from the JWT, 201 or 200 on replay | `TransferService`, `Money`, `CurrentUser` |
| `TransferRequest`, `TransferResponse` | api | Transfer request and response records | `Transaction` |
| `HttpDebugLoggingFilter` | api | Development aid, active only while `com.platform.core` is `DEBUG`: logs request method, URI, `Idempotency-Key`, body, then response status, duration and body (truncated at 2,000 chars, actuator and API-doc paths skipped) with `TID`/`SID` from the MDC; runs right after `CorrelationFilter`; bodies under `/api/v1/auth/` and `/api/v1/users/` are logged as `<redacted>` and `phone=` in query strings as `<masked>` | `OncePerRequestFilter` |
| `TransactionController` | api | `GET /api/v1/transactions/{transactionId}` for the caller | `TransactionQueryService`, `CurrentUser` |
| `TransactionResponse` | api | Transaction view: type, status, wallets, amount, `failureReason`, `reversesTransactionId` | `Transaction` |
| `GlobalExceptionHandler` | api | Maps `PlatformException` families and framework errors to RFC-7807 `ProblemDetail` with `errorCode` and `tid`. Every 4xx is logged once at `WARN "API error [CODE]: detail"` with the `TID` in the MDC. Every 400 (domain, bean validation, malformed JSON, wrong type, missing header or parameter, raw `IllegalArgumentException`) returns a specific `detail` plus an `errors` map; a 404 names the missing resource and id (`ResourceNotFoundException.wallet(id)`, `.transaction(id)`), never raw exception text, class names, SQL or request values Also maps `NoResourceFoundException` to 404 and uses `PlatformException.logDetail()` for the WARN line (masked phone) | `ErrorCode`, `InvalidRequestException`, `LogContext` |
| `RegisterRequest`, `RegisterResponse`, `LoginRequest`, `LoginResponse` | api | Auth records; the requests redact password, phone and name in `toString`, the responses never carry a password or hash | `RegistrationResult`, `LoginResult` |
| `UserResponse`, `UserSearchResponse`, `WalletResponse` | api | Profile `(userId, phoneNumber, fullName, timeZone)`, public search view `(userId, fullName, phoneNumber)` and wallet view `(walletId, currency, balance)` | `User`, `Wallet` |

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
| `SecurityConfig` | config | Stateless `SecurityFilterChain` (public: auth, docs, health, prometheus, `/error`; `/api/v1/**` authenticated; rest denied; CSRF, sessions, form login, Basic off), HS256 `JwtDecoder`, `TokenIssuer` and `PasswordHasher` beans; warns while the development JWT secret is in use | `ProblemAuthenticationEntryPoint`, `ProblemAccessDeniedHandler`, `JwtKeys`, `JwtProperties` |
| `RegistrationConfig` | config | `WalletProperties` (`app.wallet.initial-balance`, default `1000.0000`) and the `RegistrationSettings` bean; startup fails on a negative or over-precise amount | `RegistrationSettings`, `Money` |
| `daily_limit_commit.lua` (resource) | resource | Atomic check, `INCRBY`, and TTL on the counter; returns `-1` when the limit would be exceeded | none |

### 2.7b `com.platform.core.messaging`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `OutboxSweeper` | messaging | `@Scheduled` relay (`platform.outbox.sweeper.enabled`, poll `100ms`). `sweepOnce()`: claim a leased batch, publish each event to `transactions.settlement` (key `wallet_id`, headers `event-id`, `event-type`, plus `TID`/`SID` from the producer interceptor) outside any DB transaction, then acknowledge or record the failure. At-least-once | `OutboxService`, `KafkaTemplate`, `OutboxSettings`, `LogContext` |
| `SettlementConsumer` | messaging | `@KafkaListener` on `transactions.settlement` (`platform.settlement.consumer.enabled`, manual ack). Restores `TID`/`SID` from the Kafka headers into `LogContext`, reads `transactionId` from the payload, calls `SettlementService.settle`, and acknowledges only afterwards. `REVERSAL_BLOCKED` ---> synchronous publish to `transactions.settlement.dlt` (header `settlement-failure`) before the ack. Any exception skips the ack and goes to the `DefaultErrorHandler` | `SettlementService`, `KafkaTemplate`, `LogContext` |

### 2.7c `com.platform.core.security` (adapters for the security ports)
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `JwtProperties` | security | `app.security.jwt.*` record; rejects a secret under 32 bytes, a non-positive TTL and a blank issuer at startup; `toString` hides the secret | `ConfigurationProperties` |
| `JwtKeys` | security | Builds the HS256 key and the decoder (signature, expiry and issuer validated; `alg=none` rejected) | Nimbus, `JwtProperties` |
| `JwtTokenIssuer` | security | Implements `TokenIssuer`: HS256 JWT with `sub`, `iss`, `iat`, `exp`, `jti` and nothing personal | `JwtProperties`, `Clock` |
| `BcryptPasswordHasher` | security | Implements `PasswordHasher` with `BCryptPasswordEncoder` (default cost 12, `DEFAULT_STRENGTH`); dummy match for unknown accounts | `BCryptPasswordEncoder` |

### 2.8 Module `logs-observability`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `LogContext` | observability | `TID`/`SID` and scoped MDC tags; `wrap` for async propagation | SLF4J `MDC` |
| `CorrelationFilter` | observability | Initializes and clears `TID`/`SID` per HTTP request (`X-TID`, `X-SID`) | `LogContext` |
| `KafkaContextInterceptor` | observability | Propagates `TID`/`SID` through Kafka headers | `LogContext` |
| `MdcTaskDecorator` | observability | Carries MDC across thread pools | `LogContext` |
| `SchedulerSqlLogSuppressionFilter` | observability | Logback `TurboFilter` that silences SQL and bind-parameter logging on `scheduling-*` threads below WARN, so idle pollers (the outbox sweeper) do not spam the console | Logback |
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
| `PhoneNumberTest`, `PasswordPolicyTest`, `RegistrationSettingsTest` | Strict E.164 and local Israeli normalization, no echo of raw input, masking; password byte limits; non-negative bonus |
| `JwtTokenIssuerTest`, `BcryptPasswordHasherTest`, `SecurityDefaultsTest` | HS256 claims and expiry, wrong secret, issuer and expired rejection, 256-bit secret rule, BCrypt cost 12 default and salting, pinned `application.yml` defaults (bcrypt 12, dev-only JWT secret, 1000.0000 bonus) |
| `AuthServiceTest` | Login with fakes: success, wrong password, unknown phone burns the same hashing work and yields the identical exception, malformed phone, metrics |
| `UserStoreIntegrationTest` | Insert, `ON CONFLICT` no-op, find by id and phone, `toString` hides the hash and phone |
| `SecurityIntegrationTest` | 401 for missing, garbage, expired, forged, wrong-issuer and `alg=none` tokens as RFC-7807 JSON with `tid` and one WARN line; 403 for denied paths; public paths open; no session cookie |
| `RegistrationApiIntegrationTest` | 201 with a 1000.0000 credit (own context), double-entry and outbox row, BCrypt hash stored, local number normalized, duplicate phone 409 in any format, 12-way same-phone race, 16 distinct concurrent registrations, no password or phone in logs, metrics |
| `RegistrationRollbackIntegrationTest` | A failing initial credit rolls back the user and wallet; the phone can register afterwards |
| `AuthApiIntegrationTest` | Login, identical 401 for unknown phone and wrong password, zero-bonus registration, 400 diagnostics for every field |
| `UserApiIntegrationTest`, `WalletMeApiIntegrationTest` | `/users/me`, `/users/search` (404 names the phone, log line masked), `/wallets/me`, removed endpoints answer 404 |
| `OwnershipIntegrationTest` | Transfer from another user's wallet 403 and moves nothing, ownership checked before the replay, transaction visible only to its parties |
| `DepositServiceIntegrationTest` | The old deposit endpoint's invariants, now on the service: double-entry, funding shard, outbox, idempotent replay, key reuse, concurrency, reconciliation, metrics |
| `AbstractIntegrationTest`, `AbstractApiIntegrationTest`, `AbstractAuthIntegrationTest`, `UserFixture` | Singleton PostgreSQL, Kafka and Redis containers (BCrypt cost 4 and a zero bonus by default); token, user and wallet fixtures; HTTP helpers |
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

### 3.1 Register (user + wallet + initial credit)
```text
POST /api/v1/auth/register {phoneNumber, fullName, password, timeZone?}      public
  ---> AuthController.register ---> RegistrationService.register         [metrics payments.auth.total REGISTER, LogContext flow=USER_REGISTRATION]
  ---> domain: PhoneNumber.of (E.164, 05XXXXXXXX ---> +9725XXXXXXXX), User.requireFullName, PasswordPolicy.validate, Wallet.parseTimeZone
  ---> PasswordHasher.hash ---> BcryptPasswordHasher (cost 12)                outside any DB transaction
  ---> TransactionTemplate (single ACID transaction)
       1. UserStore.insertIfAbsent  ---> UserStoreAdapter ---> INSERT users ... ON CONFLICT (phone_number) DO NOTHING     0 rows ---> 409 PHONE_ALREADY_REGISTERED (rollback)
       2. WalletService.createWalletForUser ---> WalletStore.insertIfAbsent ---> INSERT wallets (user_id, time_zone) ON CONFLICT (user_id) DO NOTHING
       3. RegistrationSettings.hasInitialCredit ---> DepositService.deposit(wallet, initialBalance, "registration-credit:<userId>")   (section 3.3)
       4. WalletService.walletOf(userId) ---> final balance
     COMMIT ---> deferred trigger checks SUM(amount) = 0
  ---> TokenIssuer.issue ---> JwtTokenIssuer                                  after commit
  <--- 201 {userId, phoneNumber, fullName, timeZone, walletId, currency, balance, token, expiresAt}   Cache-Control: no-store
       Errors: 400 INVALID_REQUEST / VALIDATION_FAILED, 409 PHONE_ALREADY_REGISTERED, 503 (dependency)

POST /api/v1/auth/login {phoneNumber, password}                                public
  ---> AuthController.login ---> AuthService.login                         [metrics payments.auth.total LOGIN]
       UserStore.findByPhone ---> UserStoreAdapter ---> SELECT users
       unknown phone: PasswordHasher.matchesAgainstDummy ---> 401 | wrong password: PasswordHasher.matches false ---> 401 (identical body)
       TokenIssuer.issue
  <--- 200 {token, expiresAt}   Cache-Control: no-store
```

### 3.2 Authenticated Reads (profile, search, wallet)
```text
Every request below passes the Spring Security chain first (section 3.8).
GET /api/v1/users/me                ---> UserController.me ---> CurrentUser.id(jwt) ---> UserService.me ---> UserStore.findById     <--- 200 | 401 (user no longer exists)
GET /api/v1/users/search?phone=     ---> UserController.search ---> UserService.searchByPhone ---> PhoneNumber.of(raw, "phone") ---> UserStore.findByPhone
                                         <--- 200 {userId, fullName, phoneNumber} | 400 | 404 "User with phone number <phone> was not found." (WARN log shows the masked number)
GET /api/v1/wallets/me              ---> WalletController.me ---> WalletService.walletOf(userId) ---> WalletStore.findByUserId ---> SELECT wallets
                                         <--- 200 {walletId, currency, balance} | 404
```

### 3.3 Deposit (internal only, no endpoint)
```text
Callers: RegistrationService (initial credit) and tests.   Idempotency key mandatory (<= 64 chars)
  ---> DepositService.deposit(walletId, Money, idempotencyKey)                [metrics flow=DEPOSIT, LogContext account_id/idempotency_key/flow/step]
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
  <--- DepositResult (transaction, replayed)   Within registration it joins the registration transaction (PROPAGATION_REQUIRED).
  Redis: not used.  Kafka: not used here (the outbox row is relayed by the sweeper, section 3.5).
```

### 3.4 P2P Transfer
```text
POST /api/v1/transfers {sourceWalletId, targetWalletId, amount}   Header: Idempotency-Key (mandatory)   Bearer token required
  ---> TransferController.transfer ---> CurrentUser.id(jwt)
  ---> TransferService.transfer(callerUserId, ...)   [metrics flow=P2P_TRANSFER, LogContext account_id/idempotency_key/flow/step]
       IdempotencyKeys.require ---> TransferCommand.of (400 / 422 self-transfer)
       Ownership guard: WalletStore.findById(source).userId == caller, else 403 ACCESS_DENIED (unknown and funding wallets answer 403 too); runs BEFORE the replay lookup
       RequestHash.transfer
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
GET /api/v1/transactions/{transactionId}   Bearer token required
  ---> TransactionController.get ---> TransactionQueryService.get(callerUserId, id) ---> TransactionStore.findById ---> SELECT transactions
       party check: WalletStore.findById(source / target).userId == caller, otherwise the same 404 as a missing transaction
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

### 3.8 Security Filter Chain (every HTTP request)
```text
CorrelationFilter (TID, SID)  --->  HttpDebugLoggingFilter (DEBUG only; auth and user bodies redacted)  --->  Spring Security chain (SecurityConfig)
  permitAll : /api/v1/auth/**, /swagger-ui/**, /swagger-ui.html, /v3/api-docs/**, /actuator/health/**, /actuator/prometheus, /error
  authenticated : /api/v1/**   ---> BearerTokenAuthenticationFilter ---> JwtDecoder (JwtKeys: HS256, signature, exp, iss)
  denyAll : everything else
  failure ---> ProblemAuthenticationEntryPoint (401 AUTHENTICATION_FAILED, WWW-Authenticate: Bearer)
          ---> ProblemAccessDeniedHandler (403 ACCESS_DENIED)       both through ProblemResponseWriter: RFC-7807 body with errorCode and tid, one WARN line
  success ---> controller; the user id is the JWT subject (CurrentUser.id)
```

## 4. Database Map

| Flyway file | Table | Mapped by | Notes |
|---|---|---|---|
| `V1__users.sql` | `users` | `UserStoreAdapter` (JDBC; insert-only, no JPA entity) | `UNIQUE (phone_number)`, `CHECK` strict E.164 and non-blank name, `time_zone` default `Asia/Jerusalem`, BCrypt `password_hash` |
| `V2__wallets.sql` | `wallets` | `WalletEntity` (JPA, `ddl-auto=validate`) | `CHECK (wallet_type = 'SYSTEM_FUNDING' OR balance >= 0)`, nullable `user_id` with `FOREIGN KEY` to `users`, `UNIQUE (user_id)`, `ck_wallets_owner` (funding wallets have no user, customer wallets always do), `time_zone VARCHAR(64) NOT NULL DEFAULT 'Asia/Jerusalem'` (immutable, `updatable = false`), seeds 16 funding wallets |
| `V3__transactions.sql` | `transactions` | `TransactionStoreAdapter` (JDBC) | `UNIQUE (initiator_wallet_id, idempotency_key)`, status state machine check, partial index on `PENDING`; `uq_transactions_reverses` (partial unique on `reverses_transaction_id`: a transaction is reversed at most once) |
| `V4__ledger_entries.sql` | `ledger_entries` | `LedgerStoreAdapter` (JDBC) | Signed amounts, `UNIQUE (transaction_id, entry_type)`, immutability trigger, deferred zero-sum trigger |
| `V5__outbox_events.sql` | `outbox_events` | `OutboxStoreAdapter` (JDBC) | `locked_until`, `retry_count`, `tid` (request correlation id), partial claim index |

---

## 5. Observability Wiring (Implemented)
- Dev verbosity: `application.yml` defaults `com.platform.core`, `org.hibernate.SQL`, `org.hibernate.orm.jdbc.bind`, `JdbcTemplate` and `StatementCreatorUtils` to DEBUG/TRACE (override with `LOG_LEVEL_CORE`, `LOG_LEVEL_SQL`, `LOG_LEVEL_SQL_BIND`; tests keep SQL tracing at INFO); services, consumer and sweeper log step-by-step `debug` checkpoints.
- Logs: `LogContext` tags `flow`, `step` (`IDEMPOTENCY_CHECK`, `LIMIT_GATE`, `BALANCE_LOCK`, `LIMIT_COMMIT`, `LEDGER_COMMIT`, `DEPOSIT_COMMIT`, `WALLET_INSERT`, `REGISTER`, `LOGIN`), `flow` also `USER_REGISTRATION` and `AUTH`, `account_id`, `idempotency_key` in the services; phone numbers only masked (`+97250*****67`), never a password, hash or token; `TID`/`SID` from `CorrelationFilter`.
- Metrics: `payments.transactions.total{flow,currency,outcome}`, `payments.transactions.duration{flow,outcome}`, `payments.limit.compensation.total{outcome}`, `payments.limit.gate.rejections.total{flow}`, `payments.settlement.total{outcome}`, `payments.settlement.duration{outcome}`, `payments.settlement.reversal.blocked` and `payments.auth.total{operation,outcome}` via `DomainMetrics`. Bounded by `MetricsConfig`. Settlement logs carry `flow=SETTLEMENT`, `step` (`CONSUME`, `SETTLE`, `SETTLE_REVERSE`, `SETTLE_DLT`), `transaction_id`, `event_type`, and the original `TID`.
- Resilience: Resilience4j circuit breaker `redis-limit` (`application.yml`) around every Redis call; Redis socket connect timeout `spring.data.redis.connect-timeout` = `REDIS_CONNECT_TIMEOUT`, default `500ms`; command timeout `spring.data.redis.timeout` = `REDIS_COMMAND_TIMEOUT`, default `200ms` (kept separate so the connection handshake cannot fail on a command-sized timeout).
- Security failures (401/403) are written by `ProblemResponseWriter` with the same body shape and the same WARN line; `HttpDebugLoggingFilter` redacts auth and user bodies.
- Errors: every failure goes through `GlobalExceptionHandler` as `ProblemDetail` with `errorCode` and `tid`; every 4xx is also logged at `WARN` (`API error [CODE]: detail`) with the `TID` in the MDC.

## 6. Not Yet Implemented
- A real settlement rail: `AcceptAllSettlementPolicy` simulates it, so the reversal path is exercised only by tests that override the policy.
- Automated handling of the dead-letter topic (replay or operator tooling). Blocked reversals stay `PENDING` and are visible in `transactions.settlement.dlt` and `payments.settlement.reversal.blocked`.
- Rate limiting and lockout on `/auth/login` and `/users/search`, token refresh and revocation, roles.
- A catch-all `405` mapping (a wrong method on a mapped path is still reported as `500`).
- Multi-currency, withdrawals (out of scope in `DESIGN.md`).

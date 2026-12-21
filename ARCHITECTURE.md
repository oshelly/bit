# Architecture Map (Implemented Code)

Bird's-eye blueprint of what is **implemented today** (users and JWT authentication, registration with an automatic funded wallet, P2P transfers by recipient phone number (sender = JWT user; the Redis daily limit was removed in Slice 2), outbox sweeper to Kafka, idempotent settlement consumer with reversal and dead-letter handling, transaction query and paginated history, payment requests (create, list, accept, reject), Flyway `V1`..`V6`, exception hierarchy). The intended design lives in `DESIGN.md`. Maintained per `.claude/skills/architecture-map-sync/SKILL.md`.

Status: Slices 3 and 4 complete (payment requests, paginated transaction history, README and diagrams) on top of Slice 2 (API sub-packages, P2P transfer by phone number, Redis removed). Verified with `mvn verify` GREEN on 2026-12-21: 368 core-service tests and 6 logs-observability tests, no failures, JaCoCo gate met (80% line, 75% branch), including the Testcontainers integration tests of Slices 2, 3 and 4. Slice 1 was verified with `mvn verify` GREEN earlier. See section 6 for what is still open.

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
  | api.controller               |  AuthController, UserController, WalletController (/me), TransferController, TransactionController, PaymentRequestController
  | api.advice  api.dto          |  GlobalExceptionHandler (RestControllerAdvice) ; request and response records
  | api.filter  api.security     |  HttpDebugLoggingFilter ; CurrentUser, ProblemResponseWriter, Problem* security handlers
  +-------------------------------+
       |  ---> service only (never repository, never messaging)
       v
  +-------------------------------+
  | service                       |  RegistrationService, AuthService, UserService, WalletService, DepositService, TransferExecutor,
  |                               |  TransferService, PaymentRequestService, TransactionHistoryService, OutboxService, SettlementService, TransactionQueryService,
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
  |                               |  TransferCommand, TransferRules, PaymentRequest, PaymentRequestStatus, TransactionDirection, PageResult, OutboxRetryPolicy, ...
  |   domain.port  (interfaces)   |  UserStore, PasswordHasher, TokenIssuer, WalletStore, TransactionStore, LedgerStore, PaymentRequestStore,
  |                               |  OutboxStore
  |   domain.exception            |  PlatformException family, ErrorCode
  +-------------------------------+
       ^
       |  implements ports  (repository ---> domain; domain never ---> repository)
  +-------------------------------+
  | repository                    |  UserStoreAdapter, WalletStoreAdapter, TransactionStoreAdapter, LedgerStoreAdapter, PaymentRequestStoreAdapter,
  |                               |  OutboxStoreAdapter, WalletEntity, WalletJpaRepository
  +-------------------------------+
       |
       v
  [PostgreSQL 16]   (Redis is not used; velocity limiting is TBD, DESIGN.md section 5)
  users, wallets, transactions, ledger_entries, outbox_events, payment_requests   (Flyway V1..V6)

  security (implements domain ports; domain and service never depend on it):
    BcryptPasswordHasher ---> PasswordHasher        JwtTokenIssuer ---> TokenIssuer        JwtKeys, JwtProperties (HS256 secret >= 32 bytes)

  config: MetricsConfig (MeterFilter), KafkaConfig (listener factory, topic), OpenApiConfig,
          ClockConfig (Clock bean),
          OutboxConfig (OutboxSettings, @EnableScheduling), SecurityConfig (filter chain, JwtDecoder, TokenIssuer,
          PasswordHasher beans), RegistrationConfig (RegistrationSettings from app.wallet.initial-balance)
  messaging: OutboxSweeper (producer) and SettlementConsumer (manual ack, dead-letter on a blocked reversal).
  Kafka: kafka-clients 4.0.0 (root pom property kafka.version); producer acks=all, idempotence on; consumer group.protocol=consumer, manual ack.
  Topics: transactions.settlement (6 partitions), transactions.settlement.dlt (6 partitions).

 ArchUnit-enforced rules (ArchitectureTest):
   RestController ---> api.controller ; RestControllerAdvice ---> api.advice ; OncePerRequestFilter in api ---> api.filter ; *Request/*Response ---> api.dto
   nothing ---X---> org.springframework.data.redis.*, io.lettuce.*, redis.clients.*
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
| `Wallet` | domain | Immutable wallet snapshot (`DEFAULT_ZONE = Asia/Jerusalem`); `credit`/`debit` return new instances; customer wallets cannot go negative; carries the owning `userId` (required for `CUSTOMER`, `null` for `SYSTEM_FUNDING`) and an immutable `ZoneId timeZone` (`parseTimeZone` accepts only exact IANA region ids) | `Money`, `WalletType`, `FundingWallets`, `DailyLimit`, `BusinessRuleException`, `InvalidRequestException` |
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
| `TransferCommand` | domain | Validated transfer request: ids and positive amount (400), source differs from target (422 `SELF_TRANSFER_NOT_ALLOWED`) | `Money`, `InvalidRequestException`, `BusinessRuleException` |
| `TransferRules` | domain | Pure cross-wallet transfer invariant `requireSameCurrency` (`CURRENCY_MISMATCH`, 422); called by `TransferService` right after both wallets are locked | `Wallet`, `BusinessRuleException` |
| `PaymentRequest` | domain | Record of a payment request (requester, payer, `Money`, note, status, linked `transactionId`, idempotency key and hash); factories `pending`, `accepted(transactionId)`, `rejected()` (both go through the state machine); `isPayer` | `Money`, `PaymentRequestStatus` |
| `PaymentRequestStatus` | domain | State machine `PENDING -> ACCEPTED / REJECTED`, terminal states final; an illegal move is `BusinessRuleException(INVALID_STATE_TRANSITION)` | `BusinessRuleException` |
| `PaymentRequestRole` | domain | Enum `INCOMING`, `OUTGOING`, `ALL` (list filter) | none |
| `TransactionDirection` | domain | Enum `INCOMING`, `OUTGOING`, `SYSTEM_CREDIT`; pure rule `of(callerIsSource, sourceIsFundingWallet)` | none |
| `TransactionHistoryItem`, `PageResult<T>` | domain | History line with counterparty (null for `SYSTEM_CREDIT`) and a zero-based page with `totalPages()` | `Money`, `PhoneNumber` |
| `TransactionHistoryFilter` | domain | Record of the optional history criteria `(from, to, type, status)`; `of(...)` rejects `from` after `to` with `InvalidRequestException.field("from", ...)` (equal bounds are allowed); `none()` | `InvalidRequestException`, `TransactionType`, `TransactionStatus` |

### 2.2 `com.platform.core.domain.exception`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `PlatformException` | domain | Unchecked root; carries a closed `ErrorCode`, exposes only its safe message, and `logDetail()` (equal to `detail()` unless a subclass must mask personal data in logs) | `ErrorCode` |
| `ErrorCode` | domain | Closed set of error codes with safe client messages (`INVALID_REQUEST`, `VALIDATION_FAILED`, `IDEMPOTENCY_KEY_REQUIRED`, `BUSINESS_RULE_VIOLATION`, `INSUFFICIENT_FUNDS`, `SELF_TRANSFER_NOT_ALLOWED`, `CURRENCY_MISMATCH`, `INVALID_STATE_TRANSITION`, `RESOURCE_NOT_FOUND`, `CONFLICT`, `IDEMPOTENCY_KEY_REUSED`, `EXTERNAL_DEPENDENCY_FAILURE`, `EXTERNAL_DEPENDENCY_UNAVAILABLE`, `AUTHENTICATION_FAILED`, `ACCESS_DENIED`, `PHONE_ALREADY_REGISTERED`, `INTERNAL_ERROR`) | none |
| `InvalidRequestException` | domain | Input errors, HTTP 400. Carries a safe, specific `detail()` and an `errors()` field map built by factories (`field`, `unsupportedValue`, `invalidType`, `missingHeader`, `missingParameter`, `validationFailed`, `malformedBody`); echoed client values are sanitized and truncated to 20 characters | `PlatformException` |
| `BusinessRuleException` | domain | Business rule violations, HTTP 422 (default `BUSINESS_RULE_VIOLATION`, or `INSUFFICIENT_FUNDS`, `SELF_TRANSFER_NOT_ALLOWED`, `CURRENCY_MISMATCH`, `INVALID_STATE_TRANSITION` with a specific detail) | `PlatformException` |
| `ResourceNotFoundException` | domain | Missing resources, HTTP 404; factories `wallet(id)`, `walletOfUser(id)`, `transaction(id)`, `paymentRequest(id)` and `userByPhone(phone)` carry a specific `detail`; `userByPhone` names the full number in the response but overrides `logDetail()` with the masked number | `PlatformException`, `PhoneNumber` |
| `UnauthorizedException` | domain | Authentication failure, HTTP 401, one fixed message for every cause | `PlatformException` |
| `ForbiddenException` | domain | Authenticated but not allowed, HTTP 403 (thrown when a non-payer accepts or rejects a payment request) | `PlatformException` |
| `ConflictException` | domain | State conflicts, HTTP 409 (default `CONFLICT`, or `IDEMPOTENCY_KEY_REUSED`, `PHONE_ALREADY_REGISTERED`) | `PlatformException` |
| `ExternalDependencyException` | domain | Dependency failure 502 or unavailable 503 | `PlatformException` |

### 2.3 `com.platform.core.domain.port` (interfaces implemented by `repository`)
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `UserStore` | domain port | `insertIfAbsent` (false when the phone is taken), `findById`, `findByPhone` | `User`, `PhoneNumber` |
| `PasswordHasher` | domain port | `hash`, `matches`, `matchesAgainstDummy` (equal hashing work for an unknown account) | none |
| `TokenIssuer` | domain port | `issue(userId)` returns an `IssuedToken` | `IssuedToken` |
| `WalletStore` | domain port | Insert-if-absent (one wallet per user), find by user or id, type-only lookup, `FOR UPDATE` load, ordered multi-wallet lock (`findAllByIdForUpdate`), save balance, atomic funding debit | `Wallet`, `Money`, `WalletType` |
| `TransactionStore` | domain port | `insertIfAbsent` on `(initiator_wallet_id, idempotency_key)` (also stores `reverses_transaction_id`), lookup by key, lookup by id, `markCompletedIfPending`, `markFailedIfPending` (state-machine guarded `UPDATE`s), `findHistory(walletId, filter, page, size)` (paginated, filtered by `TransactionHistoryFilter`, counterparty resolved) | `Transaction` |
| `LedgerStore` | domain port | Append one ledger entry with its `balance_after` | `LedgerEntryDraft`, `Money` |
| `OutboxStore` | domain port | Append an event; `claimBatch` (lease, `SKIP LOCKED`), `markPublished`, `recordFailure` (backoff or `DEAD`), `countPending` | `OutboxEvent`, `ClaimedOutboxEvent`, `OutboxRetryPolicy`, `OutboxStatus` |
| `PaymentRequestStore` | domain port | `insertIfAbsent` on `(requester_id, idempotency_key)`, `findByIdempotencyKey`, `findByIdForUpdate` (`FOR UPDATE`), guarded `markAccepted` / `markRejected` (`WHERE status = 'PENDING'`), `findPage(user, role, status, page, size)` | `PaymentRequest`, `PageResult` |

### 2.4 `com.platform.core.service`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `RegistrationService` | service | `register`: validate input, BCrypt-hash outside the transaction, then ONE transaction: `UserStore.insertIfAbsent` (0 rows ---> 409), `WalletService.createWalletForUser`, `DepositService.deposit` of the initial credit keyed `registration-credit:<userId>`; token issued after commit | `UserStore`, `WalletService`, `DepositService`, `PasswordHasher`, `TokenIssuer`, `RegistrationSettings`, `TransactionTemplate`, `DomainMetrics` |
| `AuthService` | service | `login`: lookup by phone, BCrypt match, token; unknown phone and wrong password both throw the same `UnauthorizedException` after the same hashing work | `UserStore`, `PasswordHasher`, `TokenIssuer`, `DomainMetrics` |
| `UserService` | service | `me(userId)` (valid token of a missing user ---> 401) and `searchByPhone` (404 naming the phone) | `UserStore` |
| `WalletService` | service | Package-private `createWalletForUser` (only used inside the registration transaction) and `walletOf(userId)`; there is no public creation path | `WalletStore` |
| `DepositService` | service | One DB transaction per deposit: key check, idempotency insert, customer lock, credit, funding debit, ledger, outbox | `WalletStore`, `TransactionStore`, `LedgerStore`, `OutboxStore`, `TransactionTemplate`, `DomainMetrics`, `LogContext` |
| `TransferService` | service | P2P transfer by phone: `transfer(callerUserId, recipientPhoneNumber, amount, key)`. Validates key, amount and phone (E.164), resolves the sender wallet from the caller and the recipient wallet from the phone (404 naming the phone), self-transfer 422, replay lookup, then ONE transaction that calls `TransferExecutor`. No Redis | `UserStore`, `WalletStore`, `TransactionStore`, `TransferExecutor`, `TransactionTemplate`, `DomainMetrics`, `LogContext` |
| `TransferExecutor` | service | Package-private money movement shared by `TransferService` and `PaymentRequestService`; MUST run inside an open DB transaction: customer-wallet checks, idempotent `INSERT`, ordered wallet lock (one statement), `CURRENCY_MISMATCH`, `INSUFFICIENT_FUNDS`, balances, zero-sum ledger pair, outbox `TRANSFER_CREATED`; `replay(existing, hash)` returns the stored result or `409` | `WalletStore`, `TransactionStore`, `LedgerStore`, `OutboxStore`, `LogContext` |
| `PaymentRequestService` | service | `create` (key, amount, phone and note validation; payer by phone 404; self 422; replay or 409 by SHA-256 hash), `list` (caller only, role and status filters, page 0.. and size 1..100), `accept` and `reject` (one transaction: `FOR UPDATE` on the request row, payer check 403, state machine; accept runs `TransferExecutor` payer to requester under the key `payment-request:<requestId>`, links `transaction_id`, `ACCEPTED`; replay by state) | `UserStore`, `WalletStore`, `PaymentRequestStore`, `TransferExecutor`, `TransactionTemplate`, `DomainMetrics`, `LogContext` |
| `PaymentRequestResult`, `PaymentRequestOperation`, `Paging` | service | Result record `(request, replayed)`, metric tag enum `CREATE`/`ACCEPT`/`REJECT`/`LIST`, and the shared `page >= 0`, `1 <= size <= 100` validation | `PaymentRequest` |
| `TransactionHistoryService` | service | `list(callerUserId, from, to, type, status, page, size)`: validates paging, builds and validates the `TransactionHistoryFilter` (400 before any query), derives the caller's own wallet (404 if none) and reads `TransactionStore.findHistory`; the wallet never comes from input | `WalletStore`, `TransactionStore`, `Paging` |
| `OutboxService` | service | Short transactions around outbox rows: `claimBatch`, `markPublished`, `recordFailure`, gauge refresh. Never performs Kafka I/O | `OutboxStore`, `OutboxSettings`, `TransactionTemplate`, `DomainMetrics` |
| `SettlementService` | service | `settle(transactionId)`: accepted ---> `UPDATE ... WHERE status = 'PENDING'`; rejected transfer ---> one DB transaction with ordered wallet locks, `FAILED` original, `COMPLETED` `REVERSAL` and two compensating ledger entries, or `REVERSAL_BLOCKED` when the recipient cannot cover it; rejected deposit ---> `REVERSAL_BLOCKED`. Never refunds the Redis daily limit | `TransactionStore`, `WalletStore`, `LedgerStore`, `SettlementPolicy`, `TransactionTemplate`, `DomainMetrics` |
| `AcceptAllSettlementPolicy` | service | Default `SettlementPolicy` bean that accepts every settlement (tests override it with `@Primary`) | `SettlementPolicy` |
| `SettlementOutcome` | service | Enum `COMPLETED`, `ALREADY_SETTLED`, `REVERSED`, `REVERSAL_BLOCKED` (tag values) | none |
| `TransactionQueryService` | service | Reads a transaction for a caller; visible only to the owners of its source or target wallet, otherwise the same 404 as a missing id | `TransactionStore`, `WalletStore` |
| `LoginResult`, `RegistrationResult` | service | Result records `(user, token)` and `(user, wallet, token)` | `User`, `Wallet`, `IssuedToken` |
| `AuthOperation`, `AuthOutcome` | service | Enums `REGISTER`/`LOGIN` and `SUCCESS`/`DUPLICATE`/`BAD_CREDENTIALS`/`FAILURE` (tag values) | none |
| `IdempotencyKeys` | service | Validates the mandatory `Idempotency-Key` (present, at most 64 chars); shared by deposits and transfers | `InvalidRequestException` |
| `DomainMetrics` | service | Records `payments.transactions.total{flow,currency,outcome}`, `payments.transactions.duration{flow,outcome}`, `payments.outbox.published.total{outcome}`, `payments.outbox.dead.total`, gauge `payments.outbox.pending`, `payments.settlement.total{outcome}`, `payments.settlement.duration{outcome}`, `payments.settlement.reversal.blocked`, `payments.auth.total{operation,outcome}`, `payments.payment_requests.total{operation,outcome}` | `MeterRegistry` |
| `Flow` | service | Enum `USER_REGISTRATION`, `DEPOSIT`, `P2P_TRANSFER`, `SETTLEMENT`, `PAYMENT_REQUEST` (tag values) | none |
| `Outcome` | service | Enum `SUCCESS`, `DUPLICATE_SHORT_CIRCUIT`, `INSUFFICIENT_FUNDS`, `CONFLICT`, `FAILURE` (tag values) | none |
| `DepositResult` | service | Result record `(transaction, replayed)` | `Transaction` |
| `TransferResult` | service | Result record `(transaction, replayed)` | `Transaction` |

### 2.5 `com.platform.core.repository`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `UserStoreAdapter` | repository | Implements `UserStore` with plain JDBC on the insert-only `users` table; `INSERT ... ON CONFLICT (phone_number) DO NOTHING` | `JdbcTemplate` |
| `WalletEntity` | repository | JPA mapping of `wallets` with `@Version` (nullable `user_id`); converts to domain `Wallet` | `Wallet`, `Money` |
| `WalletJpaRepository` | repository | Spring Data repository: by user id, type projection, `PESSIMISTIC_WRITE` lookup | `WalletEntity` |
| `WalletStoreAdapter` | repository | Implements `WalletStore`; native `INSERT ... ON CONFLICT (user_id) DO NOTHING`; ordered `FOR UPDATE` on several wallets; atomic `UPDATE ... RETURNING balance` on funding wallets | `WalletJpaRepository`, `JdbcTemplate` |
| `TransactionStoreAdapter` | repository | Implements `TransactionStore`; native `INSERT ... ON CONFLICT (initiator_wallet_id, idempotency_key) DO NOTHING`; guarded status `UPDATE`s; `findHistory`: `transactions` joined to the source wallet (funding or not) and, through the counterparty wallet, to `users`, `WHERE source = ? OR target = ?`, `ORDER BY created_at DESC, transaction_id DESC LIMIT/OFFSET`, plus a `COUNT(*)` | `JdbcTemplate` |
| `LedgerStoreAdapter` | repository | Implements `LedgerStore`; inserts into `ledger_entries` | `JdbcTemplate` |
| `PaymentRequestStoreAdapter` | repository | Implements `PaymentRequestStore` with JDBC: `INSERT ... ON CONFLICT (requester_id, idempotency_key) DO NOTHING`, `SELECT ... FOR UPDATE`, guarded status `UPDATE`s, dynamic `WHERE` for role and status with `COUNT(*)` and `ORDER BY created_at DESC, request_id DESC LIMIT/OFFSET` | `JdbcTemplate` |
| `OutboxStoreAdapter` | repository | Implements `OutboxStore`; one-statement claim (`WITH ... FOR UPDATE SKIP LOCKED` then `UPDATE ... RETURNING`), publish acknowledgement, failure and `DEAD` accounting, pending count; inserts `payload` as `jsonb` | `JdbcTemplate` |

### 2.6 `com.platform.core.api.*` (`controller`, `advice`, `dto`, `filter`, `security`)
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `AuthController` | api | `POST /api/v1/auth/register` (201, `Cache-Control: no-store`) and `POST /api/v1/auth/login` (200) | `RegistrationService`, `AuthService`, DTOs |
| `UserController` | api | `GET /api/v1/users/me` and `GET /api/v1/users/search?phone=` | `UserService`, `CurrentUser` |
| `WalletController` | api | `GET /api/v1/wallets/me` only (there is no creation or lookup-by-id endpoint) | `WalletService`, `CurrentUser` |
| (OpenAPI annotations) | api | Every controller carries `@Tag`, `@Operation` and `@ApiResponses`; POST bodies carry named `@ExampleObject`s; every DTO field carries `@Schema(description, example)`. Documentation only: no behavior change |
| `CurrentUser` (`api.security`) | api | Extracts the user id from the verified JWT subject (a malformed subject is a 401) | `Jwt`, `UnauthorizedException` |
| `ProblemResponseWriter` | api | Writes an RFC-7807 body (`errorCode`, `tid`) and the single WARN line for failures raised inside the security filter chain | `ObjectMapper`, `LogContext` |
| `ProblemAuthenticationEntryPoint` | api | 401 with `WWW-Authenticate: Bearer` and the fixed `Authentication failed.` detail for every token failure | `ProblemResponseWriter` |
| `ProblemAccessDeniedHandler` | api | 403 `ACCESS_DENIED` for an authenticated caller on a denied path | `ProblemResponseWriter` |
| `TransferController` | api | `POST /api/v1/transfers` `{recipientPhoneNumber, amount, currency?}`; reads `Idempotency-Key` and the caller from the JWT, currency defaults to ILS, 201 or 200 on replay | `TransferService`, `Money`, `CurrentUser` |
| `TransferRequest`, `TransferResponse` | api.dto | Request `(recipientPhoneNumber, amount, currency?)` and response records | `Transaction` |
| `HttpDebugLoggingFilter` | api | Development aid, active only while `com.platform.core` is `DEBUG`: logs request method, URI, `Idempotency-Key`, body, then response status, duration and body (truncated at 2,000 chars, actuator and API-doc paths skipped) with `TID`/`SID` from the MDC; runs right after `CorrelationFilter`; bodies under `/api/v1/auth/` and `/api/v1/users/` are logged as `<redacted>` and `phone=` in query strings as `<masked>` | `OncePerRequestFilter` |
| `TransactionController` | api | `GET /api/v1/transactions` (history of the caller's wallet; query `page` default 0, `size` default 20, optional `from`, `to` (ISO-8601 `Instant`), `type`, `status`) and `GET /api/v1/transactions/{transactionId}` | `TransactionHistoryService`, `TransactionQueryService`, `CurrentUser` |
| `PaymentRequestController` | api | `POST /api/v1/payment-requests` (201, 200 replay), `GET` (page, size, `role`, `status`), `POST /{id}/accept` (needs `Idempotency-Key`), `POST /{id}/reject`; the caller is always the JWT user | `PaymentRequestService`, `Money`, `CurrentUser` |
| `CreatePaymentRequestRequest`, `PaymentRequestResponse`, `PageResponse<T>`, `TransactionHistoryItemResponse` | api.dto | Create body `(payerPhoneNumber, amount, currency?, note?)`, request view with `transactionId`, generic page `(items, page, size, totalElements, totalPages)`, history line with a nullable `counterparty (phoneNumber, fullName)` | domain records |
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
| `OpenApiConfig` | config | OpenAPI metadata and the shared documentation pieces: API description with a "try it out in 3 steps" guide and the conventions (versioning, idempotency, error format), the `bearerAuth` JWT scheme as a global requirement (public auth endpoints opt out), tag descriptions, the `ProblemDetail` (RFC-7807) component schema, an `OperationCustomizer` that points every 4xx and 5xx response at it and adds the common `401`, and the ignore rule for `@AuthenticationPrincipal` | springdoc |
| `ClockConfig` | config | `Clock` bean (UTC) used by the JWT issuer and security config | `Clock` |
| `SecurityConfig` | config | Stateless `SecurityFilterChain` (public: auth, docs, health, prometheus, `/error`; `/api/v1/**` authenticated; rest denied; CSRF, sessions, form login, Basic off), HS256 `JwtDecoder`, `TokenIssuer` and `PasswordHasher` beans; warns while the development JWT secret is in use | `ProblemAuthenticationEntryPoint`, `ProblemAccessDeniedHandler`, `JwtKeys`, `JwtProperties` |
| `RegistrationConfig` | config | `WalletProperties` (`app.wallet.initial-balance`, default `1000.0000`) and the `RegistrationSettings` bean; startup fails on a negative or over-precise amount | `RegistrationSettings`, `Money` |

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
| `ErrorCodeMappingTest` (`api.advice`) | HTTP status, `errorCode`, `tid`, safe detail per exception family (incl. `SELF_TRANSFER_NOT_ALLOWED` and `CURRENCY_MISMATCH` 422) |
| `TransferRulesTest` | Same-currency rule and its `CURRENCY_MISMATCH` detail |
| `TransferExistingWalletsIntegrationTest` | Regression: transfers between existing wallets never answer 404; unfunded source is 422; unknown recipient phone is a 404 naming the phone |
| `TransferServiceTest` | Fast, mocked ports: happy path with zero-sum ledger and outbox, E.164 and local phone resolve the same recipient, ordered lock, unknown phone 404, self transfer 422, insufficient funds, currency mismatch, replay, key reuse 409, missing or oversized key 400, bad phone 400, sender always the JWT user |
| `HttpDebugLoggingFilterTest` (`api.filter`), `VerboseLoggingDefaultsTest` | Debug filter logging, MDC, pass-through, debug-off, skipped paths, truncation, failing chain; verbose `application.yml` defaults |
| `GlobalExceptionHandlerTest` (`api.advice`) | Exact 400 `detail` and `errors` map for every source (validation, domain field, header, parameter, path type, malformed body, hostile value), no leaked internals, the single `WARN` log line with `TID`, no `WARN` for 422 or 404 |
| `BadRequestDiagnosticsIntegrationTest` | The same diagnostics on the real wallet, deposit, transfer and transaction endpoints, including malformed JSON (previously a 500) |
| `ArchitectureTest` | Layer, exception and API package ArchUnit rules; nothing depends on Redis |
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
| `OwnershipIntegrationTest` | Transaction visible only to its parties (the old wallet-ownership 403 cases were removed with the request shape) |
| `DepositServiceIntegrationTest` | The old deposit endpoint's invariants, now on the service: double-entry, funding shard, outbox, idempotent replay, key reuse, concurrency, reconciliation, metrics |
| `AbstractIntegrationTest`, `AbstractApiIntegrationTest`, `AbstractAuthIntegrationTest`, `UserFixture` | Singleton PostgreSQL and Kafka containers (BCrypt cost 4 and a zero bonus by default); token, user and wallet fixtures; HTTP helpers |
| `CoreServiceApplicationTests` | Health and OpenAPI smoke |
| `OpenApiDocumentationTest` | Fast (no Docker): `@WebMvcTest` slice with the six controllers, mocked services and springdoc. Asserts every operation has a summary and a real description; protected operations require `bearerAuth` and `/auth/**` is public; every request body has named examples that deserialize into the DTO, pass Bean Validation and use valid phone and amount values; every operation documents a 2xx and `ProblemDetail` errors (and `401` when protected); every schema property has a description; `Idempotency-Key` is required where the service requires it; every parameter is described |
| `TransferCommandTest`, `TransferPostingTest` | Transfer validation (self transfer is `SELF_TRANSFER_NOT_ALLOWED`), transfer posting and hash |
| `TransferApiIntegrationTest` | Transfer by phone: happy path with zero-sum ledger, outbox and metric, local phone format, replay and key reuse, self, unknown phone, insufficient funds, missing key, body cannot choose the sender |
| `TransferConcurrencyIntegrationTest` | A to B and B to A deadlock-free, wallet drain, duplicate keys, platform invariants |
| `AbstractTransferIntegrationTest` | Transfer helpers (phone-based), concurrency runner with a deadlock timeout |
| `OutboxRetryPolicyTest` | Backoff doubling, cap, overflow safety, exhaustion |
| `OutboxServiceIntegrationTest` | Oldest-first claim and lease, 8 concurrent claimers never overlap, lease expiry recovery, backoff schedule, `DEAD` after 10 retries, publish acknowledgement |
| `OutboxSweeperIntegrationTest` | Real Kafka: key, headers, original `TID`, no republish, Kafka outage with backoff and recovery, `DEAD` after 10 failures, at-least-once redelivery with the same `event-id`, pending gauge |
| `OutboxSweeperScheduledIntegrationTest` | The `@Scheduled` loop publishes without a manual trigger (own context, discarded after the class) |
| `TransactionApiIntegrationTest` | `GET /api/v1/transactions/{id}` for transfers and deposits, status changes, 404, malformed id 400 |
| `OutboxFixture`, `TopicReader` | Direct outbox row insertion and a Kafka topic reader for tests |
| `ReversalPostingTest` | Reversal ledger posting direction and balance, `Transaction.reversalOf` fields and deterministic key |
| `SettlementServiceIntegrationTest` | Accept and idempotent redelivery, reversal with compensating ledger, exact-balance boundary, blocked reversal (state unchanged, metric), rejected deposit, unknown id, 8 concurrent deliveries produce one reversal |
| `SettlementConsumerTest` | Payload parsing, `TID` restore and clear, ack ordering, DLT-before-ack, no ack on DLT or service failure, malformed payload |
| `SettlementConsumerIntegrationTest` | Real Kafka (own context, discarded after the class): accept, redelivery no-op, reversal and re-reversal guard, blocked reversal to the DLT, rejected deposit to the DLT, duplicate deliveries, `TID` in consumer logs |
| `SettlementEndToEndIntegrationTest` | Live scheduled sweeper plus consumer through the REST API: `DEPOSIT -> TRANSFER -> COMPLETED`, and a rejected transfer shown as `FAILED` plus a `COMPLETED` `REVERSAL` |
| `RejectingSettlementPolicy`, `SettlementTestConfig` | `@Primary` test policy that rejects chosen transactions or recipient wallets |
| `PaymentRequestServiceTest` | Fast, mocked ports (22 cases): create, payer 404 naming the phone, self request 422, replay 200, payload mismatch 409, concurrent duplicate insert, validation; accept moves money atomically (zero-sum ledger, outbox, linked transaction), request row locked before wallets, only the payer (403), replay without a second transfer, rejected gives 422 `INVALID_STATE_TRANSITION`, insufficient funds leaves it `PENDING`, key required; reject (payer only, idempotent, accepted gives 422); list scoping, filters, bad paging |
| `PaymentRequestStatusTest`, `TransactionDirectionTest` | State machine and the `INVALID_STATE_TRANSITION` error; direction rule and `PageResult.totalPages` |
| `TransactionHistoryFilterTest` | Every criterion optional, valid range kept, single bound, equal bounds accepted, `from` after `to` names the `from` field |
| `TransactionHistoryServiceTest` | History of the caller's own wallet only, no wallet 404, paging bounds checked before any query, date range, type and status passed to the store as one `TransactionHistoryFilter` (each alone, all together, equal bounds), `from` after `to` is a 400 and nothing is queried |
| `PaymentRequestApiIntegrationTest`, `TransactionHistoryApiIntegrationTest` | Run and GREEN in `mvn verify` (Docker): HTTP and PostgreSQL behavior of the lifecycle, 8 concurrent accepts produce one transfer, insufficient funds keeps `PENDING`, role and status filters, history direction, counterparty, `SYSTEM_CREDIT`, paging |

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

### 3.4 P2P Transfer (by recipient phone number)
```text
POST /api/v1/transfers {recipientPhoneNumber, amount, currency?}   Header: Idempotency-Key (mandatory)   Bearer token required
  ---> TransferController.transfer ---> CurrentUser.id(jwt)    (the sender is the JWT subject, never the body; currency defaults to ILS)
  ---> TransferService.transfer(callerUserId, phone, Money, key)   [metrics flow=P2P_TRANSFER, LogContext flow/step/account_id/idempotency_key]
       IdempotencyKeys.require ---> amount not null ---> PhoneNumber.of(raw, "recipientPhoneNumber")   400 on any failure (local 05XXXXXXXX ---> +9725XXXXXXXX)
  0. Resolve (step RESOLVE_RECIPIENT, no lock, no write):
       WalletStore.findByUserId(caller)                    404 if the caller has no wallet
       UserStore.findByPhone(phone)                        404 "User with phone number <phone> was not found." (WARN log shows the masked number)
       WalletStore.findByUserId(recipient)                 404 if the recipient has no wallet
       TransferCommand.of(senderWallet, recipientWallet, amount)   422 SELF_TRANSFER_NOT_ALLOWED when both wallets are the same
       RequestHash.transfer(source, target, amount)        SHA-256 over the resolved wallet ids, amount and currency
  1. Replay first:    TransactionStore.findByIdempotencyKey(source, key)    same hash: 200 | different hash: 409 IDEMPOTENCY_KEY_REUSED
  2. TransactionTemplate (single local ACID transaction):
       a. WalletStore.findTypeById x2                        404 unless both are CUSTOMER wallets
       b. TransactionStore.insertIfAbsent                    INSERT transactions ... ON CONFLICT DO NOTHING (conflict: replay path)
       c. WalletStore.findAllByIdForUpdate([s, t])           ONE statement: SELECT wallets WHERE wallet_id IN (...) ORDER BY wallet_id ASC FOR UPDATE
       d. TransferRules.requireSameCurrency(source, target)  422 CURRENCY_MISMATCH before any balance change
          Wallet.debit(source) / Wallet.credit(target)       422 INSUFFICIENT_FUNDS
       e. WalletStore.saveBalance x2 ---> LedgerPosting.transfer ---> LedgerStore.append x2 ---> OutboxStore.append (TRANSFER_CREATED)
     COMMIT ---> deferred trigger checks SUM(amount) = 0
  <--- 201 {transactionId, status: PENDING} | 200 on replay
  Redis: not used (velocity limiting is TBD, DESIGN.md section 5).  Kafka: the outbox row is relayed asynchronously by the sweeper (section 3.5).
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
  2. REVERSAL_BLOCKED ---> payments.settlement.reversal.blocked, ERROR log, synchronous publish to transactions.settlement.dlt
                           (same key, header settlement-failure=REVERSAL_BLOCKED); the original transaction stays PENDING
  3. Acknowledgment.acknowledge() only after the commit (or after the DLT publish succeeded)
  Failure before the ack (database error, DLT publish failure): record is redelivered; every step above is idempotent.
```

---

### 3.9 Payment Requests
```text
POST /api/v1/payment-requests {payerPhoneNumber, amount, currency?, note?}   Header: Idempotency-Key   Bearer token required
  ---> PaymentRequestController.create ---> CurrentUser.id(jwt)  (the requester is the JWT subject)
  ---> PaymentRequestService.create        [metrics payments.payment_requests.total CREATE, LogContext flow=PAYMENT_REQUEST]
       IdempotencyKeys.require ---> amount ---> PhoneNumber.of(raw, "payerPhoneNumber") ---> note (<= 255)       400
       UserStore.findByPhone                      404 naming the phone (log line masked)
       payer == requester                         422 SELF_TRANSFER_NOT_ALLOWED
       RequestHash.paymentRequest(payerId, amount, note)
       PaymentRequestStore.findByIdempotencyKey(requester, key)   same hash: 200 replay | different hash: 409 IDEMPOTENCY_KEY_REUSED
       PaymentRequestStore.insertIfAbsent ---> INSERT ... ON CONFLICT (requester_id, idempotency_key) DO NOTHING
            0 rows (concurrent duplicate) ---> lookup again ---> replay or 409
  <--- 201 {requestId, requesterId, payerId, amount, currency, note, status: PENDING, transactionId: null, createdAt, resolvedAt: null}

GET /api/v1/payment-requests?page=0&size=20&role=INCOMING|OUTGOING|ALL&status=PENDING|ACCEPTED|REJECTED
  ---> PaymentRequestService.list ---> Paging.require (page >= 0, 1 <= size <= 100: 400)
       PaymentRequestStore.findPage   WHERE payer_id = ? | requester_id = ? | (payer_id = ? OR requester_id = ?) [AND status = ?]
                                      ORDER BY created_at DESC, request_id DESC LIMIT ? OFFSET ?   (+ COUNT(*))
  <--- 200 {items, page, size, totalElements, totalPages}   only requests that involve the caller

POST /api/v1/payment-requests/{requestId}/accept   Header: Idempotency-Key (required, 400 if missing)
  ---> PaymentRequestService.accept ---> TransactionTemplate (ONE ACID transaction)
       1. PaymentRequestStore.findByIdForUpdate        SELECT ... FOR UPDATE (404 if missing)
       2. caller is not the payer                      403 ACCESS_DENIED (nothing else is read or written)
       3. status ACCEPTED ---> 200 replay with the stored transactionId (any key; no second transfer)
          status REJECTED ---> 422 INVALID_STATE_TRANSITION
       4. WalletStore.findByUserId(payer), (requester) ---> TransferCommand.of(payerWallet, requesterWallet, amount)
       5. TransferExecutor.execute(command, "payment-request:<requestId>", hash)   same steps as section 3.4 (ordered wallet lock,
          INSUFFICIENT_FUNDS ---> rollback, request stays PENDING; zero-sum ledger; outbox TRANSFER_CREATED)
       6. PaymentRequestStore.markAccepted(requestId, transactionId)   UPDATE ... WHERE status = 'PENDING' (0 rows ---> 409)
     COMMIT ---> deferred trigger checks SUM(amount) = 0
  <--- 200 {status: ACCEPTED, transactionId}   [metrics CREATE/ACCEPT outcome and flow=P2P_TRANSFER SUCCESS]
  Lock order: request row first, then wallets in ascending id. No other flow locks a request row, so no cycle is possible.

POST /api/v1/payment-requests/{requestId}/reject
  ---> PaymentRequestService.reject ---> ONE transaction: FOR UPDATE, 404, 403 (not the payer)
       REJECTED ---> 200 replay | ACCEPTED ---> 422 INVALID_STATE_TRANSITION | PENDING ---> markRejected (guarded UPDATE) ---> 200 REJECTED
```

### 3.10 Transaction History
```text
GET /api/v1/transactions?page=0&size=20&from=&to=&type=&status=   Bearer token required (from, to, type and status are optional)
  ---> TransactionController.list ---> TransactionHistoryService.list(callerUserId, from, to, type, status, page, size)
       Paging.require (400) ---> TransactionHistoryFilter.of (from after to: 400, equal bounds allowed) ---> WalletStore.findByUserId(caller) (404)   the wallet is never taken from input
       TransactionStore.findHistory(walletId, page, size) ---> TransactionStoreAdapter
            FROM transactions t JOIN wallets sw ON sw.wallet_id = t.source_wallet_id
            LEFT JOIN wallets cw ON cw.wallet_id = (the other side of the transaction) LEFT JOIN users cu ON cu.user_id = cw.user_id
            WHERE (t.source_wallet_id = :w OR t.target_wallet_id = :w) [AND t.created_at >= :from] [AND t.created_at <= :to] [AND t.transaction_type = :type] [AND t.status = :status]
            ORDER BY t.created_at DESC, t.transaction_id DESC LIMIT/OFFSET   (the same WHERE feeds the COUNT(*), so totals describe the filtered result)
            (indexes idx_transactions_source_created and idx_transactions_target_created, combined by a BitmapOr)
            direction = TransactionDirection.of(source == caller wallet, source wallet is SYSTEM_FUNDING)
  <--- 200 {items: [{transactionId, occurredAt, amount, currency, transactionType, direction, status,
                     counterparty: {phoneNumber, fullName} | null (SYSTEM_CREDIT)}], page, size, totalElements, totalPages}
```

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
| `V6__payment_requests.sql` | `payment_requests` | `PaymentRequestStoreAdapter` (JDBC) | Foreign keys to `users` (requester, payer, `CHECK` different) and `transactions`; `CHECK` status set, `amount > 0`, `ILS`, `(status = 'ACCEPTED') = (transaction_id IS NOT NULL)`, `(status = 'PENDING') = (resolved_at IS NULL)`; `UNIQUE (requester_id, idempotency_key)`; indexes `(payer_id, status, created_at DESC)` and `(requester_id, created_at DESC)` |

`V3__transactions.sql` also holds `idx_transactions_source_created` and `idx_transactions_target_created` (`wallet_id, created_at DESC`) for the history query.

---

## 5. Observability Wiring (Implemented)
- Dev verbosity: `application.yml` defaults `com.platform.core`, `org.hibernate.SQL`, `org.hibernate.orm.jdbc.bind`, `JdbcTemplate` and `StatementCreatorUtils` to DEBUG/TRACE (override with `LOG_LEVEL_CORE`, `LOG_LEVEL_SQL`, `LOG_LEVEL_SQL_BIND`; tests keep SQL tracing at INFO); services, consumer and sweeper log step-by-step `debug` checkpoints.
- Logs: `LogContext` tags `flow`, `step` (`IDEMPOTENCY_CHECK`, `RESOLVE_RECIPIENT`, `BALANCE_LOCK`, `LEDGER_COMMIT`, `DEPOSIT_COMMIT`, `WALLET_INSERT`, `REGISTER`, `LOGIN`), `flow` also `USER_REGISTRATION` and `AUTH`, `account_id`, `idempotency_key` in the services; phone numbers only masked (`+97250*****67`), never a password, hash or token; `TID`/`SID` from `CorrelationFilter`.
- Metrics: `payments.transactions.total{flow,currency,outcome}`, `payments.transactions.duration{flow,outcome}`, `payments.settlement.total{outcome}`, `payments.settlement.duration{outcome}`, `payments.settlement.reversal.blocked` and `payments.auth.total{operation,outcome}` and `payments.payment_requests.total{operation=CREATE|ACCEPT|REJECT|LIST,outcome}` via `DomainMetrics`; payment request logs carry `flow=PAYMENT_REQUEST` and `step` (`CREATE`, `ACCEPT`, `REJECT`, `STATE_LOCK`, `ACCEPT_TRANSFER`). Bounded by `MetricsConfig`. Settlement logs carry `flow=SETTLEMENT`, `step` (`CONSUME`, `SETTLE`, `SETTLE_REVERSE`, `SETTLE_DLT`), `transaction_id`, `event_type`, and the original `TID`.
- Resilience: Redis and Resilience4j were removed in Slice 2 (no circuit breaker, no Redis timeouts).
- Security failures (401/403) are written by `ProblemResponseWriter` with the same body shape and the same WARN line; `HttpDebugLoggingFilter` redacts auth and user bodies.
- Errors: every failure goes through `GlobalExceptionHandler` as `ProblemDetail` with `errorCode` and `tid`; every 4xx is also logged at `WARN` (`API error [CODE]: detail`) with the `TID` in the MDC.

## 6. Not Yet Implemented
- A real settlement rail: `AcceptAllSettlementPolicy` simulates it, so the reversal path is exercised only by tests that override the policy.
- Automated handling of the dead-letter topic (replay or operator tooling). Blocked reversals stay `PENDING` and are visible in `transactions.settlement.dlt` and `payments.settlement.reversal.blocked`.
- Redis velocity limit (per-day transfer cap) and request rate limiting: TBD, see DESIGN.md section 5. Until then transfers have no daily cap. Also lockout on `/auth/login` and `/users/search`, token refresh and revocation, roles.
- Payment request expiry or per-payer request limits (a payer can be spammed); cursor (keyset) pagination for history and requests (offset paging today); `GET /payment-requests/{id}`.
- A catch-all `405` mapping (a wrong method on a mapped path is still reported as `500`).
- Multi-currency, withdrawals (out of scope in `DESIGN.md`).

# Architecture Map (Implemented Code)

Bird's-eye blueprint of what is **implemented today**: a three-microservice, database-per-service system with a CQRS read side (`history-service`, port 8082, schema `history`, section 8). `identity-service` (port 8081, schema `identity`) owns users, credentials and JWT issuing; `core-service` (port 8080, schema `wallet`) owns wallets, the double-entry ledger, P2P transfers by recipient phone number, payment requests, the history events it announces (the history itself moved to `history-service`), the outbox sweeper to Kafka, the idempotent settlement consumer (reversal, dead-letter) and the **wallet provisioning saga** (`UserEventsConsumer` ---> `WalletProvisioningService` ---> `WalletProvisionedEvent`). `core-service` keeps only a local `wallet.user_directory` read projection of the users and validates the shared HS256 JWT (it never issues tokens). Flyway `V1`..`V6` per service. The intended design lives in `DESIGN.md`. Maintained per `.claude/skills/architecture-map-sync/SKILL.md`.

Status: Microservices Split Slice D (Spring Data repository layer in `identity-service` and `core-service`, clean-code sweep, documentation sync) implemented and verified GREEN with `mvn clean verify` (2026-12-22), on top of Slice C (`history-service`, the CQRS read model of the transaction history) and Slice B (wallet side of the saga), and verified with the fast unit tests only (`mvn test -Dtest="*Test,!*IntegrationTest" -Djacoco.skip=true`); the PostgreSQL/Kafka integration tests were updated to the `wallet` schema but are **not yet run** and `mvn verify` is deferred (see section 6 and README). Earlier slices (payment requests, history, transfers by phone) were verified GREEN with `mvn verify` on 2026-12-21 while still a single module.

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
  [HTTP Client]  ---> Authorization: Bearer <JWT HS256, issued by identity-service, validated here only>
       |
       v
  +-------------------------------+
  | Spring Security filter chain  |  SecurityConfig (stateless, oauth2-resource-server) ---> 401/403 via
  | (config + api handlers)       |  ProblemAuthenticationEntryPoint / ProblemAccessDeniedHandler ---> ProblemResponseWriter
  +-------------------------------+
       |
       v
  +-------------------------------+
  | api.controller               |  WalletController (/me), TransferController, PaymentRequestController
  | api.advice  api.dto          |  GlobalExceptionHandler (RestControllerAdvice) ; request and response records
  | api.filter  api.security     |  HttpDebugLoggingFilter ; CurrentUser, ProblemResponseWriter, Problem* security handlers
  +-------------------------------+
       |  ---> service only (never repository, never messaging)
       v
  +-------------------------------+
  | service                       |  WalletProvisioningService, WalletService, DepositService, TransferExecutor,
  |                               |  TransferService, PaymentRequestService, HistoryEventPublisher, OutboxService, SettlementService,
  |                               |  DomainMetrics, IdempotencyKeys (Flow, Outcome, ProvisioningOutcome)
  +-------------------------------+
       ^
       |  messaging ---> service (allowed); nothing else may depend on messaging
  +-------------------------------+
  | messaging                     |  OutboxSweeper (@Scheduled) ---> KafkaTemplate ---> [Kafka 4.0]   routes by event type:
  |                               |     DEPOSIT_CREATED / TRANSFER_CREATED ---> transactions.settlement (key = wallet_id)
  |                               |     WALLET_PROVISIONED ---> wallet.lifecycle.events (key = user_id)
  |                               |  SettlementConsumer (@KafkaListener) ---> SettlementService; blocked ---> DLT
  |                               |  UserEventsConsumer (@KafkaListener on identity.users.events) ---> WalletProvisioningService
  +-------------------------------+     failures ---> 3 retries ---> identity.users.events.dlt / transactions.settlement.dlt
       |
       v
  [service layer below]
       |  ---> domain (model, rules, exceptions) and domain.port interfaces ONLY
       v
  +-------------------------------+
  | domain                        |  Money, Wallet, UserDirectoryEntry, UserRegisteredEvent, WalletProvisionedEvent, PhoneNumber, WalletProvisioningSettings,
  |                               |  TransactionStatus, LedgerPosting, FundingWallets, SettlementPolicy,
  |                               |  TransferCommand, TransferRules, PaymentRequest, PaymentRequestStatus, TransactionDirection, PageResult, OutboxRetryPolicy, ...
  |   domain.port  (interfaces)   |  UserDirectoryStore, WalletStore, TransactionStore, LedgerStore, PaymentRequestStore,
  |                               |  OutboxStore
  |   domain.exception            |  PlatformException family, ErrorCode
  +-------------------------------+
       ^
       |  implements ports  (repository ---> domain; domain never ---> repository)
  +-------------------------------+
  | repository                    |  Thin adapters: UserDirectoryStoreAdapter, WalletStoreAdapter, TransactionStoreAdapter, LedgerStoreAdapter,
  |                               |  PaymentRequestStoreAdapter, OutboxStoreAdapter ---> Spring Data repositories (UserDirectoryRepository,
  |                               |  TransactionRepository, LedgerEntryRepository, PaymentRequestRepository, OutboxEventRepository, WalletJpaRepository)
  |                               |  and their rows (*Row) or WalletEntity; the only SQL is @Query with named parameters
  +-------------------------------+
       |
       v
  [PostgreSQL 16]   (Redis is not used; velocity limiting is TBD, DESIGN.md section 5)
  schema wallet (database-per-service; every runtime SQL statement is qualified with wallet.):
  user_directory, wallets, transactions, ledger_entries, outbox_events, payment_requests   (Flyway V1..V6, history table wallet.flyway_schema_history)
  No foreign key, join or query touches the identity schema; users reach this schema only as UserRegisteredEvent ---> user_directory.

  security (resource server only; domain and service never depend on it):
    JwtKeys, JwtProperties (HS256 secret >= 32 bytes, shared JWT_SECRET and JWT_ISSUER with identity-service). No token issuing, no password hashing here.

  config: MetricsConfig (MeterFilter), KafkaConfig (listener factory, topics, per-source dead-letter routing), OpenApiConfig,
          ClockConfig (Clock bean),
          OutboxConfig (OutboxSettings, @EnableScheduling), SecurityConfig (filter chain, JwtDecoder),
          ProvisioningConfig (WalletProvisioningSettings from app.wallet.initial-balance)
  messaging: OutboxSweeper (producer), SettlementConsumer (manual ack, dead-letter on a blocked reversal) and UserEventsConsumer (manual ack after commit).
  Kafka: kafka-clients 4.0.0 (root pom property kafka.version); producer acks=all, idempotence on; consumer group.protocol=consumer, manual ack.
  Topics: transactions.settlement, transactions.settlement.dlt, identity.users.events (consumed; also declared by identity-service), identity.users.events.dlt, wallet.lifecycle.events (published); 6 partitions each.

 ArchUnit-enforced rules (ArchitectureTest):
   RestController ---> api.controller ; RestControllerAdvice ---> api.advice ; OncePerRequestFilter in api ---> api.filter ; *Request/*Response ---> api.dto
   nothing ---X---> org.springframework.data.redis.*, io.lettuce.*, redis.clients.*
   domain     ---X--->  api, service, repository, messaging, config, org.springframework.*, jakarta.persistence.*
   service    ---X--->  api, repository, messaging, config
   repository ---X--->  api, service, messaging, config
   api        ---X--->  repository, messaging
   domain + service ---X---> java.lang.RuntimeException, java.lang.IllegalArgumentException (PlatformException root exempt)
   domain + service ---X---> com.platform.core.security, org.springframework.security.*, com.nimbusds.* (service only for the last two)
   classes named *Response ---X---> any field whose name contains "password" (no credentials exist in this service)
```

---

## 2. Package-by-Package Class Inventory

### 2.1 `com.platform.core.domain` (pure Java)
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `Money` | domain | Immutable `ILS` amount, scale 4, rejects >4 decimals, other currencies, and 12+ integer digits | `InvalidRequestException` |
| `Wallet` | domain | Immutable wallet snapshot (`DEFAULT_ZONE = Asia/Jerusalem`); `credit`/`debit` return new instances; customer wallets cannot go negative; carries the owning `userId` (required for `CUSTOMER`, `null` for `SYSTEM_FUNDING`) and an immutable `ZoneId timeZone` (`parseTimeZone` accepts only exact IANA region ids) | `Money`, `WalletType`, `FundingWallets`, `DailyLimit`, `BusinessRuleException`, `InvalidRequestException` |
| `UserDirectoryEntry` | domain | Record `(userId, PhoneNumber, fullName, ZoneId timeZone, syncedAt)`: one row of the local `wallet.user_directory` read projection; `toString` masks the phone; holds no credentials | `PhoneNumber` |
| `UserRegisteredEvent` | domain | Inbound saga event from `identity.users.events` (`EVENT_TYPE = USER_REGISTERED`); `of(userId, rawPhone, rawName, rawZone)` validates every field (400 `InvalidRequestException`) so a bad record is dead-lettered, never provisioned | `PhoneNumber`, `Wallet.parseTimeZone`, `InvalidRequestException` |
| `WalletProvisionedEvent` | domain | Outbound saga event `(userId, walletId, provisionedAt)` (`EVENT_TYPE = WALLET_PROVISIONED`); `toPayload()` builds the JSON from UUIDs and an ISO instant only | none |
| `PhoneNumber` | domain | Strict E.164 value object: strips separators, rewrites local `05XXXXXXXX` to `+9725XXXXXXXX`, rejects everything else without echoing the input; `masked()` (`+97250*****67`) is what logs use; `of(raw, field)` names the request field in the error | `InvalidRequestException` |
| `WalletProvisioningSettings` | domain | Record `(Money initialBalance)`, non-negative; `hasInitialCredit()` (zero disables the credit) | `Money`, `InvalidRequestException` |
| `WalletType` | domain | Enum `CUSTOMER`, `SYSTEM_FUNDING` | none |
| `FundingWallets` | domain | 16 deterministic funding wallet ids and shard selection `floorMod(hashCode, 16)` | `InvalidRequestException` |
| `Transaction` | domain | Record of a business transaction, its idempotency data, `failureReason` and `reversesTransactionId`; factories `pendingDeposit`, `pendingTransfer`, `reversalOf` (COMPLETED, key `reversal:<originalId>`, initiated by the original recipient) | `Money`, `TransactionType`, `TransactionStatus` |
| `TransactionType` | domain | Enum `DEPOSIT`, `TRANSFER`, `REVERSAL` | none |
| `TransactionStatus` | domain | State machine `PENDING -> COMPLETED / FAILED`, terminal states final | `BusinessRuleException` |
| `EntryType` | domain | Enum `DEBIT`, `CREDIT` | none |
| `LedgerEntryDraft` | domain | Signed ledger line (DEBIT negative, CREDIT positive) | `Money`, `EntryType` |
| `LedgerPosting` | domain | Balanced debit and credit pair; `deposit(...)`, `transfer(...)` and `reversal(...)` (debit original recipient, credit original sender) factories; `isBalanced()` | `LedgerEntryDraft`, `Money` |
| `OutboxEvent` | domain | Record of an outbox row to append (`DEPOSIT_CREATED`, `TRANSFER_CREATED`, `WALLET_PROVISIONED`), including the request `tid`; `transactionId` is `null` for `WALLET_PROVISIONED` | none |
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
| `PageResult<T>` | domain | Zero-based page with `totalPages()` (payment request listing) | none |
| `HistoryProjectionEvent` | domain | Wallet-scoped history row announced to history-service: owner user and wallet, transaction fields, direction, status and the resolved counterparty (user id, phone, name); `toPayload()` builds the escaped JSON | none |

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
| `UserDirectoryStore` | domain port | `upsert` (idempotent by `user_id`, refreshes `synced_at`), `findById`, `findByPhone` over the local read projection | `UserDirectoryEntry`, `PhoneNumber` |
| `WalletStore` | domain port | Insert-if-absent (one wallet per user), find by user or id, type-only lookup, `FOR UPDATE` load, ordered multi-wallet lock (`findAllByIdForUpdate`), save balance, atomic funding debit | `Wallet`, `Money`, `WalletType` |
| `TransactionStore` | domain port | `insertIfAbsent` on `(initiator_wallet_id, idempotency_key)` (also stores `reverses_transaction_id`), lookup by key, lookup by id, `markCompletedIfPending`, `markFailedIfPending` (state-machine guarded `UPDATE`s), `findHistory(walletId, filter, page, size)` (paginated, filtered by `TransactionHistoryFilter`, counterparty resolved) | `Transaction` |
| `LedgerStore` | domain port | Append one ledger entry with its `balance_after` | `LedgerEntryDraft`, `Money` |
| `OutboxStore` | domain port | Append an event; `claimBatch` (lease, `SKIP LOCKED`), `markPublished`, `recordFailure` (backoff or `DEAD`), `countPending` | `OutboxEvent`, `ClaimedOutboxEvent`, `OutboxRetryPolicy`, `OutboxStatus` |
| `PaymentRequestStore` | domain port | `insertIfAbsent` on `(requester_id, idempotency_key)`, `findByIdempotencyKey`, `findByIdForUpdate` (`FOR UPDATE`), guarded `markAccepted` / `markRejected` (`WHERE status = 'PENDING'`), `findPage(user, role, status, page, size)` | `PaymentRequest`, `PageResult` |

### 2.4 `com.platform.core.service`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `WalletProvisioningService` | service | Wallet side of the saga: `provision(UserRegisteredEvent)` runs ONE ACID transaction: `UserDirectoryStore.upsert`, `WalletStore.insertIfAbsent` (0 rows = redelivery ---> `ALREADY_PROVISIONED` no-op: no second credit, no second event), `DepositService.deposit` of `app.wallet.initial-balance` from a SYSTEM_FUNDING shard keyed `registration-credit:<userId>`, then `OutboxStore.append` of `WALLET_PROVISIONED` (no `transaction_id`); never touches Kafka | `UserDirectoryStore`, `WalletStore`, `DepositService`, `OutboxStore`, `WalletProvisioningSettings`, `TransactionTemplate`, `DomainMetrics`, `Clock`, `LogContext` |
| `WalletService` | service | `walletOf(userId)` (404 `walletOfUser` until the saga provisioned the wallet); there is no creation path | `WalletStore` |
| `DepositService` | service | One DB transaction per deposit: key check, idempotency insert, customer lock, credit, funding debit, ledger, outbox | `WalletStore`, `TransactionStore`, `LedgerStore`, `OutboxStore`, `TransactionTemplate`, `DomainMetrics`, `LogContext` |
| `TransferService` | service | P2P transfer by phone: `transfer(callerUserId, recipientPhoneNumber, amount, key)`. Validates key, amount and phone (E.164), resolves the sender wallet from the caller (404 `walletOfUser` while it is not provisioned) and the recipient from `user_directory` by phone (404 naming the phone) and then the recipient wallet, self-transfer 422, replay lookup, then ONE transaction that calls `TransferExecutor`. No Redis | `UserDirectoryStore`, `WalletStore`, `TransactionStore`, `TransferExecutor`, `TransactionTemplate`, `DomainMetrics`, `LogContext` |
| `TransferExecutor` | service | Package-private money movement shared by `TransferService` and `PaymentRequestService`; MUST run inside an open DB transaction: customer-wallet checks, idempotent `INSERT`, ordered wallet lock (one statement), `CURRENCY_MISMATCH`, `INSUFFICIENT_FUNDS`, balances, zero-sum ledger pair, outbox `TRANSFER_CREATED`; `replay(existing, hash)` returns the stored result or `409` | `WalletStore`, `TransactionStore`, `LedgerStore`, `OutboxStore`, `LogContext` |
| `PaymentRequestService` | service | `create` (key, amount, phone and note validation; requester wallet must exist, else 404 `walletOfUser`; payer by `user_directory` phone 404; self 422; replay or 409 by SHA-256 hash), `list` (caller only, role and status filters, page 0.. and size 1..100), `accept` and `reject` (one transaction: `FOR UPDATE` on the request row, payer check 403, state machine; accept runs `TransferExecutor` payer to requester under the key `payment-request:<requestId>`, links `transaction_id`, `ACCEPTED`; replay by state) | `UserDirectoryStore`, `WalletStore`, `PaymentRequestStore`, `TransferExecutor`, `TransactionTemplate`, `DomainMetrics`, `LogContext` |
| `PaymentRequestResult`, `PaymentRequestOperation`, `Paging` | service | Result record `(request, replayed)`, metric tag enum `CREATE`/`ACCEPT`/`REJECT`/`LIST`, and the shared `page >= 0`, `1 <= size <= 100` validation | `PaymentRequest` |
| `OutboxService` | service | Short transactions around outbox rows: `claimBatch`, `markPublished`, `recordFailure`, gauge refresh. Never performs Kafka I/O | `OutboxStore`, `OutboxSettings`, `TransactionTemplate`, `DomainMetrics` |
| `SettlementService` | service | `settle(transactionId)`: accepted ---> `UPDATE ... WHERE status = 'PENDING'`; rejected transfer ---> one DB transaction with ordered wallet locks, `FAILED` original, `COMPLETED` `REVERSAL` and two compensating ledger entries, or `REVERSAL_BLOCKED` when the recipient cannot cover it; rejected deposit ---> `REVERSAL_BLOCKED`. Never refunds the Redis daily limit | `TransactionStore`, `WalletStore`, `LedgerStore`, `SettlementPolicy`, `TransactionTemplate`, `DomainMetrics` |
| `AcceptAllSettlementPolicy` | service | Default `SettlementPolicy` bean that accepts every settlement (tests override it with `@Primary`) | `SettlementPolicy` |
| `SettlementOutcome` | service | Enum `COMPLETED`, `ALREADY_SETTLED`, `REVERSED`, `REVERSAL_BLOCKED` (tag values) | none |
| `ProvisioningOutcome` | service | Enum `PROVISIONED`, `ALREADY_PROVISIONED`, `FAILURE` (tag values) | none |
| `IdempotencyKeys` | service | Validates the mandatory `Idempotency-Key` (present, at most 64 chars); shared by deposits and transfers | `InvalidRequestException` |
| `DomainMetrics` | service | Records `payments.transactions.total{flow,currency,outcome}`, `payments.transactions.duration{flow,outcome}`, `payments.outbox.published.total{outcome}`, `payments.outbox.dead.total`, gauge `payments.outbox.pending`, `payments.settlement.total{outcome}`, `payments.settlement.duration{outcome}`, `payments.settlement.reversal.blocked`, `payments.wallet.provisioning.total{outcome}`, `payments.payment_requests.total{operation,outcome}` | `MeterRegistry` |
| `Flow` | service | Enum `WALLET_PROVISIONING`, `DEPOSIT`, `P2P_TRANSFER`, `SETTLEMENT`, `PAYMENT_REQUEST` (tag values) | none |
| `Outcome` | service | Enum `SUCCESS`, `DUPLICATE_SHORT_CIRCUIT`, `INSUFFICIENT_FUNDS`, `CONFLICT`, `FAILURE` (tag values) | none |
| `DepositResult` | service | Result record `(transaction, replayed)` | `Transaction` |
| `TransferResult` | service | Result record `(transaction, replayed)` | `Transaction` |

### 2.5 `com.platform.core.repository`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `UserDirectoryRow`, `UserDirectoryRepository` | repository | Spring Data JDBC mapping of `wallet.user_directory` and its repository: native `INSERT ... ON CONFLICT (user_id) DO UPDATE` upsert (`@Modifying @Query`, named parameters) and derived `findById` / `findByPhoneNumber` | Spring Data JDBC |
| `UserDirectoryStoreAdapter` | repository | Implements `UserDirectoryStore` as a thin adapter over `UserDirectoryRepository` (row to `UserDirectoryEntry`, `Instant` to UTC `OffsetDateTime`); no SQL | `UserDirectoryRepository` |
| `WalletEntity` | repository | JPA mapping of `wallet.wallets` (`@Table(schema = "wallet")`) with `@Version` (nullable `user_id`); converts to domain `Wallet` | `Wallet`, `Money` |
| `WalletJpaRepository` | repository | Spring Data JPA repository: by user id, type and balance projections, `PESSIMISTIC_WRITE` lookups (single and ordered multi-wallet), native `INSERT ... ON CONFLICT (user_id) DO NOTHING` and the atomic funding-wallet debit (`@Modifying @Query`, named parameters) | `WalletEntity` |
| `WalletStoreAdapter` | repository | Implements `WalletStore` as a thin adapter over `WalletJpaRepository`; `debitFundingWallet` runs the guarded `UPDATE` (the row lock) and reads the post-debit balance in the same transaction; no SQL | `WalletJpaRepository` |
| `TransactionRow`, `TransactionRepository` | repository | Spring Data JDBC mapping of `wallet.transactions` and its repository: native `INSERT ... ON CONFLICT (initiator_wallet_id, idempotency_key) DO NOTHING`, derived lookups, guarded `markCompletedIfPending` / `markFailedIfPending` updates | Spring Data JDBC |
| `TransactionStoreAdapter` | repository | Implements `TransactionStore` as a thin adapter over `TransactionRepository` (row to `Transaction`, trims `CHAR` columns); no SQL. The history query left this class in Slice C | `TransactionRepository` |
| `LedgerEntryRow`, `LedgerEntryRepository` | repository | Spring Data JDBC mapping of the append-only `wallet.ledger_entries`; the repository exposes insert only (no update, no delete) | Spring Data JDBC |
| `LedgerStoreAdapter` | repository | Implements `LedgerStore` as a thin adapter over `LedgerEntryRepository` | `LedgerEntryRepository` |
| `PaymentRequestRow`, `PaymentRequestRepository` | repository | Spring Data JDBC mapping of `wallet.payment_requests` and its repository: idempotent insert (`ON CONFLICT ... DO NOTHING`), `SELECT ... FOR UPDATE`, guarded accept and reject updates, and one paged query plus `COUNT(*)` where the `includeIncoming` / `includeOutgoing` flags select the user's side and a nullable `status` is optional | Spring Data JDBC |
| `PaymentRequestStoreAdapter` | repository | Implements `PaymentRequestStore` as a thin adapter over `PaymentRequestRepository` (maps `PaymentRequestRole` to the two flags); no SQL | `PaymentRequestRepository` |
| `OutboxEventRow`, `OutboxProgressRow`, `OutboxEventRepository` | repository | Spring Data JDBC mapping of `wallet.outbox_events` and its repository: `jsonb` insert (`CAST(:payload AS jsonb)`), the one-statement claim (`WITH ... FOR UPDATE SKIP LOCKED` then `UPDATE ... RETURNING`), publish, `lockProgress` (`FOR UPDATE`), `markDead`, `scheduleRetry`, pending count | Spring Data JDBC |
| `OutboxStoreAdapter` | repository | Implements `OutboxStore` as a thin adapter over `OutboxEventRepository`; owns the retry decision (`OutboxRetryPolicy`: exhausted ---> `DEAD`, else backoff); no SQL | `OutboxEventRepository` |

### 2.6 `com.platform.core.api.*` (`controller`, `advice`, `dto`, `filter`, `security`)
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `WalletController` | api | `GET /api/v1/wallets/me` only (there is no creation or lookup-by-id endpoint) | `WalletService`, `CurrentUser` |
| (OpenAPI annotations) | api | Every controller carries `@Tag`, `@Operation` and `@ApiResponses`; POST bodies carry named `@ExampleObject`s; every DTO field carries `@Schema(description, example)`. Documentation only: no behavior change |
| `CurrentUser` (`api.security`) | api | Extracts the user id from the verified JWT subject (a malformed subject is a 401) | `Jwt`, `UnauthorizedException` |
| `ProblemResponseWriter` | api | Writes an RFC-7807 body (`errorCode`, `tid`) and the single WARN line for failures raised inside the security filter chain | `ObjectMapper`, `LogContext` |
| `ProblemAuthenticationEntryPoint` | api | 401 with `WWW-Authenticate: Bearer` and the fixed `Authentication failed.` detail for every token failure | `ProblemResponseWriter` |
| `ProblemAccessDeniedHandler` | api | 403 `ACCESS_DENIED` for an authenticated caller on a denied path | `ProblemResponseWriter` |
| `TransferController` | api | `POST /api/v1/transfers` `{recipientPhoneNumber, amount, currency?}`; reads `Idempotency-Key` and the caller from the JWT, currency defaults to ILS, 201 or 200 on replay | `TransferService`, `Money`, `CurrentUser` |
| `TransferRequest`, `TransferResponse` | api.dto | Request `(recipientPhoneNumber, amount, currency?)` and response records | `Transaction` |
| `HttpDebugLoggingFilter` | api | Development aid, active only while `com.platform.core` is `DEBUG`: logs request method, URI, `Idempotency-Key`, body, then response status, duration and body (truncated at 2,000 chars, actuator and API-doc paths skipped) with `TID`/`SID` from the MDC; runs right after `CorrelationFilter`; bodies under `/api/v1/auth/` and `/api/v1/users/` stay redacted as `<redacted>` (those paths belong to identity-service now) and `phone=` in query strings is `<masked>` | `OncePerRequestFilter` |
| `PaymentRequestController` | api | `POST /api/v1/payment-requests` (201, 200 replay), `GET` (page, size, `role`, `status`), `POST /{id}/accept` (needs `Idempotency-Key`), `POST /{id}/reject`; the caller is always the JWT user | `PaymentRequestService`, `Money`, `CurrentUser` |
| `CreatePaymentRequestRequest`, `PaymentRequestResponse`, `PageResponse<T>` | api.dto | Create body `(payerPhoneNumber, amount, currency?, note?)`, request view with `transactionId`, generic page `(items, page, size, totalElements, totalPages)`, history line with a nullable `counterparty (phoneNumber, fullName)` | domain records |
| `GlobalExceptionHandler` | api | Maps `PlatformException` families and framework errors to RFC-7807 `ProblemDetail` with `errorCode` and `tid`. Every 4xx is logged once at `WARN "API error [CODE]: detail"` with the `TID` in the MDC. Every 400 (domain, bean validation, malformed JSON, wrong type, missing header or parameter, raw `IllegalArgumentException`) returns a specific `detail` plus an `errors` map; a 404 names the missing resource and id (`ResourceNotFoundException.wallet(id)`, `.transaction(id)`), never raw exception text, class names, SQL or request values Also maps `NoResourceFoundException` to 404 and uses `PlatformException.logDetail()` for the WARN line (masked phone) | `ErrorCode`, `InvalidRequestException`, `LogContext` |
| `WalletResponse` | api.dto | Wallet view `(walletId, currency, balance)` | `Wallet` |

### 2.7 `com.platform.core.config` and bootstrap
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `CoreServiceApplication` | bootstrap | Spring Boot entry point | none |
| `MetricsConfig` | config | `MeterFilter`s: ignore high-cardinality tags, cap tag values for `payments.*` | `MeterFilter` |
| `KafkaConfig` | config | Listener container factory with `KafkaContextInterceptor` and a `DefaultErrorHandler` (3 retries, 500 ms exponential backoff, then `DeadLetterPublishingRecoverer`; `deadLetterTopicOf` sends a failed `identity.users.events` record to `identity.users.events.dlt` and anything else to `transactions.settlement.dlt`); topics `transactions.settlement(.dlt)`, `identity.users.events(.dlt)`, `wallet.lifecycle.events` (6 partitions each) | `KafkaContextInterceptor`, `NewTopic` |
| `OutboxConfig` | config | `OutboxSettings` bean from `platform.outbox.*` properties (batch 200, lease 30s, backoff 1s to 5m, 10 retries); `@EnableScheduling` | `OutboxSettings`, `OutboxRetryPolicy` |
| `OpenApiConfig` | config | OpenAPI metadata and the shared documentation pieces: API description with a "try it out in 3 steps" guide and the conventions (versioning, idempotency, error format), the `bearerAuth` JWT scheme as a global requirement (tokens come from identity-service), tag descriptions, the `ProblemDetail` (RFC-7807) component schema, an `OperationCustomizer` that points every 4xx and 5xx response at it and adds the common `401`, and the ignore rule for `@AuthenticationPrincipal` | springdoc |
| `ClockConfig` | config | `Clock` bean (UTC) used by the provisioning service and the sweeper | `Clock` |
| `SecurityConfig` | config | Stateless `SecurityFilterChain` (public: docs, health, prometheus, `/error`; `/api/v1/**` authenticated; rest denied; CSRF, sessions, form login, Basic off), HS256 `JwtDecoder` only (resource server); warns while the development JWT secret is in use | `ProblemAuthenticationEntryPoint`, `ProblemAccessDeniedHandler`, `JwtKeys`, `JwtProperties` |
| `ProvisioningConfig` | config | `WalletProperties` (`app.wallet.initial-balance`, default `1000.0000`) and the `WalletProvisioningSettings` bean; startup fails on a negative or over-precise amount | `WalletProvisioningSettings`, `Money` |

### 2.7b `com.platform.core.messaging`
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `OutboxSweeper` | messaging | `@Scheduled` relay (`platform.outbox.sweeper.enabled`, poll `100ms`). `sweepOnce()`: claim a leased batch, publish each event (`topicFor(eventType)`: `WALLET_PROVISIONED` ---> `wallet.lifecycle.events` keyed by `user_id`, ledger events ---> `transactions.settlement` keyed by `wallet_id`; headers `event-id`, `event-type`, plus `TID`/`SID` from the producer interceptor) outside any DB transaction, then acknowledge or record the failure. At-least-once | `OutboxService`, `KafkaTemplate`, `OutboxSettings`, `LogContext` |
| `UserEventsConsumer` | messaging | `@KafkaListener` on `identity.users.events` (`platform.provisioning.consumer.enabled`, manual ack). Restores `TID`/`SID`, ignores other `event-type` headers (acked), parses `UserRegisteredEvent` (invalid payload ---> `InvalidRequestException`, no ack ---> 3 retries ---> `identity.users.events.dlt`), calls `WalletProvisioningService.provision` and acknowledges only after the commit. Redelivery is an idempotent no-op | `WalletProvisioningService`, `LogContext` |
| `SettlementConsumer` | messaging | `@KafkaListener` on `transactions.settlement` (`platform.settlement.consumer.enabled`, manual ack). Restores `TID`/`SID` from the Kafka headers into `LogContext`, reads `transactionId` from the payload, calls `SettlementService.settle`, and acknowledges only afterwards. `REVERSAL_BLOCKED` ---> synchronous publish to `transactions.settlement.dlt` (header `settlement-failure`) before the ack. Any exception skips the ack and goes to the `DefaultErrorHandler` | `SettlementService`, `KafkaTemplate`, `LogContext` |

### 2.7c `com.platform.core.security` (JWT validation only; issuing, hashing and passwords live in identity-service)
| Class | Layer | Single Responsibility | Key Dependencies |
|---|---|---|---|
| `JwtProperties` | security | `app.security.jwt.*` record; rejects a secret under 32 bytes, a non-positive TTL and a blank issuer at startup; `toString` hides the secret | `ConfigurationProperties` |
| `JwtKeys` | security | Builds the HS256 key and the decoder (signature, expiry and issuer validated; `alg=none` rejected) | Nimbus, `JwtProperties` |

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
| `SchemaIntegrationTest` | Constraints in schema `wallet`, 16 seeded funding wallets, `user_directory` rules, no `users` table, no cross-schema FK, ledger immutability and zero-sum triggers, outbox rules (`transaction_id` nullable) |
| `PhoneNumberTest`, `WalletProvisioningSettingsTest` | Strict E.164 and local Israeli normalization, no echo of raw input, masking; non-negative onboarding bonus |
| `SecurityDefaultsTest` | Pinned `application.yml` defaults: dev-only 256-bit JWT secret, `JWT_TTL`/`JWT_ISSUER`, the 1000.0000 onboarding bonus |
| `TestJwtIssuer` (test only) | Stand-in for identity-service: mints HS256 tokens with the shared secret and issuer so the resource-server validation can be exercised |
| `WalletProvisioningServiceTest` | Fast, mocked ports with the real `DepositService`: directory upsert, CUSTOMER ILS wallet with the user's zone, initial credit from a funding wallet with a zero-sum ledger, `WALLET_PROVISIONED` appended after the credit (aggregate = user, no transaction id, payload), zero bonus still confirms, redelivery is a no-op (no credit, no event), a failing credit appends no event, metrics |
| `UserEventsConsumerTest` | Fast, no broker: parsing, ack only after provisioning, redelivery acked, other event types ignored, unreadable or invalid payload not acked (error handler ---> DLT), failure not acked, correlation id cleared |
| `OutboxSweeperRoutingTest`, `KafkaConfigTest` | `WALLET_PROVISIONED` goes to `wallet.lifecycle.events` keyed by user id, ledger events to `transactions.settlement`; dead-letter topic per source topic |
| `UserRegisteredEventTest`, `WalletProvisionedEventTest` | Field validation without echoing raw input, masked `toString`, JSON payload shape, event type contract with identity-service |
| `UserDirectoryFlywayDefaultsTest` | No Docker: Flyway `schemas`/`default-schema` = `wallet`, own history table, no migration references `users` or `identity.`, FKs target `user_directory` |
| `WalletProvisioningIntegrationTest` | PostgreSQL (not yet run): directory row, wallet, credit, ledger and outbox event commit together; redelivery changes nothing |
| `SecurityIntegrationTest` | 401 for missing, garbage, expired, forged, wrong-issuer and `alg=none` tokens as RFC-7807 JSON with `tid` and one WARN line; 403 for denied paths; public paths open; no session cookie |
| `WalletMeApiIntegrationTest` | `/wallets/me` (own wallet only, 404 naming the user while the wallet is not provisioned), removed endpoints answer 404 |
| `OwnershipIntegrationTest` | Transaction visible only to its parties (the old wallet-ownership 403 cases were removed with the request shape) |
| `DepositServiceIntegrationTest` | The old deposit endpoint's invariants, now on the service: double-entry, funding shard, outbox, idempotent replay, key reuse, concurrency, reconciliation, metrics |
| `AbstractIntegrationTest`, `AbstractApiIntegrationTest`, `UserFixture` | Singleton PostgreSQL and Kafka containers (zero bonus by default, provisioning consumer off); `user_directory` and wallet fixtures; token and HTTP helpers |
| `CoreServiceApplicationTests` | Health and OpenAPI smoke |
| `OpenApiDocumentationTest` | Fast (no Docker): `@WebMvcTest` slice with the four wallet-side controllers, mocked services and springdoc. Asserts every operation (8) has a summary and a real description; every operation requires `bearerAuth`; every request body has named examples that deserialize into the DTO, pass Bean Validation and use valid phone and amount values; every operation documents a 2xx and `ProblemDetail` errors (and `401` when protected); every schema property has a description; `Idempotency-Key` is required where the service requires it; every parameter is described |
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
| `PaymentRequestApiIntegrationTest`, `TransactionHistoryApiIntegrationTest` (moved to history-service) | Run and GREEN in `mvn verify` (Docker): HTTP and PostgreSQL behavior of the lifecycle, 8 concurrent accepts produce one transfer, insufficient funds keeps `PENDING`, role and status filters, history direction, counterparty, `SYSTEM_CREDIT`, paging |

---

## 3. End-to-End Use-Case Wiring Map

### 3.1 User Provisioning Saga (register on identity-service ---> wallet on core-service ---> ACTIVE)
```text
identity-service (port 8081, schema identity)                        core-service (port 8080, schema wallet)
POST /api/v1/auth/register ---> RegistrationService (section 7)
  ONE ACID tx: users(status=PROVISIONING) + identity.outbox_events(USER_REGISTERED)
  ---> IdentityOutboxSweeper ---> [Kafka identity.users.events]  key = userId, headers event-id / event-type=USER_REGISTERED / TID / SID
                                          |
                                          v
                              UserEventsConsumer.onEvent (@KafkaListener, manual ack)     [LogContext flow=WALLET_PROVISIONING step=CONSUME]
                                restores TID/SID ---> other event-type: ack and ignore
                                parse ---> UserRegisteredEvent.of(userId, phone, name, zone)   unreadable or invalid: no ack ---> 3 retries ---> identity.users.events.dlt
                                ---> WalletProvisioningService.provision                  [metrics payments.wallet.provisioning.total{PROVISIONED|ALREADY_PROVISIONED|FAILURE}]
                                  TransactionTemplate (single ACID transaction):
                                   1. UserDirectoryStore.upsert ---> UserDirectoryStoreAdapter ---> INSERT wallet.user_directory ... ON CONFLICT (user_id) DO UPDATE
                                   2. WalletStore.insertIfAbsent(Wallet.newCustomerWallet(userId, zone)) ---> INSERT wallet.wallets ... ON CONFLICT (user_id) DO NOTHING
                                        0 rows (redelivery) ---> ALREADY_PROVISIONED: no credit, no event, still acked
                                   3. WalletProvisioningSettings.hasInitialCredit ---> DepositService.deposit(wallet, app.wallet.initial-balance, "registration-credit:<userId>")   (section 3.3)
                                   4. OutboxStore.append(WALLET_PROVISIONED {userId, walletId, provisionedAt}, aggregate = userId, transaction_id = NULL)
                                  COMMIT ---> deferred trigger checks SUM(amount) = 0
                                ---> acknowledgment.acknowledge()   only after the commit
                              OutboxSweeper (section 3.5) ---> [Kafka wallet.lifecycle.events]  key = userId, event-type=WALLET_PROVISIONED
                                          |
                                          v
WalletLifecycleConsumer ---> UserProvisioningService.markWalletProvisioned
  UPDATE identity.users SET status='ACTIVE' WHERE status='PROVISIONING'   (idempotent; PROVISIONING ---> ACTIVE)

While the wallet is missing: GET /api/v1/wallets/me, POST /api/v1/transfers, POST /api/v1/payment-requests ---> 404 RESOURCE_NOT_FOUND "Wallet of user <id> was not found." (ResourceNotFoundException.walletOfUser)
Redelivery of the same UserRegisteredEvent: upsert refreshes synced_at, nothing else changes (one wallet, one credit, one WALLET_PROVISIONED event).
```

### 3.2 Authenticated Reads (wallet)
```text
Every request below passes the Spring Security chain first (section 3.8). Tokens are issued by identity-service; this service only validates them.
GET /api/v1/wallets/me              ---> WalletController.me ---> CurrentUser.id(jwt) ---> WalletService.walletOf(userId) ---> WalletStore.findByUserId ---> SELECT wallet.wallets
                                         <--- 200 {walletId, currency, balance} | 404 (not provisioned yet)
(Profile, login and user search moved to identity-service: GET /api/v1/users/me | /search on port 8081.)
```

### 3.3 Deposit (internal only, no endpoint)
```text
Callers: WalletProvisioningService (initial credit) and tests.   Idempotency key mandatory (<= 64 chars)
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
       UserDirectoryStore.findByPhone(phone)               404 "User with phone number <phone> was not found." (reads wallet.user_directory; WARN log shows the masked number)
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

### 3.6 Get Transaction and 3.10 Transaction History (moved to history-service)
Both reads left `core-service` in Slice C. They are served by `history-service` (section 8) from the CQRS read model `history.transaction_history_view`, with no join, no lock and no call to this service. What stays here is the write side: every state change appends wallet-scoped `TRANSACTION_HISTORY_UPSERT` outbox events (section 3.11).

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
       WalletStore.findByUserId(requester)        404 walletOfUser while the requester wallet is not provisioned
       UserDirectoryStore.findByPhone             404 naming the phone (log line masked)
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

### 3.11 History Events (write side of the CQRS projection)
```text
DepositService.doDeposit | TransferExecutor.execute | SettlementService.complete / reverse      (always inside the state-changing ACID transaction)
  ---> HistoryEventPublisher.publish(transaction)
       for each CUSTOMER wallet of the transaction (a SYSTEM_FUNDING side has no history):
         WalletStore.findById ---> owner userId;  UserDirectoryStore.findById ---> counterparty phone and name (null when absent)
         OutboxStore.append(OutboxEvent{aggregateId = OWNER wallet id, type TRANSACTION_HISTORY_UPSERT, payload = HistoryProjectionEvent.toPayload()})
  deposit:   1 event  (SYSTEM_CREDIT, PENDING)              transfer created: 2 events (OUTGOING + INCOMING, PENDING)
  settled:   2 events (COMPLETED)                           rejected: original 2 events (FAILED + failureReason) + reversal 2 events (COMPLETED, reversesTransactionId)
OutboxSweeper (aggregate id = Kafka key ---> one partition per owner wallet ---> strict per-wallet order)
  ---> topic transactions.lifecycle.events (OutboxSweeper.topicFor), headers event-id and event-type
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
| `V1__user_directory.sql` | `wallet.user_directory` | `UserDirectoryRepository` (Spring Data JDBC upsert) | Local read projection of identity users: `PK user_id`, `UNIQUE (phone_number)`, `CHECK` strict E.164 and non-blank name, `time_zone`, `synced_at`; no credentials; no dependency on the `identity` schema |
| `V2__wallets.sql` | `wallets` | `WalletEntity` + `WalletJpaRepository` (Spring Data JPA, `ddl-auto=validate`) | `CHECK (wallet_type = 'SYSTEM_FUNDING' OR balance >= 0)`, nullable `user_id` with `FOREIGN KEY` to `user_directory`, `UNIQUE (user_id)`, `ck_wallets_owner` (funding wallets have no user, customer wallets always do), `time_zone VARCHAR(64) NOT NULL DEFAULT 'Asia/Jerusalem'` (immutable, `updatable = false`), seeds 16 funding wallets |
| `V3__transactions.sql` | `transactions` | `TransactionRepository` (Spring Data JDBC) | `UNIQUE (initiator_wallet_id, idempotency_key)`, status state machine check, partial index on `PENDING`; `uq_transactions_reverses` (partial unique on `reverses_transaction_id`: a transaction is reversed at most once) |
| `V4__ledger_entries.sql` | `ledger_entries` | `LedgerEntryRepository` (Spring Data JDBC) | Signed amounts, `UNIQUE (transaction_id, entry_type)`, immutability trigger, deferred zero-sum trigger |
| `V5__outbox_events.sql` | `outbox_events` | `OutboxEventRepository` (Spring Data JDBC) | `locked_until`, `retry_count`, `tid` (request correlation id), partial claim index; `transaction_id` is nullable (`WALLET_PROVISIONED` has no ledger transaction) |
| `V6__payment_requests.sql` | `payment_requests` | `PaymentRequestRepository` (Spring Data JDBC) | Foreign keys to `user_directory` (requester, payer, `CHECK` different) and `transactions`; `CHECK` status set, `amount > 0`, `ILS`, `(status = 'ACCEPTED') = (transaction_id IS NOT NULL)`, `(status = 'PENDING') = (resolved_at IS NULL)`; `UNIQUE (requester_id, idempotency_key)`; indexes `(payer_id, status, created_at DESC)` and `(requester_id, created_at DESC)` |

All tables live in the `wallet` schema (Flyway `schemas=wallet`, `default-schema=wallet`, `table=flyway_schema_history`, `create-schemas=true`); runtime SQL is always qualified `wallet.<table>` and the ledger trigger function qualifies `wallet.ledger_entries`, so nothing depends on `search_path`. A development database created by the older single-schema migrations must be recreated (`docker compose down -v`).

`V3__transactions.sql` also holds `idx_transactions_source_created` and `idx_transactions_target_created` (`wallet_id, created_at DESC`) for the history query.

---

## 5. Observability Wiring (Implemented)
- Dev verbosity: `application.yml` defaults `com.platform.core`, `org.hibernate.SQL`, `org.hibernate.orm.jdbc.bind`, `JdbcTemplate` and `StatementCreatorUtils` to DEBUG/TRACE (override with `LOG_LEVEL_CORE`, `LOG_LEVEL_SQL`, `LOG_LEVEL_SQL_BIND`; tests keep SQL tracing at INFO); services, consumer and sweeper log step-by-step `debug` checkpoints.
- Logs: `LogContext` tags `flow`, `step` (`IDEMPOTENCY_CHECK`, `RESOLVE_RECIPIENT`, `BALANCE_LOCK`, `LEDGER_COMMIT`, `DEPOSIT_COMMIT`, `WALLET_INSERT`, `PROVISION`), `flow` also `WALLET_PROVISIONING` (steps `CONSUME`, `PROVISION`), `account_id`, `idempotency_key` in the services; phone numbers only masked (`+97250*****67`), never a password, hash or token; `TID`/`SID` from `CorrelationFilter`.
- Metrics: `payments.transactions.total{flow,currency,outcome}`, `payments.transactions.duration{flow,outcome}`, `payments.settlement.total{outcome}`, `payments.settlement.duration{outcome}`, `payments.settlement.reversal.blocked` and `payments.wallet.provisioning.total{outcome}` and `payments.payment_requests.total{operation=CREATE|ACCEPT|REJECT|LIST,outcome}` via `DomainMetrics`; payment request logs carry `flow=PAYMENT_REQUEST` and `step` (`CREATE`, `ACCEPT`, `REJECT`, `STATE_LOCK`, `ACCEPT_TRANSFER`). Bounded by `MetricsConfig`. Settlement logs carry `flow=SETTLEMENT`, `step` (`CONSUME`, `SETTLE`, `SETTLE_REVERSE`, `SETTLE_DLT`), `transaction_id`, `event_type`, and the original `TID`.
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
- An API gateway: clients call three ports today. TBD: one entry point routing `/api/v1/auth/**` and `/api/v1/users/**` to `identity-service`, `/api/v1/wallets/**`, `/api/v1/transfers/**` and `/api/v1/payment-requests/**` to `core-service` (the wallet service), `/api/v1/transactions/**` to `history-service`, with TLS termination, central JWT validation, distributed rate limiting and aggregated Swagger (see README section 9).
- Integration tests (PostgreSQL and Kafka) for the saga end to end across both services and `mvn verify` after Slice B (the updated integration tests compile but were not run).
- A compensation path for a user stuck in `PROVISIONING` (for example the wallet event lands in a dead-letter topic); a reconciliation job; RS256/JWKS instead of the shared HS256 secret; the denormalized `transaction_history_view` read model (CQRS).

---

## 7. Module `identity-service` (Microservices Split, Slice A)

Status: implemented and verified with the fast unit tests only (`mvn test -pl logs-observability,identity-service -Dtest="*Test,!*IntegrationTest" -Djacoco.skip=true`: 144 identity-service and 6 logs-observability tests GREEN). The PostgreSQL and Kafka integration tests and `mvn verify` are deferred. Slice B (section 3.1) is now implemented on the `core-service` side: it consumes `identity.users.events` and publishes `wallet.lifecycle.events`, so users no longer stay `PROVISIONING` once both services run.

```text
 [HTTP Client] ---> POST /api/v1/auth/register | login   GET /api/v1/users/me | /search   (port 8081, HS256 JWT shared with core-service)
      |
      v
 api.controller (AuthController, UserController) ---> service only
 service:  RegistrationService  (ONE ACID transaction: UserStore.insertIfAbsent status=PROVISIONING + OutboxStore.append USER_REGISTERED)
           AuthService, UserService, UserProvisioningService (PROVISIONING ---> ACTIVE, guarded and idempotent), OutboxService
 messaging: IdentityOutboxSweeper (@Scheduled) ---> [Kafka identity.users.events], key = userId, headers event-id / event-type / TID / SID
            WalletLifecycleConsumer (@KafkaListener, manual ack) <--- [Kafka wallet.lifecycle.events]  WalletProvisionedEvent {userId, walletId}
                 ---> UserProvisioningService.markWalletProvisioned ; unreadable payload ---> no ack ---> 3 retries ---> wallet.lifecycle.events.dlt
 repository: UserStoreAdapter, OutboxStoreAdapter (thin adapters) ---> UserRepository, OutboxEventRepository (Spring Data JDBC, `@Query` with named parameters, SQL qualified with the identity schema; rows UserRow, OutboxEventRow, OutboxProgressRow)
 [PostgreSQL]  schema identity:  users (V1), outbox_events (V2)      Flyway: schemas=identity, default-schema=identity, create-schemas=true

 Saga:  register ---> users(PROVISIONING) + outbox(USER_REGISTERED) ---> sweeper ---> identity.users.events ---> (core-service creates the wallet, section 3.1)
        wallet side ---> wallet.lifecycle.events (WALLET_PROVISIONED) ---> consumer ---> UPDATE users SET status='ACTIVE' WHERE status='PROVISIONING'
        Slice B (core-service, section 3.1) consumes identity.users.events and answers on wallet.lifecycle.events, so real users become ACTIVE.
```

| Class | Responsibility |
|---|---|
| `domain.User`, `UserStatus` | Immutable user with the status state machine `PROVISIONING -> ACTIVE` (terminal); `newUser` always starts `PROVISIONING`; `parseTimeZone` accepts only IANA ids |
| `domain.UserRegisteredEvent`, `WalletProvisionedEvent`, `OutboxEvent`, `ClaimedOutboxEvent`, `OutboxStatus`, `OutboxRetryPolicy`, `OutboxSettings` | Event and outbox model (pure Java) |
| `domain.port.UserStore`, `OutboxStore`, `PasswordHasher`, `TokenIssuer` | Ports; `UserStore.activateIfProvisioning` is the guarded transition |
| `service.RegistrationService` | Validate, hash outside the transaction, one transaction for user and outbox row, token after commit; 409 `PHONE_ALREADY_REGISTERED` rolls back both |
| `service.UserProvisioningService`, `ActivationOutcome` | `ACTIVATED`, `ALREADY_ACTIVE` (keeps the first `activated_at`), `UNKNOWN_USER` (acknowledged no-op) |
| `service.DomainMetrics` | `identity.auth.total{operation,outcome}`, `identity.users.activated.total{outcome}`, `identity.outbox.published.total{outcome}`, `identity.outbox.dead.total`, gauge `identity.outbox.pending` |
| `api.*`, `security.*`, `config.*` | Copied from `core-service` (no shared library): RFC-7807 handler, debug filter, JWT HS256 (`JWT_SECRET`, `JWT_ISSUER=bit-p2p-app`), security chain, Kafka config with DLT |
| Tests | `UserStatusTest`, `UserTest`, `RegistrationServiceTest`, `AuthServiceTest`, `UserProvisioningServiceTest`, `UserServiceTest`, `WalletLifecycleConsumerTest`, `IdentityOutboxSweeperTest`, `AuthControllerTest`, `UserControllerTest` (`@WebMvcTest`), `IdentityServiceDefaultsTest` (port, schema, topics, migrations), `ArchitectureTest`, plus the copied handler, filter, JWT, BCrypt, phone and password tests |

---

## 8. Module `history-service` (Microservices Split, Slice C: CQRS read side)

Status: implemented and verified GREEN with `mvn verify` (2026-12-22, Testcontainers PostgreSQL and Kafka, JaCoCo gates met): 129 tests in `history-service` (including `HistoryProjectionIntegrationTest`), 364 in `core-service`, 156 in `identity-service`, 6 in `logs-observability`.

`history-service` (port 8082, schema `history`) owns the denormalized read table `history.transaction_history_view` and nothing else. It has no foreign key, no join and no synchronous call to another service: the owner user and the counterparty (user id, phone, name) are copied into every row by the projector. It validates the shared HS256 JWT like `core-service` and never issues one. Base package `com.platform.history`; the layer rules are the same as in the other services (enforced by its `ArchitectureTest`, which also forbids raw `JdbcTemplate`).

```text
core-service (schema wallet)                                              history-service (schema history)
  DepositService / TransferExecutor / SettlementService
    ---> HistoryEventPublisher ---> wallet.outbox_events  (same ACID transaction as the state change)
  OutboxSweeper ---> Kafka transactions.lifecycle.events  (key = owner wallet_id, 6 partitions)
                                    |  manual ack, DefaultErrorHandler: 3 retries ---> transactions.lifecycle.events.dlt
                                    v
                            HistoryProjectorConsumer ---> HistoryProjectionService ---> HistoryStore.upsert
                                                                   ---> HistoryViewRepository.upsertRow
                                                    INSERT ... ON CONFLICT (owner_wallet_id, transaction_id) DO UPDATE ...
                                                    WHERE transaction_history_view.status = 'PENDING'      <- the state guard
  GET /api/v1/transactions[/{id}] ---> TransactionController ---> HistoryQueryService ---> HistoryStore ---> HistoryViewRepository
                                                    SELECT ... FROM history.transaction_history_view WHERE owner_user_id = :caller ...
```

| Class | Package | Responsibility |
|---|---|---|
| `HistoryEntry` | domain | One read-model row: a transaction as seen from one owner wallet, counterparty denormalized in |
| `TransactionHistoryFilter`, `PageResult<T>`, `TransactionType`, `TransactionStatus`, `TransactionDirection` | domain | Optional criteria (`from` after `to` is a 400), zero-based page, closed enums |
| `HistoryStore` | domain port | `upsert` (true when the state guard let the event through), `findPage`, `findByOwnerAndTransaction` |
| `HistoryProjectionService` | service | Applies one event through the port, records `history.projection.total{outcome=APPLIED\|IGNORED}` |
| `HistoryQueryService` | service | `list` (paging validated before any query, filter built, scoped to the JWT user) and `get` (foreign and unknown ids share one 404) |
| `HistoryMetrics`, `ProjectionOutcome` | service | Bounded metric tags: `history.projection.total{outcome}`, `history.query.duration{endpoint=LIST\|GET}` |
| `HistoryViewRow`, `HistoryViewRepository` | repository | Spring Data JDBC mapping and the only SQL: one native upsert (`ON CONFLICT`), a filtered page query with `LIMIT/OFFSET`, a count, a derived lookup |
| `HistoryStoreAdapter` | repository | Implements `HistoryStore`; maps `HistoryEntry` to rows and `Instant` to UTC `OffsetDateTime`; no SQL |
| `HistoryProjectorConsumer` | messaging | `@KafkaListener` on `transactions.lifecycle.events`; parses the payload (never logged), upserts, acknowledges only after the upsert; an unreadable payload is dead-lettered at once, a database error after 3 retries |
| `KafkaConfig` | config | Declares the topic and its `.dlt`; `DefaultErrorHandler` with `DeadLetterPublishingRecoverer` |
| `TransactionController`, `TransactionHistoryItemResponse`, `PageResponse<T>` | api | The moved endpoints (`@SecurityRequirement(name = "bearerAuth")`); `counterparty` is null for `SYSTEM_CREDIT` |
| `SecurityConfig`, `JwtKeys`, `JwtProperties`, `OpenApiConfig`, `MetricsConfig`, `GlobalExceptionHandler`, `HttpDebugLoggingFilter`, `Problem*`, `CurrentUser` | config, security, api | Same resource-server, RFC-7807 and verbose-dev wiring as the other services |

Tests (fast): `HistoryProjectorConsumerTest` (parsing, ack after upsert, redelivery, unreadable payload, database failure), `HistoryProjectionServiceTest` (upsert, state guard, idempotency, two wallets of one transfer), `HistoryQueryServiceTest` (scoping, filters, paging, 400 and 404), `HistoryStoreAdapterTest` (mapping, filter translation, the upsert guard in the `@Query`), `TransactionControllerTest` (HTTP contract with the real security chain), `HistoryServiceDefaultsTest` (port, schema, topic, JWT, the migration has no foreign key), `ArchitectureTest`. In `core-service`: `HistoryEventPublisherTest`, `HistoryProjectionEventTest`, `SettlementServiceTest` and the routing case of `OutboxSweeperRoutingTest`.

Database: Flyway `V1__history_view.sql` creates `history.transaction_history_view` with primary key `(owner_wallet_id, transaction_id)` and the indexes `(owner_user_id, occurred_at DESC, transaction_id DESC)` and `(owner_user_id, transaction_type, status, occurred_at DESC)`.

Consistency: the read model is eventually consistent (a new transaction appears once the projector applied its event, usually well under a second); a replayed or out-of-order event can never move a terminal row (`COMPLETED`, `FAILED`) back.

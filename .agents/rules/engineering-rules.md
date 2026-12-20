---
description: Core engineering discipline, review gates, build commands, financial invariants, and module boundaries for all agents
alwaysApply: true
---

# Engineering Rules & Agent Discipline

## 1. Workflow & Review Gates
1. **Objective Engineering First (No People-Pleasing):**
   - Never agree just to please the user. Challenge flawed assumptions, point out architectural trade-offs, and recommend the cleanest, most idiomatic engineering solution backed by facts.
   - Read existing implementation and nearby tests before changing behavior; never guess paths, commands, or APIs.
2. **Mandatory Plan-First Workflow For Every Change:**
   - For EVERY change request—code, tests, documentation, configuration, or schema—follow all five phases in `plan-first-workflow/SKILL.md`. Do not skip its read-only regression audit, plan and approval gate, Red-before-Green TDD, or final regression audit.
   - Present the plan and stop for explicit user approval (`Status: PLAN ONLY`) before editing, creating, moving, or deleting any project files.
   - For non-behavioral changes (docs/config), explain why behavior tests do not apply and verify the artifact directly instead of adding artificial tests.
3. **Surgical, Incremental Changes (Zero Over-Engineering):**
   - Break large changes into small, independently verifiable milestones.
   - Touch only files directly required by the approved milestone; never bundle unrelated refactorings.

## 2. Strict Module Boundaries (`bit-payments-platform`)
- **`logs-observability`:** Reusable Spring Boot Auto-Configuration Starter owning `LogContext` (`TID`, `SID`, `AutoCloseable` dynamic tags), `CorrelationFilter`, `KafkaContextInterceptor`, `MdcTaskDecorator`, and structured JSON `logback-spring.xml`. Zero business logic.
- **`core-service`:** Main payment/ledger application organized into clean internal packages:
  - `com.platform.core.domain`: Pure business entities, immutable value objects (`Money`), state machines, domain exceptions. **STRICT RULE:** Zero Spring Framework, JPA, Redis, or Kafka dependencies allowed inside `domain`.
  - `com.platform.core.service`: Application orchestration, tight `@Transactional` boundaries, idempotency coordination, domain metrics recording.
  - `com.platform.core.repository`: Spring Data JPA entities/repositories, PostgreSQL locking queries, Flyway migrations.
  - `com.platform.core.messaging`: Kafka producers/consumers, key-based partitioning, manual offset ack, DLT handling.
  - `com.platform.core.api`: REST controllers, validated request/response DTOs, `GlobalExceptionHandler`.
  - `com.platform.core.config`: Spring beans, `MetricsConfig` (`MeterFilter`), Resilience4j/Kafka/Redis wiring.

## 3. Environment, Build & Execution Guardrails
- **Maven & Java 21:** Use Java 21 and preserve standard Maven layouts. On Windows, execute Maven directly via IntelliJ's bundled binary:
  `C:\Program Files\JetBrains\IntelliJ IDEA 2026.2.3\plugins\maven-plugin\lib\maven3\bin\mvn.cmd`
  Do NOT search the filesystem for Maven.
- **Docker & Git:** Do NOT run `docker compose up` or `git commit` unless explicitly requested by the user.
- **Living Artifacts:**
  - Keep `DESIGN.md` updated with Financial Invariants, TPS right-sizing, and ASCII flow diagrams (`--->`).
  - Keep `ARCHITECTURE.md` in sync with the implemented code per `architecture-map-sync/SKILL.md`: present a Class & Logic Blueprint before coding a milestone, and update the file right after its tests pass.
  - Update `api-tests.http` with executable IntelliJ HTTP Client requests (`{{$uuid}}` and JS assertions) whenever REST endpoints are added or changed.

## 4. Verbose Development Observability
- Follow `verbose-dev-observability/SKILL.md`: keep the DEBUG/TRACE logging defaults in `application.yml` (production overrides them with `LOG_LEVEL_*`), keep `HttpDebugLoggingFilter` working, and add step-by-step `log.debug(...)` checkpoints (inputs, query outcomes, gate decisions, state transitions; never secrets) to every new service, consumer, and relay.

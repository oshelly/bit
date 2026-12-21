---
name: readme-runbook-sync
description: Keeps README.md, the runbook and decision record of the project, complete and in sync with the code. Requires run and test instructions, API versioning, architecture and ERD references, design and security decisions, assumptions, known limitations and a TBD improvements list.
---

# README Runbook Sync

`README.md` is the first file a reviewer or new engineer reads. It must be accurate against the code at every milestone. Apply this skill whenever an endpoint, schema, configuration property, security rule, build command or known limitation changes, and after each milestone's tests pass (together with `architecture-map-sync/SKILL.md`).

## Required sections (all of them, in this order)
1. **Overview:** what the product does, the modules (`logs-observability`, `core-service`), and the implemented capabilities.
2. **How to Run the App:** prerequisites (Java 21, Maven, Docker), `docker compose up -d` (PostgreSQL and Kafka), starting `core-service`, the environment variables that matter (`JWT_SECRET`, `JWT_TTL`, `JWT_ISSUER`, `SPRING_KAFKA_BOOTSTRAP_SERVERS`, `app.wallet.initial-balance`), the Swagger and actuator URLs, and how to use `api-tests.http`. Commands must be copy-paste exact.
3. **How to Run Tests:** the fast loop (`mvn test -Dtest="*Test,!*IntegrationTest" -Djacoco.skip=true`, no Docker), the full gate (`mvn verify`: Testcontainers integration tests plus the JaCoCo gate), and what each covers.
4. **API Versioning Strategy:** URI versioning under `/api/v1`. State the rule for breaking changes (a new `/api/v2` prefix served side by side, `/api/v1` stays until deprecated) and that additive fields are non-breaking.
5. **API Overview:** a table of every endpoint (method, path, auth, idempotency header, success and main error statuses) matching `DESIGN.md` section 3.4 and `api-tests.http`.
6. **Architecture & ERD References:** links to `ARCHITECTURE.md` (class and wiring map), `DESIGN.md` (invariants, flows, schema plan) and `docs/diagrams.drawio` (architecture, ERD and flow pages), plus a short inline ERD.
7. **Important Design & Security Decisions:** double-entry zero-sum ledger, ordered row locks, idempotency model, transactional outbox, JWT and BCrypt choices, ownership rules, no personal data in logs. One line of "why" each, pointing to the `DESIGN.md` section.
8. **Assumptions:** single currency, simulated settlement, no KYC, development defaults, and any other premise the code relies on.
9. **Known Limitations:** gaps that exist today and their impact. Never hide a limitation that a reviewer could discover.
10. **What Should Improve (TBD):** not implemented, listed as `TBD`. It MUST explicitly include: TLS/SSL termination, SMS OTP, Refresh Token Rotation, Redis Velocity/Rate Limiting, Cursor Pagination, and the two architecture items below. Add new items as they appear.

## Rules
- Write clean English only. No emojis, no marketing language.
- Every command, path, endpoint, property and number in the README must be verified against the code or build files before it is written. Never guess.
- When code changes behavior, update the README in the same milestone; a stale README is a failed milestone.
- Do not duplicate `ARCHITECTURE.md` or `DESIGN.md`; summarize and link.
- If a section would be empty, write `None.` rather than omitting it.

## Required architecture bullets under "What Should Improve (TBD)"
`README.md` section 9 and `DESIGN.md` (its "What Should Improve (TBD)" section) MUST each contain these two bullets, kept in sync:
- **Microservices Decomposition with Database-per-Service:** Evolve the current Modular Monolith into independently deployable bounded-context microservices (**Identity & User Service**, **Wallet & Core Ledger Service**, **Payment Requests Service**, and **Notifications Service**), where each microservice owns its own isolated database schema (strictly no shared tables or cross-service joins) and coordinates cross-service workflows asynchronously via domain events over Kafka (Saga pattern) instead of distributed 2PC transactions.
- **Denormalized Transaction History Read Model (CQRS):** Maintain a dedicated, single-table flattened read projection (`transaction_history_view`) populated asynchronously via Kafka consumers, eliminating multi-table `JOIN` overhead across `transactions`, `wallets`, and `users` and maximizing read throughput at high scale.

# Agent Governance & Engineering Standards

Before planning, designing, or modifying any file in this repository, read and strictly enforce:
1. **Core Engineering Rules (Always Apply):** `.agents/rules/engineering-rules.md`
2. **Plan-First & TDD Workflow:** `.claude/skills/plan-first-workflow/SKILL.md`
3. **Fintech & Payments Standards:** `.claude/skills/fintech-domain-rules/SKILL.md`
4. **Database & Flyway Rules:** `.claude/skills/database-flyway-design/SKILL.md`
5. **Observability & MDC Standards:** `.claude/skills/observability-mdc/SKILL.md`
6. **Micrometer & Prometheus Metrics:** `.claude/skills/metrics-micrometer/SKILL.md`
7. **Exception Hierarchy:** `.claude/skills/exception-hierarchy/SKILL.md`
8. **Architecture Map Sync (Blueprint before code, update after green):** `.claude/skills/architecture-map-sync/SKILL.md`
9. **Verbose Dev Observability (DEBUG/TRACE defaults, HttpDebugLoggingFilter, step-by-step debug logs):** `.claude/skills/verbose-dev-observability/SKILL.md`

Never skip the Plan-Only approval gate (`Status: PLAN ONLY`) or TDD Red-before-Green phases. All code, comments, SQL, configuration, and documentation must be written in clean English only.

## Clean Code & Spring Idiomatic Rules (Mandatory)
10. **Readable Conditions & Self-Documenting Naming:**
    - Extract every compound boolean condition (`&&`, `||`, multi-part checks) into a clearly named local boolean (`boolean isTerminalState`, `boolean hasSufficientBalance`) or a descriptive private predicate method.
    - Every class, method, variable and lambda parameter has an explicit, domain-meaningful name. No cryptic abbreviations (`tx`, `pr`, `le`, `ob`, `req`, `res`, single-letter lambda parameters).
11. **Idiomatic Spring Framework & AOP:** Prefer standard Spring annotations (`@Transactional`, `@Retryable` / `spring-retry`, `@Async`, `@Scheduled`, `@ConfigurationProperties`) over hand-rolled loops or manual transaction templates wherever they fit cleanly.
12. **Spring Data Repositories Over Raw `JdbcTemplate` SQL:** Do not write SQL text inside `jdbcTemplate.update(...)` / `jdbcTemplate.query(...)`. Use Spring Data JPA / Spring Data JDBC `Repository` interfaces with derived query methods or cleanly formatted `@Query` annotations using named parameters (`:paramName`). Native `@Query` is reserved for PostgreSQL-specific constructs (`ON CONFLICT ... DO UPDATE`, `FOR UPDATE SKIP LOCKED`) and lives inside the repository interface.
    - Legacy raw-`JdbcTemplate` adapters in `core-service` and `identity-service` are migrated in a dedicated cleanup slice; new and touched code follows this rule immediately.

# Agent Governance & Engineering Standards

Before planning, designing, or modifying any file in this repository, read and strictly enforce:
1. **Core Engineering Rules (Always Apply):** `.agents/rules/engineering-rules.md`
2. **Plan-First & TDD Workflow:** `.agents/skills/plan-first-workflow/SKILL.md`
3. **Fintech & Payments Standards:** `.agents/skills/fintech-domain-rules/SKILL.md`
4. **Database & Flyway Rules:** `.agents/skills/database-flyway-design/SKILL.md`
5. **Observability & MDC Standards:** `.agents/skills/observability-mdc/SKILL.md`
6. **Micrometer & Prometheus Metrics:** `.agents/skills/metrics-micrometer/SKILL.md`
7. **Exception Hierarchy:** `.agents/skills/exception-hierarchy/SKILL.md`
8. **Architecture Map Sync (Blueprint before code, update after green):** `.agents/skills/architecture-map-sync/SKILL.md`
9. **Verbose Dev Observability (DEBUG/TRACE defaults, HttpDebugLoggingFilter, step-by-step debug logs):** `.agents/skills/verbose-dev-observability/SKILL.md`

Never skip the Plan-Only approval gate (`Status: PLAN ONLY`) or TDD Red-before-Green phases. All code, comments, SQL, configuration, and documentation must be written in clean English only.

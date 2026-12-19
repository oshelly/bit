---
name: plan-first-workflow
description: Mandatory collaborative workflow enforcing Plan-Discuss-Approve, regression safety checks, and strict TDD (tests before implementation) for every requested change.
---

# Plan-First & TDD Collaborative Workflow

For EVERY requested change, new feature, refactoring, or bugfix, follow this strict 5-phase lifecycle. NEVER skip phases or write production code prematurely.

## Phase 1: Requirement Analysis & Regression Audit (Read-Only)
1. **Understand Need & Requirement:** Analyze the business need and financial invariants objectively (challenge flawed assumptions; no people-pleasing).
2. **Inspect Code & Existing Test Coverage:** Read relevant production files AND inspect existing unit/integration tests covering the target area.
3. **Identify Regression Gaps:** Explicitly note whether existing behavior already has test coverage or if regression tests must be written first.

## Phase 2: Architectural & Test Plan Proposal (PLAN ONLY)
Present a structured technical plan containing:
- **Goal & Scope:** Affected module(s) (`logs-observability`, `core-service`) and packages (`api`, `service`, `domain`, `repository`, `messaging`).
- **Contract / Schema / Event Changes:** Exact REST endpoints, Kafka topics/payloads, or Flyway SQL schema plan (following `database-flyway-design/SKILL.md`).
- **Observability & Metrics Plan:** Exact `LogContext` tags and bounded-cardinality Micrometer metrics to add.
- **Regression & TDD Test Strategy:**
    - *Existing Behavior (Regression):* Tests to verify/add first so existing features cannot break.
    - *New Behavior (TDD):* Exact unit, integration, and concurrency test cases to write BEFORE production code.
- **Incremental Milestones:** Small, independently verifiable implementation steps.

End Phase 2 with: **"Status: PLAN ONLY — Waiting for your feedback, discussion, and explicit approval before writing any tests or code."**

## Phase 3: Interactive Discussion & Refinement
- Discuss the plan and test scenarios with the user, refine edge cases (concurrency, idempotency, partial failures), and wait for explicit approval.
- Do NOT create or modify files during this phase.

## Phase 4: Baseline Regression & TDD Red Phase (After Approval)
1. **Verify / Add Regression Baseline:** Run existing tests to confirm a clean **GREEN** baseline before any behavioral change.
2. **Write Failing TDD Tests (RED):** Write the new unit/integration tests covering the approved requirements and edge cases.
3. **Run Tests & Confirm Failure:** Execute Maven test command and verify the new tests fail for the expected reason (missing implementation).

## Phase 5: Incremental Implementation, Regression Audit & Verification (GREEN)
- Implement **one approved milestone at a time** with the minimal, cleanest production code needed to pass the TDD tests.
- After each milestone, run focused tests and confirm BOTH existing regression tests and new TDD tests pass (**GREEN**) before continuing.
- After the final milestone, run the full test suite (`mvn test` / `mvn verify`). Verify module boundaries, update `api-tests.http` if REST endpoints changed, and inspect the diff for unrelated edits.
- Report changes, exact Maven commands and results, and any remaining edge cases before considering the task complete.

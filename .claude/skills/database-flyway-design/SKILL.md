---
name: database-flyway-design
description: Mandatory database schema planning phase and Flyway migration discipline (one migration file per table, in-place edits during development, strict schema validation).
---

# Database Schema Planning & Flyway Migration Standards

Apply this skill whenever introducing new persistence entities, modifying table structures, indexes, constraints, or database queries.

## 1. Mandatory Schema Planning Gate (Before Writing SQL or Entities)
Before creating any Flyway SQL script or JPA entity, present a dedicated **Database Schema Plan** inside Phase 2 of `plan-first-workflow` covering:
1. **Table Purpose & Ownership**
2. **Columns, Types & Constraints:**
   - Primary keys (`UUID` or `BIGINT GENERATED ALWAYS AS IDENTITY`).
   - Exact monetary types (`NUMERIC(19, 4)` — NEVER `FLOAT` or `DOUBLE PRECISION`).
   - Timezone-aware timestamps (`TIMESTAMPTZ NOT NULL DEFAULT NOW()`).
   - Domain invariants enforced at the DB level (`NOT NULL`, `UNIQUE`, `CHECK` constraints such as `CHECK (balance >= 0)`, `CHECK (amount > 0)`).
   - Optimistic locking column (`version BIGINT NOT NULL DEFAULT 0`) where concurrent updates occur.
3. **Indexes & Query Access Patterns:** Explicitly list every index (`UNIQUE`, composite, partial) and map it to the exact `WHERE` / `ORDER BY` query that requires it.
4. **Concurrency & Locking Strategy:** Define how rows are locked (`SELECT ... FOR UPDATE` sorted by ID, optimistic `@Version`, or `INSERT ... ON CONFLICT DO NOTHING` for idempotency).

Wait for explicit user approval of the Database Schema Plan before creating or modifying SQL files.

## 2. One Migration File Per Table (Strict File Organization)
- Store all migrations in `core-service/src/main/resources/db/migration/`.
- Maintain a **strict 1-to-1 mapping between Flyway files and database tables**, ordered by dependency (`V<N>__<table_name>.sql`):
  - Example: `V1__accounts.sql`, `V2__ledger_entries.sql`, `V3__idempotency_keys.sql`, `V4__outbox_events.sql`.
- Each file must contain the complete, self-contained DDL for that single table (`CREATE TABLE`, `CHECK` constraints, `FOREIGN KEY` constraints, and `CREATE INDEX` statements).

## 3. Pre-Production In-Place Editing Policy (Zero Version Bloat)
- **No Patch Migrations During Development:** Because there is no live production data during development/interview execution, **NEVER** create incremental `ALTER TABLE` patch files (`V5__add_column.sql`, `V6__fix_index.sql`, etc.).
- **Edit Owning File Directly:** When a table's structure needs changes, modify its original `V<N>__<table_name>.sql` file directly in-place so each table definition stays clean and single-source-of-truth.

## 4. JPA & Runtime Alignment
- Hibernate DDL generation must ALWAYS be set to `spring.jpa.hibernate.ddl-auto=validate`. Never use `update`, `create`, or `create-drop`.
- Every JPA `@Entity` field, nullability, length, and precision must match its corresponding Flyway SQL column definition 1-to-1.

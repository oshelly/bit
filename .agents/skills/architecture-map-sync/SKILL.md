---
name: architecture-map-sync
description: Keeps ARCHITECTURE.md, the bird's-eye blueprint of the implemented codebase (layer diagram, class inventory, use-case wiring map), in sync with the code. Requires a Blueprint before each milestone and an update after its tests pass.
---

# Architecture Map Sync

`ARCHITECTURE.md` at the repository root is the visual blueprint of what is **actually implemented**. It is not a design document: `DESIGN.md` holds the intended design, `ARCHITECTURE.md` holds the current code. Never describe planned classes as existing.

## 1. Required Contents of `ARCHITECTURE.md`
1. **Layer & Class Dependency Diagram (ASCII).** Show allowed dependency direction with `--->`. Include the module boundary (`logs-observability` vs `core-service`) and the external systems (PostgreSQL, Redis, Kafka) actually wired in code.
2. **Package-by-Package Class Inventory.** One table per package with exactly these columns: `Class`, `Layer`, `Single Responsibility`, `Key Dependencies`. List every production class, one row each. Test classes are summarized in a short separate list.
3. **End-to-End Use-Case Wiring Map.** One block per use case, following the real call path:
   `HTTP Endpoint ---> Controller ---> Service ---> Domain ---> Repository / DB Tables / Redis / Kafka`
   Name the real classes and methods, the DB tables read or written, the locks taken, the metrics, and the error codes returned.
4. **Database Map.** Each Flyway file, its table, and the JPA entity (or the JDBC adapter) that maps it.
5. **Not Yet Implemented.** A short list of planned items, clearly separated from the implemented sections.

## 2. Workflow Rules
1. **Blueprint before code.** Before writing any code or tests for a new milestone, present the proposed `ARCHITECTURE.md` additions as a **Class & Logic Blueprint** inside the plan (new classes with layer, responsibility, and dependencies, plus the new use-case wiring). Wait for explicit approval, as required by `plan-first-workflow`.
2. **Update after green.** Immediately after the milestone's tests pass, update `ARCHITECTURE.md` so it matches the code that was merged. Do this before reporting the milestone as complete.
3. **Verify against the code.** Before updating, list the production classes (`Glob`/`Grep`) and confirm every row exists and every dependency is real. Remove rows for deleted or renamed classes.
4. **Keep it surgical.** Edit only the affected sections. Do not rewrite unrelated parts or reformat the whole file.
5. **No drift.** If the code and the diagram disagree, fix `ARCHITECTURE.md` (or flag the code as wrong). Never leave both.
6. **Layer rules stay visible.** The diagram must show the ArchUnit-enforced rules: `domain` has no Spring/JPA/Redis/Kafka dependencies, `service` depends only on `domain` ports, `repository` implements ports, and `api` does not touch `repository` or `messaging`.
7. Clean English only. No secrets, no customer data, no unbounded identifiers in examples.

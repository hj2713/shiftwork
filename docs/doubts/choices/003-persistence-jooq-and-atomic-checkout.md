# 003 — Persistence & Atomic Checkout: jOOQ + Flyway

Status: Decided (`D-109`).

## What Atomic Checkout Solves (`RUN-02`)

If two agents or wakes read a `todo` task and then update it in Java memory, both can claim it and run duplicate LLM work. An atomic DB-level conditional update (`UPDATE ... SET status = 'in_progress', checkout_run_id = ... WHERE id = ... AND status IN (...) AND checkout_run_id IS NULL RETURNING *`) lets Postgres serialize contenders with a row lock: one wins, the loser gets 0 rows and returns HTTP `409 Conflict`.

## Decision: jOOQ + Flyway (No JPA/Hibernate)

- **Why not Spring Data JPA:** Hibernate's L1 session cache, dirty checking, and lazy loading cause stale-read bugs alongside explicit atomic `UPDATE` queries and hide real SQL behavior.
- **Why jOOQ (with Flyway):** Writes explicit, compile-time type-safe SQL directly in Java—ideal for conditional `UPDATE ... RETURNING`, `SELECT ... FOR UPDATE`, partial unique indexes, and recursive org queries with zero ORM cache magic.

## Current context

`D-124` puts PostgreSQL access for profiles and companies in the `:database` module. Feature-local SQL would spread database-specific changes across packages. A generic table-level interface would leave ownership scoping to every caller. Repository methods express operations such as creating a company and its owner together, or finding a company by both company and owner IDs. Each engine can implement those guarantees using its own queries and schema.

Flyway keeps the schema and upgrade history together. A replacement engine would need its own schema migrations, a data transfer, and verification of equivalent behavior. Task claims and their HTTP behavior still need implementation under [RUN-02](../../prds/PRD-002-task-execution-governance.md).

# Roadmap

Read this first when resuming. Update it in the same commit as the work it describes.

## Milestones

- [x] **1. Build skeleton** — Maven modules on `be.imgn.parent:parent`, wrapper, JPMS modules, docs.
- [x] **2. Storage** — `PageStore` SPI + `FilePageStore`, buffer pool, slotted pages, heap file, B+tree.
- [x] **3. SQL front-end** — type descriptors, lexer, AST, parser. (The binder moved to milestone 4.)
- [x] **4. Execution** — catalog, planner, operators, expressions; SQL end to end, autocommit.
- [ ] **5. Transactions** — snapshots, isolation levels, row conflicts, savepoints, vacuum, streaming results.
- [ ] **6. Durability** — WAL, group commit, checkpoints, crash recovery, persistent catalog.
- [ ] **7. JDBC** — connections, statements, prepared statements, result sets, metadata.
- [ ] **8. Performance pass** — benchmark harness, batch operators, scalar `Kernels` and `VectorKernels`
  (ADR 0005), bytecode-compiled expressions.

Later, deliberately deferred (abstractions are kept ready, see `ARCHITECTURE.md`):

- In-memory databases (`MemoryPageStore` + no-op `Wal`).
- Network server and remote `Session` for the JDBC driver.
- Window functions, recursive CTEs, views, triggers, procedures, JSON, arrays.

## Current milestone: 5. Transactions

Plan (design in ADR 0002; details are recorded in ADR 0010 as they land). Steps, in order, one
commit each:

1. [x] `tx` core: `TxManager`, `Transaction` (undo log, savepoints, waits), `Snapshot`,
   `TupleHeader`.
2. [x] `ExecContext` (parameters + snapshot) handed to `Operator.open`; one transaction per statement.
3. [x] Versioned rows under the existing lock: tuple header, visibility in scans, version-aware unique checks,
   statement atomicity by undo, format version 2 (`nextXid` in the meta page).
4. [x] Concurrency: schema lock instead of the database lock, row-conflict waits, deadlock
   detection, statement restart under READ COMMITTED, per-table key lock for unique checks.
5. [x] Explicit transactions: `BEGIN`/`COMMIT`/`ROLLBACK`/`SAVEPOINT`/`RELEASE`,
   `SET TRANSACTION`, isolation levels, failed state, rollback of open work on close; two-session
   SQL scripts.
6. [x] Streaming results (ADR 0009, supersedes ADR 0008).
7. [x] Vacuum: dead-version removal, `VACUUM`, automatic trigger, reuse of freed heap space.
8. [ ] Docs: ADR 0010, `SQL.md`, `ARCHITECTURE.md`.

Agreed deviations from PostgreSQL: DDL is not transactional (rejected inside a transaction block);
READ COMMITTED restarts a statement on a write conflict instead of re-checking the row;
`SERIALIZABLE` is rejected; without a WAL, rollback physically undoes changes.

## Milestone 4 as delivered

SQL runs end to end on a file database through the public API (`Mimir.open` → `Database` →
`Session.execute` → `Result`), autocommit.

Runtime values, casts, row codec, index key codec; persistent catalog (meta page + catalog
heap of `CREATE` statements); expression compiler; operators (seq scan, values, filter, project,
sort, limit, nested-loop and hash join of every kind, hash aggregate, distinct/intersect/except with `ALL`,
append); index scans for equality prefixes and ranges (`IndexChooser`); hash keys from the
equalities of a join condition (`JoinKeys`); one-pass planner; `INSERT`/`UPDATE`/`DELETE`/`TRUNCATE`
with defaults, identity, `NOT NULL`, `CHECK`, unique indexes, `RETURNING`, `ON CONFLICT DO NOTHING/UPDATE`;
scalar, `IN` and `EXISTS` subqueries, correlated or not (`Subqueries`); `CREATE/DROP TABLE/INDEX`;
`EXPLAIN` for queries; prepared statements (`Session.prepare` → `PreparedQuery`) and a per-session
plan cache (ADR 0007); SQL script runner (`mimir/src/test/resources/sql/*.test`, format described in
`SqlScriptTest`).

## Known gaps left behind on purpose

- Executor: rows are `Object[]` (ADR 0006); sorts, joins and aggregates are in-memory only, and
  the results of data-changing statements are materialised.
- Plan cache: only queries keep their plan; DML is compiled at every execution (ADR 0007).
- Subqueries: a correlated subquery is re-run for every outer row and never uses an index on the
  correlation (`IndexChooser` only takes constants); no decorrelation into joins. Subplans are not
  shown by `EXPLAIN`. No `ANY`/`ALL`/`SOME`, no row-valued `IN`.
- Vacuum runs in the session that commits; there is no background worker. Pages with freed
  space are remembered in memory only, so after a reopen they are reused once the next vacuum has
  visited them.
- Foreign keys are rejected (`0A000`). Identity counters are recomputed as `max(column)` after a
  reopen. DDL is not transactional and cannot run inside a transaction block; dropped tables and indexes do not free their pages.
- Text ordering is by code point (PostgreSQL `C` collation); no other collations.

- Parser: no `CREATE/DROP SCHEMA`, `CREATE/DROP SEQUENCE`, `ALTER TABLE`, `JOIN ... USING`,
  `NATURAL JOIN`, `IS [NOT] TRUE/FALSE/DISTINCT FROM`, row constructors, `E''` strings, dollar
  quoting, three-part names, window functions. Add each with its executor support.

- Storage: page checksums reserved but not computed; B+tree nodes never merge and empty leaves
  are not freed, so an index on an ever-increasing column grows although vacuum empties its old
  leaves; dropped objects do not return their pages.
- Storage: nothing is logged yet; a crash can corrupt a file until milestone 6.
- `BufferPool` does I/O while holding a page-table stripe lock; revisit in milestone 8.

## Open questions for the user

- SQL dialect details beyond the PostgreSQL subset in `SQL.md` (to be discussed).

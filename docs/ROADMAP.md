# Roadmap

Read this first when resuming. Update it in the same commit as the work it describes.

## Milestones

- [x] **1. Build skeleton** — Maven modules on `be.imgn.parent:parent`, wrapper, JPMS modules, docs.
- [x] **2. Storage** — `PageStore` SPI + `FilePageStore`, buffer pool, slotted pages, heap file, B+tree.
- [x] **3. SQL front-end** — type descriptors, lexer, AST, parser. (The binder moved to milestone 4.)
- [x] **4. Execution** — catalog, planner, operators, expressions; SQL end to end, autocommit.
- [x] **5. Transactions** — snapshots, isolation levels, row conflicts, savepoints, vacuum, streaming results.
- [x] **6. Durability** — WAL, group commit, checkpoints, crash recovery, page checksums.
- [x] **7. JDBC** — connections, statements, prepared statements, result sets, metadata.
- [x] **8. Performance check** — benchmark harness, profiles, and a review with numbers of the
  structural choices that are expensive to change, each ending in a recorded decision.
- [ ] **9. Performance pass** — the hot spots milestone 8 measured, heap-only updates, operation
  records in the log (ADR 0013); then batch operators, scalar `Kernels` and `VectorKernels`
  (ADR 0005) and bytecode-compiled expressions.

ADRs written before 2026-12-02 say "milestone 8" for what is now milestone 9.

Later, deliberately deferred (abstractions are kept ready, see `ARCHITECTURE.md`):

- In-memory databases (`MemoryPageStore` + no-op `Wal`).
- Network server and remote `Session` for the JDBC driver.
- Window functions, recursive CTEs, views, triggers, procedures, JSON, arrays.

## Foreign keys as delivered

Taken ahead of milestone 9 at the owner's request (ADR 0014). Declared in `CREATE TABLE` against
a primary key or unique constraint of an existing table or of the table itself; all five actions
for `ON DELETE` and `ON UPDATE`; both sides write and then check against every stored version,
waiting for transactions in progress (`exec.KeySearch`, `exec.Referential`); rules for
`DROP TABLE`, `DROP INDEX` and `TRUNCATE`; `mimir_catalog.foreign_keys` and the JDBC key
metadata. Tests: `15_foreign_keys.test`, `14_catalog.test`, `ConcurrencyTest`,
`CrashRecoveryTest`, `StatementParserTest`, `MetaDataTest`. What is left is in `docs/TODO.md`.

## ALTER TABLE as delivered

Taken ahead of milestone 9 at the owner's request (ADR 0015). `ALTER TABLE [IF EXISTS]` with
several actions per statement: add, drop and retype columns (by writing the table again into a
new heap, version headers kept), set and drop defaults and `NOT NULL`, add and drop primary
keys, unique keys, checks and foreign keys, rename the table, columns and constraints. Built on
`sql.ast.SqlPrinter`, a canonical `Table.definition()` with every constraint named,
`catalog.Alteration`, `Catalog.alter`, `exec.Alterer` and `exec.TableCopy`; foreign keys are now
resolved per catalog generation. Tests: `16_alter_table.test`, `SqlPrinterTest`,
`TableDefinitionTest`, `StatementParserTest`, `CrashRecoveryTest`, `ConcurrencyTest`.

On the way, a bug of the foreign-key work was found and fixed: a referencing row whose deletion
was being rolled back could be taken for deleted (`KeySearch`).

## Timeouts and cancellation as delivered

Taken ahead of milestone 9 at the owner's request. A `tx.Watch` per running statement holds its
deadline, its lock timeout and the cancel request; waits for a transaction and for the schema
lock run in 10 ms slices with a look at it, the loops over rows look every 1024 rows, and no
thread is interrupted. `Session.cancel()`, `lockTimeout`, `statementTimeout` and their
`DatabaseOptions` defaults; `SET` / `RESET` / `SHOW lock_timeout | statement_timeout`
(`engine.Settings`); in the driver `Statement.cancel()`, `setQueryTimeout` and the URL
properties `lockTimeout` and `statementTimeout`. `55P03` on a lock timeout, `57014` on a
statement timeout or a cancel. Tests: `ConcurrencyTest`, `17_timeouts.test`, `StatementTest`.

## Current milestone: 9. Performance pass

Not started. The order is by measured gain per cost (`docs/BENCHMARKS.md`, ADR 0013). After
each step, run the benchmarks again and add a dated section to `docs/BENCHMARKS.md`.

- [x] **Index seek without copying the leaf.** A scan told its bound copies only the entries it
  can use when it ends within eight of them (`BTree.seek(from, stop)`), else a leaf as before.
  Point lookups on one thread: 1.5 times; see `docs/BENCHMARKS.md`.
- [x] **Commit path.** One flush now serves every waiting commit (`FileWal.flush`): 7.6 commits
  per force at 16 threads instead of 1.5, and the log reuses its buffer. `RELAXED` keeps its
  write per commit, as it promises that a commit survives a crash of the process; commits
  without it are a third level, `Durability.ASYNC`, written and forced by a background thread
  (`engine.LogWriter`) about every 100 ms. Still open: evicting a dirty page forces the log
  from the evicting session.
- [ ] **Per-statement overhead.** Ask for due vacuums without listing every table (8 % of an
  update); look for the same kind of cost in the profiles once the larger ones are gone.
- [ ] **Writers in parallel.** Replace the lock per table around unique checks and row storage
  (63 to 80 % of writers' waiting; 4 threads are slower than 1) by protection per key.
- [ ] **Vacuum out of the foreground.** No whole-table scan in the session that crosses the
  threshold (15 to 27 % of update time).
- [ ] **Heap-only updates and page pruning** (ADR 0013, decision 1; data format 4): no index
  entries for a new version when no indexed column changes and it fits its page.
- [ ] **Operation records in the log** (ADR 0013, decision 4): slotted-page operations instead
  of byte differences; whole pages after a checkpoint stay.
- [ ] **Decode only the columns a query reads** (76 % of a full scan).
- [ ] **Buffer pool size** as a `DatabaseOptions` setting, and a benchmark on data larger than
  memory.
- [ ] **Batch operators, `Kernels` and `VectorKernels` (ADR 0005), compiled expressions** — what
  this milestone was first meant for, now last: scans already run at 7 million rows per second.

Kept as they are (ADR 0013): the heap with a separate primary-key index, and the 24-byte tuple
header.

## Milestone 8 as delivered

Module `mimir-benchmarks` (sources in `src/benchmarks/java`, run by hand, never by the build;
plain JDK, no JMH; the exported API and the JDBC driver only) with throughput scenarios on 1, 4
and 16 threads under `SYNC` and `RELAXED`, scenarios that put numbers on structural choices, and
an optional Flight Recorder profile per measurement summarised as text (execution, allocation,
lock waits, file forces). Baseline results and profiles in `docs/BENCHMARKS.md`; the review of
the four structural choices, with two kept and two to change, in ADR 0013. No engine change.

## Milestone 7 as delivered

`mimir-jdbc` is a JDBC 4.3 driver over the exported API only (ADR 0012, `docs/JDBC.md`):
`jdbc:mimir:file:<directory>` with a `durability` setting, databases shared per directory,
`MimirDataSource`, autocommit and transactions with savepoints and isolation levels, statements,
prepared statements with batches and generated keys, streaming forward-only result sets, type
conversions, database metadata. For it the engine gained an exclusive lock on the data file,
`PreparedQuery.kind()`, `Session.prepare(sql, returning)`, `OffsetDateTime` parameters and the
catalog tables `information_schema.tables`/`columns` and `mimir_catalog.index_columns`.
Tests: `MimirDriverTest`, `StatementTest`, `TransactionTest`, `MetaDataTest`, `ConversionsTest`,
`14_catalog.test`.

## Milestone 6 as delivered

A crash at any instant loses no committed work and keeps no uncommitted work (ADR 0011): page
checksums (format 3); `wal.FileWal` with group commit; every page change journaled at the latch
with full page images after checkpoints (`wal.PageLog`); B+tree splits as atomic groups; undo
information logged with each change and compensation with each undo; `COMMIT`/`ABORT`/`CHECKPOINT`
records; `engine.Recovery`; fuzzy checkpoints; DDL undone like rows; `Mimir.open(Path,
DatabaseOptions)` with `Durability.SYNC` or `RELAXED`. Tests: `CrashRecoveryTest` (random work
against a model, with lost and torn page writes and a cut log; crashes in the middle of a
definition and of recovery), `FileWalTest`, `PageJournalTest`.

## Milestone 5 as delivered

Multi-versioning as in ADR 0002, refined by ADR 0010: versions with `xmin`/`xmax`/`cmin`/`cmax`
headers (`tx.TupleHeader`), snapshots (`tx.Snapshot`), `TxManager` (ids in progress, waits with
deadlock detection, vacuum horizon), physical undo instead of a commit log. Statements run
concurrently under a shared schema lock; READ COMMITTED and REPEATABLE READ; transaction blocks
with savepoints and PostgreSQL's failed state (`engine.EngineSession`); streaming query results
(ADR 0009); `VACUUM` and automatic vacuum with reuse of heap space (`exec.Vacuum`). Deviations
from PostgreSQL are listed in `SQL.md`. Tests: `11_versions.test`, `12_transactions.test`,
`13_vacuum.test` (scripts can switch between named sessions), `ConcurrencyTest`, `TxManagerTest`.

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

## Known gaps

All of them are in `docs/TODO.md`. Remove an item there in the commit that closes it.

## Open questions for the user

- SQL dialect details beyond the PostgreSQL subset in `SQL.md` (to be discussed).

# Roadmap

Read this first when resuming. Update it in the same commit as the work it describes.

## Milestones

- [x] **1. Build skeleton** — Maven modules on `be.imgn.parent:parent`, wrapper, JPMS modules, docs.
- [x] **2. Storage** — `PageStore` SPI + `FilePageStore`, buffer pool, slotted pages, heap file, B+tree.
- [x] **3. SQL front-end** — type descriptors, lexer, AST, parser. (The binder moved to milestone 4.)
- [ ] **4. Execution** — catalog, planner, operators, expressions, scalar kernels; SQL end to end, autocommit.
- [ ] **5. Transactions** — snapshots, isolation levels, row conflicts, savepoints, vacuum.
- [ ] **6. Durability** — WAL, group commit, checkpoints, crash recovery, persistent catalog.
- [ ] **7. JDBC** — connections, statements, prepared statements, result sets, metadata.
- [ ] **8. Performance pass** — benchmark harness, bytecode-compiled expressions, `VectorKernels`.

Later, deliberately deferred (abstractions are kept ready, see `ARCHITECTURE.md`):

- In-memory databases (`MemoryPageStore` + no-op `Wal`).
- Network server and remote `Session` for the JDBC driver.
- Window functions, recursive CTEs, views, triggers, procedures, JSON, arrays.

## Current milestone: 4. Execution

SQL runs end to end on a file database through the public API (`Mimir.open` → `Database` →
`Session.execute` → `Result`), autocommit, with one database-wide reader/writer lock.

Done: runtime values, casts, row codec, index key codec; persistent catalog (meta page + catalog
heap of `CREATE` statements); expression compiler; operators (seq scan, values, filter, project,
sort, limit, nested-loop and hash join of every kind, hash aggregate, distinct/intersect/except,
append); index scans for equality prefixes and ranges (`IndexChooser`); hash keys from the
equalities of a join condition (`JoinKeys`); one-pass planner; `INSERT`/`UPDATE`/`DELETE`/`TRUNCATE`
with defaults, identity, `NOT NULL`, `CHECK`, unique indexes, `RETURNING`, `ON CONFLICT DO NOTHING`;
scalar, `IN` and `EXISTS` subqueries, correlated or not (`Subqueries`); `CREATE/DROP TABLE/INDEX`;
`EXPLAIN` for queries; SQL script runner (`mimir/src/test/resources/sql/*.test`, format described in
`SqlScriptTest`).

Left in this milestone, in order:

1. `ON CONFLICT DO UPDATE`; CTE column lists; `INTERSECT/EXCEPT ALL`.
2. Streaming `Result` instead of materialising every row; prepared statements and the plan cache.
   A plan is single-use today: an uncorrelated subquery keeps its result for the life of its
   compiled expression, so a cached plan must reset those before each execution.
3. Scalar `Kernels` (see ADR 0005) once operators work on batches.

## Known gaps left behind on purpose

- Executor: rows are `Object[]` and results are fully materialised (ADR 0006); sorts, joins and
  aggregates are in-memory only.
- Subqueries: a correlated subquery is re-run for every outer row and never uses an index on the
  correlation (`IndexChooser` only takes constants); no decorrelation into joins. Subplans are not
  shown by `EXPLAIN`. No `ANY`/`ALL`/`SOME`, no row-valued `IN`.
- Transactions: `BEGIN`/`COMMIT`/`ROLLBACK`/`SAVEPOINT` parse but raise `0A000` until milestone 5;
  a failing multi-row statement leaves its earlier rows in place.
- Foreign keys are rejected (`0A000`). Identity counters are recomputed as `max(column)` after a
  reopen. DDL is not transactional; dropped tables and indexes do not free their pages.
- Text ordering is by code point (PostgreSQL `C` collation); no other collations.

- Parser: no `CREATE/DROP SCHEMA`, `CREATE/DROP SEQUENCE`, `ALTER TABLE`, `JOIN ... USING`,
  `NATURAL JOIN`, `IS [NOT] TRUE/FALSE/DISTINCT FROM`, row constructors, `E''` strings, dollar
  quoting, three-part names, window functions. Add each with its executor support.

- Storage: page checksums reserved but not computed; no free-space map; B+tree nodes never merge;
  dropped objects do not return their pages. To do with vacuum (milestone 5) or later.
- Storage: nothing is logged yet; a crash can corrupt a file until milestone 6.
- The MVCC tuple header was moved from milestone 2 to milestone 5: the heap stores opaque bytes.
- `BufferPool` does I/O while holding a page-table stripe lock; revisit in milestone 8.

## Open questions for the user

- SQL dialect details beyond the PostgreSQL subset in `SQL.md` (to be discussed).

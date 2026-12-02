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

Not started. Goal: SQL end to end on a file database, autocommit, single session first.

1. `.type`: runtime value representation, row codec (binary tuple format), comparison and
   byte-comparable key encoding for indexes, casts.
2. `.catalog`: table/column/index descriptors; meta page (page 0) and system tables so the catalog
   persists; in-memory cache.
3. `.sql.bind`: resolve names against the catalog, type-check and coerce, produce a bound plan.
4. `.plan` + `.exec`: sequential scan, filter, project, sort, limit, nested-loop and hash join,
   aggregate; index scan selection for equality/range on indexed columns; expression evaluation.
5. DML: insert (defaults, identity, constraint checks, index maintenance), update, delete.
6. Public API: `Mimir.open`, `Database`, `Session`, `PreparedQuery`, `Cursor`.
7. SQL script test runner (`src/test/resources/sql/*.test`), one script per feature.

## Known gaps left behind on purpose

- Parser: no `CREATE/DROP SCHEMA`, `CREATE/DROP SEQUENCE`, `ALTER TABLE`, `JOIN ... USING`,
  `NATURAL JOIN`, `IS [NOT] TRUE/FALSE/DISTINCT FROM`, row constructors, `E''` strings, dollar
  quoting, three-part names, window functions. Add each with its executor support.

- Storage: no meta page yet (page 0 is simply the first allocation); defined with the catalog.
- Storage: page checksums reserved but not computed; no free-space map; B+tree nodes never merge;
  dropped objects do not return their pages. To do with vacuum (milestone 5) or later.
- Storage: nothing is logged yet; a crash can corrupt a file until milestone 6.
- The MVCC tuple header was moved from milestone 2 to milestone 5: the heap stores opaque bytes.
- `BufferPool` does I/O while holding a page-table stripe lock; revisit in milestone 8.

## Open questions for the user

- SQL dialect details beyond the PostgreSQL subset in `SQL.md` (to be discussed).

# Roadmap

Read this first when resuming. Update it in the same commit as the work it describes.

## Milestones

- [x] **1. Build skeleton** — Maven modules on `be.imgn.parent:parent`, wrapper, JPMS modules, docs.
- [x] **2. Storage** — `PageStore` SPI + `FilePageStore`, buffer pool, slotted pages, heap file, B+tree.
- [ ] **3. SQL front-end** — lexer, parser, AST, types, binder.
- [ ] **4. Execution** — catalog, planner, operators, expressions, scalar kernels; SQL end to end, autocommit.
- [ ] **5. Transactions** — snapshots, isolation levels, row conflicts, savepoints, vacuum.
- [ ] **6. Durability** — WAL, group commit, checkpoints, crash recovery, persistent catalog.
- [ ] **7. JDBC** — connections, statements, prepared statements, result sets, metadata.
- [ ] **8. Performance pass** — benchmark harness, bytecode-compiled expressions, `VectorKernels`.

Later, deliberately deferred (abstractions are kept ready, see `ARCHITECTURE.md`):

- In-memory databases (`MemoryPageStore` + no-op `Wal`).
- Network server and remote `Session` for the JDBC driver.
- Window functions, recursive CTEs, views, triggers, procedures, JSON, arrays.

## Current milestone: 3. SQL front-end

Not started. Planned order:

1. `.type`: SQL type descriptors and value representation.
2. `.sql.parse`: lexer (offset-based, perfect-hash keywords), AST records, statement parser,
   Pratt expression parser; error positions; tests per statement kind from `SQL.md`.
3. `.sql.bind`: comes with the catalog in milestone 4 if it cannot be tested alone.

## Known gaps left behind on purpose

- Storage: no meta page yet (page 0 is simply the first allocation); defined with the catalog.
- Storage: page checksums reserved but not computed; no free-space map; B+tree nodes never merge;
  dropped objects do not return their pages. To do with vacuum (milestone 5) or later.
- Storage: nothing is logged yet; a crash can corrupt a file until milestone 6.
- The MVCC tuple header was moved from milestone 2 to milestone 5: the heap stores opaque bytes.
- `BufferPool` does I/O while holding a page-table stripe lock; revisit in milestone 8.

## Open questions for the user

- SQL dialect details beyond the PostgreSQL subset in `SQL.md` (to be discussed).

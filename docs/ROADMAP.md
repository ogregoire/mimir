# Roadmap

Read this first when resuming. Update it in the same commit as the work it describes.

## Milestones

- [x] **1. Build skeleton** — Maven modules on `be.imgn.parent:parent`, wrapper, JPMS modules, docs.
- [ ] **2. Storage** — `PageStore` SPI + `FilePageStore`, buffer pool, slotted heap pages, B+tree, MVCC tuple header.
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

## Current milestone: 2. Storage

Not started. Planned order:

1. `PageStore` SPI (page size, allocate, read, write, sync) and `FilePageStore`.
2. Buffer pool over off-heap `MemorySegment` frames: pin/unpin, clock eviction, per-frame latches, dirty tracking.
3. Slotted heap page with the MVCC tuple header (`xmin`, `xmax`, flags); heap file with free-space tracking.
4. B+tree index (insert, point lookup, range scan, delete) with byte-comparable keys.
5. Document page layouts and format version in `ARCHITECTURE.md`.

## Open questions for the user

- SQL dialect details beyond the PostgreSQL subset in `SQL.md` (to be discussed).

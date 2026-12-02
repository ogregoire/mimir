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

Goal: SQL end to end on a file database, autocommit, single session first.

Done:

- `DataType`/`TypeKind` moved to the public package `be.imgn.mimir` (result metadata needs them).
- `.type.Values` (runtime representation), `.type.Casts` (conversions + type constraints),
  `.type.RowCodec` (binary row format with room for a tuple header).

Next, in this order (design already decided, see below):

1. `.type.KeyCodec`: byte-comparable index keys. Per column: marker byte (`0x01` value, `0xFF`
   null so nulls sort last), integers as 8-byte big-endian with the sign bit flipped, doubles as
   transformed IEEE bits, text as UTF-8 with `0x00` → `0x00 0xFF` and terminator `0x00 0x00`,
   boolean 1 byte; `DESC` columns invert their bytes. `NUMERIC` keys: not indexable at first (`0A000`).
   Every index entry is `key ++ tid` (8-byte big-endian) so that several versions of a key can
   coexist; uniqueness is checked by a prefix scan plus visibility.
2. `.catalog`: `Table`, `Column`, `Index` descriptors and `Catalog`. Persistence in the style of
   `sqlite_master`: page 0 is a meta page (magic, format version, head page of the catalog heap);
   the catalog heap stores one row per object `(kind, name, table, root page, sql)`, and opening
   a database re-parses the stored `CREATE` statements. Identity counters are recomputed on first
   use as `max(column) + 1` until the WAL exists.
3. `.exec`: `Eval` (`Object eval(Object[] row, Object[] params)`), expression compiler from the AST
   with static types (`UNKNOWN` literals/parameters coerced to the other operand), three-valued
   logic, operators `SeqScan`, `IndexScan`, `Filter`, `Project`, `Sort`, `Limit`, `Values`, then
   joins, aggregates, `DISTINCT`, set operations. The binder and planner are one pass for now
   (`Planner`: AST + catalog → operator tree); split them when the optimiser grows.
4. DML with defaults, identity, `NOT NULL`/`CHECK`/unique enforcement and index maintenance.
5. Public API: `Mimir.open(Path)`, `Database`, `Session.execute(sql, params...)`, `Result`.
6. SQL script test runner (`src/test/resources/sql/*.test`), one script per feature.

Rows are `Object[]` in this milestone. That is a deliberate first step, not the end state: the
performance pass (milestone 8) evaluates expressions over binary tuples and removes per-row
allocation. Record it as an ADR when the executor lands.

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

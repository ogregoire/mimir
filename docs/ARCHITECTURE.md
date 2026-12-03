# Architecture

Mimir is an embedded, OLTP-oriented, row-store SQL engine. This document describes the intended
structure; sections are marked *(planned)* until the code exists. Keep it in step with the code.

## Modules

- `mimir` (`module be.imgn.mimir`) — the engine. Exports only `be.imgn.mimir`. No `java.sql`.
- `mimir-jdbc` (`module be.imgn.mimir.jdbc`) — the JDBC driver, written against `be.imgn.mimir` only.
- `mimir-benchmarks` (`module be.imgn.mimir.benchmarks`) — benchmarks run by hand (`docs/BENCHMARKS.md`),
  written against `be.imgn.mimir` and the driver only; sources in `src/benchmarks/java`.

## Layers of `mimir` *(planned unless noted)*

| Package | Responsibility |
|---|---|
| `be.imgn.mimir` | Public API (exists): `Mimir.open(Path)` → `Database` → `Session.execute(sql, params…)` → `Result`; `DataType`/`TypeKind` for metadata; `MimirException` + `SqlState`. `Session.prepare(sql)` → `PreparedQuery` for repeated execution; `Mimir.open(Path, DatabaseOptions)` with `Durability.SYNC` (default) or `RELAXED`. `PreparedQuery.kind()` (`StatementKind`) and `Session.prepare(sql, returning)` serve drivers. |
| `.engine` | Embedded implementation of the API (exists): `Engine`, `EngineSession` (with the per-session plan cache, ADR 0007), `StreamingResult` (queries, ADR 0009), `MaterializedResult` (everything else). |
| `.sql.ast` | AST: sealed interfaces of records (exists). |
| `.sql.parse` | Hand-written lexer and recursive-descent/Pratt parser, table-driven (exists). Entry point `SqlParser`. |
| `.exec` | Exists: `ExprCompiler` (typed closures), `Planner` (binding + planning in one pass), `Operators`, `Aggregates`, `Functions`, `Modifier` (DML), `TableWriter` (rows + index maintenance), `Executor` (statement dispatch), `Prepared` (a statement with its cached plan), `Vacuum`, `Subqueries`, `JoinKeys`, `IndexChooser`, `ConflictHandler`. |
| `.sql.bind`, `.plan` | Planned split of `Planner` into binder and rule-based optimiser. |
| `.exec.kernel` | `Kernels` batch primitives: `ScalarKernels` and `VectorKernels`. |
| `.type` | Exists: `Values` (runtime representation), `Casts`, `RowCodec` (stored rows), `KeyCodec` (byte-comparable index keys). |
| `.catalog` | Exists: `Catalog`, `Table`, `Column`, `Index`; persisted as the `CREATE` statements of each object; `Alteration` computes what `ALTER TABLE` makes of a definition (ADR 0015). Schemas and sequences are planned. |
| `.tx` | Exists: `TxManager` (transactions in progress, snapshots, waits, vacuum horizon), `Transaction` (undo log, savepoints), `Snapshot` (visibility), `TupleHeader`, `Versions` (creating and deleting row versions), `Undo` and its kinds, `UndoNote` (what the log says about them), `TxLog`. |
| `.storage` | `PageStore` SPI, buffer pool, slotted pages, heap file with an in-memory list of pages to refill, B+tree (exist). |
| `.wal` | Exists: `Wal` SPI, `FileWal` (segments, CRC-framed records, group commit), `PageLog` (page change records, redo, write barrier). Recovery and checkpoints live in `.engine` (`Recovery`, `Engine.checkpoint`) because they also need `.tx`. |

Dependencies point downwards only: `engine` → `exec` → `catalog` → `sql`, `type`, `storage`; `tx` and `wal` will sit between `exec` and `storage`.

## Extension points

| SPI | Now | Later |
|---|---|---|
| `Session` (public) | embedded engine session | remote session speaking to a Mimir server |
| `PageStore` | `FilePageStore` (`FileChannel`) | `MemoryPageStore` (off-heap `MemorySegment`) |
| `Wal` | `FileWal` | no-op WAL for in-memory databases |
| `PageJournal`, `WriteBarrier` | `wal.PageLog` | nothing, for in-memory databases |
| `TxLog` | `engine.LogRecords` | `TxLog.NONE` |
| `Kernels` | `ScalarKernels`, `VectorKernels` | single implementation once the Vector API is final |

`Kernels` is selected once at startup: `VectorKernels` if module `jdk.incubator.vector` is resolved
(JVM started with `--add-modules jdk.incubator.vector`), otherwise `ScalarKernels`. The system
property `mimir.kernels=scalar|vector|auto` overrides the choice.

The JDBC driver (`mimir-jdbc`, package `be.imgn.mimir.jdbc`) is a client of the public API only
(ADR 0012, `docs/JDBC.md`). JDBC URL scheme: `jdbc:mimir:file:<path>` (now); `jdbc:mimir:mem:<name>` and
`jdbc:mimir://host:port/db` are reserved.

## Performance principles

- Pages live off-heap and are accessed through the FFM API (`MemorySegment`).
- No per-row object allocation in scans; operators reuse row buffers.
- Expressions are specialised for primitives; later compiled to bytecode with `java.lang.classfile`.
- A statement is parsed and planned once; the plan cache serves repeats.
- Commits are grouped into one `fsync` (group commit).
- B+tree descents are optimistic, latching only where they modify.
- No reflection, no dependencies.

## On-disk formats

Format version: **3 (unreleased, may still change without migration)**. All integers are
little-endian (`storage.Mem`). Pages are 8192 bytes (`PageStore.PAGE_SIZE`).

### Page (`storage.Page`) — implemented

| Offset | Size | Field |
|---|---|---|
| 0 | 8 | LSN of the last change |
| 8 | 4 | checksum: CRC32C of the page without this field, set when the page is written and checked when it is read (`XX001`); a page of zeros is valid |
| 12 | 1 | type: 1 heap, 2 B+tree leaf, 3 B+tree inner |
| 13 | 1 | B+tree level (0 = leaf) |
| 14 | 2 | slot count |
| 16 | 2 | upper: start of item data |
| 18 | 2 | garbage: bytes reclaimable by compaction |
| 20 | 2 | number of free slots |
| 22 | 2 | reserved |
| 24 | 8 | link: next heap page / right sibling leaf, -1 if none |
| 32 | 8 | aux: heap head → tail page; inner node → leftmost child |
| 40 | 4×n | slot directory: item offset (2), item length (2); offset 0 = free slot |
| … | | free space |
| upper | | item data, growing downwards |

Largest item: 8148 bytes. Larger rows are rejected (`54000`) until out-of-line storage exists.

### Heap file (`storage.HeapFile`) — implemented

A chain of heap pages linked by `link`. The head page identifies the file and its `aux` holds
the tail, where inserts go. A tuple id (`storage.Tid`) is `pageId << 16 | slot`; slots are stable.
Freed slots are reused by later inserts into the same page. Vacuum notes
the pages it freed space in (in memory only), and inserts try those before the tail.

### B+tree (`storage.BTree`, `storage.Node`) — implemented

Unique keys compared as unsigned bytes, at most 2000 bytes, mapped to a `long`. Slots are sorted
by key. A cell is `key bytes | 8-byte value` (leaf) or `key bytes | 8-byte child page id` (inner);
an inner cell's child holds keys ≥ the cell key, and `aux` is the child for keys below the first
cell. Leaves are chained through `link`. The root page never moves: when it splits, its content
moves to a new page and the root becomes their parent. A rightmost leaf splits at its end so
ascending inserts fill pages completely. Empty nodes are not merged or freed yet.

### Meta page and catalog (`catalog.Catalog`) — implemented

Page 0 is the meta page (type 4). After the page header: magic `MIMIRDB\x01` (8 bytes), format
version (4 bytes, padded to 8), head page of the catalog heap (8 bytes), and the transaction id to
start from when the database is next opened (8 bytes; raised ahead of use, 4096 ids at a time). The catalog heap holds one
row per object, encoded with `RowCodec` as `(kind TEXT, name TEXT, root BIGINT, sql TEXT)`: kind is
`table` or `index`, root is the heap head or B+tree root, and sql is the `CREATE` statement, parsed
again when the database is opened. Indexes implied by `PRIMARY KEY`/`UNIQUE` are stored as
generated `CREATE UNIQUE INDEX` rows named `<table>_pkey` and `<table>_<columns>_key`.

### Row (`type.RowCodec`) — implemented

Null bitmap (one bit per column, set = null), then the non-null fields in column order:
`BOOLEAN` 1 byte; `SMALLINT` 2; `INTEGER` 4; `BIGINT` 8; `REAL` 4; `DOUBLE` 8; `DATE` 4 (epoch day);
`TIME` 8 (nanosecond of day); `TIMESTAMP`/`TIMESTAMPTZ` 8 (microseconds since the epoch, UTC);
`UUID` 16; `TEXT`/`BYTEA` 4-byte length + bytes; `NUMERIC` 4-byte scale + 4-byte length + unscaled
two's-complement bytes. Table rows are stored behind a tuple header; catalog rows have none.

### Tuple header (`tx.TupleHeader`) — implemented

| Offset | Size | Field |
|---|---|---|
| 0 | 8 | `xmin`: the transaction that created the version |
| 8 | 8 | `xmax`: the transaction that deleted or replaced it, 0 if none |
| 16 | 4 | `cmin`: the command of `xmin` that created it |
| 20 | 4 | `cmax`: the command of `xmax` that deleted it |

An update marks the old version and stores a new one under a new tuple id, with a new entry in
every index. No commit log exists: a transaction that rolls back removes its versions and clears
its marks, so an id that is not in progress — every id found after a reopen — is committed.

### Index entry (`type.KeyCodec`) — implemented

Key = for each indexed column a marker byte (`0x01` value, `0xFF` null: nulls sort last) and the
value: integers, dates and times as 8 big-endian bytes with the sign bit flipped; floating point
as transformed IEEE bits; `NUMERIC` as sign byte (`0x40` negative, `0x80` zero, `0xC0` positive),
8-byte exponent and ASCII digits ending in `0x00`, inverted when negative; text and bytes with
`0x00` → `0x00 0xFF` and terminator `0x00 0x00`; `UUID` as two sign-flipped longs. A `DESC` column
has its bytes inverted. The stored B+tree key is that key followed by the 8-byte big-endian tuple
id, and the value is the tuple id, so equal keys can coexist; uniqueness is checked by a prefix seek.

### Log (`wal.FileWal`) — implemented

Directory `wal/`, segment files `<12-digit number>.wal` of 16 MB, numbered from 1. An LSN is
`segment number × segment size + offset`; it only grows and 0 is never valid. A record is its
payload length (4 bytes, big-endian), the CRC32C of the payload (4 bytes) and the payload. A record
never crosses a segment: the unused rest of a segment is zeros. The log ends at the first record
whose length or checksum is wrong; on open, everything after that point is cut off.

### Log records — implemented

The first payload byte is the record type.

| Type | Content |
|---|---|
| 1 `PAGES` (`wal.PageLog`) | page count (2); per page: id (8), flag (1), then the whole page (8192 bytes) if the flag is 1, else range count (2) and per range offset (2), length (2), bytes; then note length (4) and note |
| 2 `COMMIT`, 3 `ABORT` (`engine.LogRecords`) | transaction id (8) |
| 4 `CHECKPOINT` | redo position (8), analysis position (8) |

A note (`tx.UndoNote`) is a kind (1: forward, 2: compensation), the transaction id (8) and, for a
forward note, the undo: a kind byte (1 remove tuple, 2 clear `xmax`, 3 remove index entry,
4 restore tuple), the head page of the heap or root page of the index (8), then the tuple id (8)
or the key or tuple bytes.

### Not yet defined


## Durability — implemented

- Commit: `Transaction.commit` → `TxLog.committed` appends `COMMIT` and, by the database's
  `Durability`, waits for the log to be forced (`SYNC`), written (`RELAXED`) or not at all
  (`ASYNC`) → the transaction ends.
- The log is flushed by one thread at a time, outside the lock, taking everything appended so
  far (`FileWal.flush`). The others wait on a condition, wake together when it is done, and
  those it did not cover go on, one of them flushing for all: that is the group commit.
- Under `ASYNC` a daemon thread per database (`engine.LogWriter`, the engine's only background
  thread) writes and forces the log about every 100 ms; `close` stops it and writes the rest.
  Whatever the level, a dirty page is written only after the log is forced up to its LSN.
- Checkpoint (`Engine.checkpoint`): note the redo position, flush every dirty page (the flush
  waits for evictions in flight, each write forces the log first), sync the store, force a
  `CHECKPOINT` record, drop older segments. Every 64 MB of log, on close, after recovery.
- Recovery (`engine.Recovery`, at open, before the catalog is read): redo page records from the
  redo position; collect notes from the analysis position; undo the transactions without
  `COMMIT`/`ABORT`, logging compensation; checkpoint. See ADR 0011.

## Concurrency above the storage layer — implemented

- Every statement reads through a `Snapshot`; readers take no row locks and never wait for writers.
- Statements hold the schema lock (`Engine`, a `StampedLock`) shared; `CREATE`/`DROP` take it
  exclusively, in short attempts so that waiting for it never queues other statements, and give
  up with `55P03` after 10 seconds.
- A statement is stopped only by its own look at its `tx.Watch` (deadline, lock timeout, cancel
  request): between 10 ms slices of a wait for a transaction or for the schema lock, and every
  1024 rows in the loops over rows (`ExecContext.check`). No thread is ever interrupted: an
  interrupt would close the `FileChannel`s the thread is using. Commit, rollback, undo,
  recovery, checkpoints and the automatic vacuum never look at a watch.
- A writer claims a row version by setting `xmax` under the page latch. If another transaction in
  progress holds it, the writer waits for that transaction to end (`TxManager.awaitEnd`, which
  refuses to close a cycle: `40P01`). If the other transaction committed, a READ COMMITTED
  statement is undone and run again with a new snapshot (`tx.WriteConflict`, at most 1000 times).
- A transaction block (`EngineSession`) runs each statement inside an undo mark, so a failing or
  restarted statement is undone alone. From its first write to its end the block keeps the schema
  lock shared. Closing a session or the database rolls open blocks back.
- `Vacuum` reads the horizon (`TxManager.horizon`: below it every transaction had ended for every
  snapshot in use), then removes each version whose `xmax` is below it: index entries first, then
  the tuple. One vacuum per table at a time; it runs under the shared schema lock, alongside
  readers and writers. Because a freed slot may be refilled, an index scan checks that the row it
  fetched has the key of the entry it followed.
- Checking the unique keys of a new row and storing it happen under the table's key lock
  (`Table.keyLock`), released before waiting for a transaction whose end decides a key.

## Concurrency in the storage layer — implemented

- `BufferPool`: lock-striped page table, clock eviction with second chance. A page is pinned while
  used; pin count -1 marks a frame being evicted. A dirty victim is written before it is unmapped.
- Each `Frame` has a `StampedLock` latch. Pinning does not protect content; latches do.
- Page changes are journaled at the latch (`storage.PageJournal`, implemented by `wal.PageLog`):
  taking a frame's exclusive latch keeps a copy of the page, and releasing it after `markDirty`
  logs the byte ranges that differ — the whole page for its first change since the redo position
  — and stores the record's LSN in the page, all before the latch is released. The order of the
  records of a page is therefore the order of its changes. A page is only written after the log
  is forced up to its LSN (`WriteBarrier`).
- An operation that changes several pages which must not be replayed separately collects them in
  a `storage.ChangeGroup`: they stay latched until one record with all their changes is logged, or
  get their old content back if the operation fails. B+tree splits do; extending a heap does not
  need to (`HeapFile.open` follows the chain past a stale tail pointer).
- `BTree`: latch coupling from the root, shared on inner nodes. An insert into a full leaf restarts
  with exclusive latches top-down, releasing ancestors once a node has room for one more maximal cell.
- `HeapCursor` / `BTreeCursor` copy one page under a shared latch and iterate the private copy, so
  scans hold no latch or pin between calls.
- Latch order: parent before child; left leaf before right sibling; never two heap pages at once.
- A buffer pool must have more frames than the deepest latch chain of all concurrent operations
  (tree height + 2 per thread); otherwise `53000` is raised.

## Invariants

Implemented:

- A version is visible to a snapshot if the snapshot counts `xmin` as committed — it had ended when
  the snapshot was taken — and not `xmax`; for the snapshot's own transaction, if an earlier command
  created it and no earlier command deleted it (`Snapshot.sees`).
- A transaction id that is not in progress is committed. A transaction that rolls back removes
  its versions and clears its marks before it ends (ADR 0010).
- Table rows are read only through a `Snapshot`, except by code that must see every stored
  version: building an index, seeding an identity counter, vacuum.
- A version whose `xmax` is below the vacuum horizon is never touched again by a writer and is
  seen by no snapshot; only then may it be removed.
- The pages of dropped tables and indexes are never reused: open results and undo logs may still
  refer to them (ADR 0009).
- A table's stored definition and `Table.definition()` describe the same table; an alteration
  replaces the `Table` object and its catalog rows, never the object's columns. Rows are never
  re-laid out in place: a change of the stored columns writes them to a new heap with their
  version headers (`exec.TableCopy`, ADR 0015).
- Foreign keys are resolved from the definitions for each generation of the catalog
  (`Catalog.foreignKeys`, `Catalog.referencing`); nothing holds on to a resolved key.
- A search of keys among all versions (`exec.KeySearch`) reads the index from a copy and the
  versions afterwards. If it passed over anything, its "none" counts only if no writing
  transaction ended while it ran (`TxManager.endings`); otherwise it searches again. Without
  that, a row rewritten by a transaction that commits in between would be missed.
- An index scan given its bound copies only the entries it can use when it ends within eight of
  them, else a leaf (`BTree.seek(from, stop)`); either way it reads a private copy.
- Unique and foreign keys are judged on every stored version, not on a snapshot, after the
  write they judge, waiting for the transactions in progress that created or deleted a version
  with the key (`exec.KeySearch`, ADR 0014). Every write of a row is reported to the
  statement's `exec.Referential`, including those a referential action makes.

- A page is changed only under its frame's exclusive latch, followed by `markDirty`; that is what
  gets the change into the log (`PageJournalTest` checks it for the heap and the B+tree).
- WAL before data: a page is written only after the log is forced up to its LSN.
- A change that a rollback must undo is logged with its undo in one record; the change that
  undoes it is logged with a compensation note.
- A transaction is committed when its `COMMIT` record is in the log — forced under `SYNC`.
  After recovery no change of a transaction without one remains.

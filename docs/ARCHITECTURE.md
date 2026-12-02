# Architecture

Mimir is an embedded, OLTP-oriented, row-store SQL engine. This document describes the intended
structure; sections are marked *(planned)* until the code exists. Keep it in step with the code.

## Modules

- `mimir` (`module be.imgn.mimir`) — the engine. Exports only `be.imgn.mimir`. No `java.sql`.
- `mimir-jdbc` (`module be.imgn.mimir.jdbc`) — the JDBC driver, written against `be.imgn.mimir` only.

## Layers of `mimir` *(planned unless noted)*

| Package | Responsibility |
|---|---|
| `be.imgn.mimir` | Public API: `Mimir.open(config)` → `Database` → `Session` → `PreparedQuery` → `Cursor`; `MimirException` + `SqlState` (exist). |
| `.sql.ast` | AST: sealed interfaces of records (exists). |
| `.sql.parse` | Hand-written lexer and recursive-descent/Pratt parser, table-driven (exists). Entry point `SqlParser`. |
| `.sql.bind` | Name resolution, type checking, coercion → logical plan. |
| `.plan` | Rule-based optimiser → physical plan; plan cache keyed by SQL text. |
| `.exec` | Pull-based operators over reusable row buffers; compiled expressions. |
| `.exec.kernel` | `Kernels` batch primitives: `ScalarKernels` and `VectorKernels`. |
| `.type` | SQL types (`DataType`, `TypeKind` exist) and the binary row codec. |
| `.catalog` | Schemas, tables, columns, indexes, sequences, stored in system tables. |
| `.tx` | MVCC (PostgreSQL-style `xmin`/`xmax`), snapshots, isolation, vacuum. |
| `.storage` | `PageStore` SPI, buffer pool, slotted pages, heap file, B+tree (exist); free-space map (planned). |
| `.wal` | `Wal` SPI, redo log, group commit, checkpoints, recovery. |

Dependencies point downwards only: `sql` → `plan` → `exec` → `catalog`/`tx` → `storage`/`wal`.

## Extension points

| SPI | Now | Later |
|---|---|---|
| `Session` (public) | embedded engine session | remote session speaking to a Mimir server |
| `PageStore` | `FilePageStore` (`FileChannel`) | `MemoryPageStore` (off-heap `MemorySegment`) |
| `Wal` | `FileWal` | no-op WAL for in-memory databases |
| `Kernels` | `ScalarKernels`, `VectorKernels` | single implementation once the Vector API is final |

`Kernels` is selected once at startup: `VectorKernels` if module `jdk.incubator.vector` is resolved
(JVM started with `--add-modules jdk.incubator.vector`), otherwise `ScalarKernels`. The system
property `mimir.kernels=scalar|vector|auto` overrides the choice.

JDBC URL scheme: `jdbc:mimir:file:<path>` (now); `jdbc:mimir:mem:<name>` and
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

Format version: **1 (unreleased, may still change without migration)**. All integers are
little-endian (`storage.Mem`). Pages are 8192 bytes (`PageStore.PAGE_SIZE`).

### Page (`storage.Page`) — implemented

| Offset | Size | Field |
|---|---|---|
| 0 | 8 | LSN of the last change |
| 8 | 4 | checksum (reserved, not computed yet) |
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
Freed slots are reused by later inserts into the same page; pages before the tail are not yet
revisited for free space (needs a free-space map, planned with vacuum).

### B+tree (`storage.BTree`, `storage.Node`) — implemented

Unique keys compared as unsigned bytes, at most 2000 bytes, mapped to a `long`. Slots are sorted
by key. A cell is `key bytes | 8-byte value` (leaf) or `key bytes | 8-byte child page id` (inner);
an inner cell's child holds keys ≥ the cell key, and `aux` is the child for keys below the first
cell. Leaves are chained through `link`. The root page never moves: when it splits, its content
moves to a new page and the root becomes their parent. A rightmost leaf splits at its end so
ascending inserts fill pages completely. Empty nodes are not merged or freed yet.

### Not yet defined

- Meta page (magic, format version, catalog roots) — with the catalog.
- Tuple header (`xmin`, `xmax`, flags, null bitmap) — with transactions.
- WAL record format — with durability.

## Concurrency in the storage layer — implemented

- `BufferPool`: lock-striped page table, clock eviction with second chance. A page is pinned while
  used; pin count -1 marks a frame being evicted. A dirty victim is written before it is unmapped.
- Each `Frame` has a `StampedLock` latch. Pinning does not protect content; latches do.
- `BTree`: latch coupling from the root, shared on inner nodes. An insert into a full leaf restarts
  with exclusive latches top-down, releasing ancestors once a node has room for one more maximal cell.
- `HeapCursor` / `BTreeCursor` copy one page under a shared latch and iterate the private copy, so
  scans hold no latch or pin between calls.
- Latch order: parent before child; left leaf before right sibling; never two heap pages at once.
- A buffer pool must have more frames than the deepest latch chain of all concurrent operations
  (tree height + 2 per thread); otherwise `53000` is raised.

## Invariants *(planned, to be made precise with the code)*

- WAL before data: a dirty page is written only after the log covering its LSN is durable.
- A tuple is visible to a snapshot if `xmin` committed before the snapshot and `xmax` did not.

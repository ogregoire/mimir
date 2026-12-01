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
| `.sql.parse` | Hand-written lexer and recursive-descent/Pratt parser → AST (sealed interfaces of records). |
| `.sql.bind` | Name resolution, type checking, coercion → logical plan. |
| `.plan` | Rule-based optimiser → physical plan; plan cache keyed by SQL text. |
| `.exec` | Pull-based operators over reusable row buffers; compiled expressions. |
| `.exec.kernel` | `Kernels` batch primitives: `ScalarKernels` and `VectorKernels`. |
| `.type` | SQL types and the binary row codec. |
| `.catalog` | Schemas, tables, columns, indexes, sequences, stored in system tables. |
| `.tx` | MVCC (PostgreSQL-style `xmin`/`xmax`), snapshots, isolation, vacuum. |
| `.storage` | `PageStore` SPI, buffer pool, heap pages, B+tree, free-space map. |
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

## On-disk formats *(planned)*

Format version: none yet. Every format below gets a version number and is documented here when implemented.

- Page layout (header, slot directory, tuples).
- Tuple header (`xmin`, `xmax`, flags, null bitmap).
- B+tree node layout.
- WAL record format.

## Invariants *(planned, to be made precise with the code)*

- WAL before data: a dirty page is written only after the log covering its LSN is durable.
- Latch ordering: parent before child, lower page id before higher within a level.
- A tuple is visible to a snapshot if `xmin` committed before the snapshot and `xmax` did not.

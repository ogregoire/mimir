# 7. Plans are cached per session, keyed by SQL text

Status: accepted (2026-12-02)

## Decision

Each session keeps its 256 most recently used statements by SQL text (`EngineSession`), and
`Session.prepare` hands out the same cached object (`exec.Prepared`). A cached query keeps its
operator tree; it is planned again when `Catalog.generation()` has moved, which every
`CREATE`/`DROP` of a table or index does. Other statements only save their parsing for now.

## Why

An operator tree holds the state of its execution (cursors, hash tables, subquery results), so
it serves one execution at a time. A session is single-threaded by contract, which makes its
cache safe without locks or plan cloning. A database-wide cache would share parsing across
sessions but needs plans split into an immutable template and per-execution state; that split
belongs with the binary-tuple executor of milestone 8, and the per-session cache can then sit in
front of it unchanged.

Invalidation by one catalog-wide counter replans more than strictly needed after DDL. DDL is
rare in OLTP and replanning is cheap, so tracking dependencies per plan is not worth it yet.

## Consequences

- Operators have `close()`, which drops what an execution held; a cached plan keeps no rows.
- State kept across rows of one execution (uncorrelated subquery results) registers a reset with
  `ExprCompiler.Params` and is dropped after each execution.
- `INSERT`/`UPDATE`/`DELETE` are compiled at every execution. Splitting `Modifier` into a
  compile step and a run step is left for the performance milestone.

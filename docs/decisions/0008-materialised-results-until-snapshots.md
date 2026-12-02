# 8. Results stay materialised until snapshots exist

Status: accepted (2026-12-02), to be revisited in milestone 5

## Decision

`Result` keeps holding every row of a query, computed before `execute` returns. Streaming rows
on demand moves from milestone 4 to milestone 5.

## Why

Until milestone 5 the only isolation is the database-wide reader/writer lock. A result that
produced rows lazily would have to keep the read lock until it is closed: a session that
writes while one of its own results is open would block itself, and a result nobody closes
would block every writer for good. With snapshots a reader needs no lock, an open result only
pins its snapshot, and streaming becomes safe. The `Result` interface is already a cursor
(`next`/`get`/`close`), so the change will not be visible to clients.

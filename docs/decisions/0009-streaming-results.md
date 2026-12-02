# 9. Query results stream through a pinned snapshot

Status: accepted (2026-12-02), supersedes ADR 0008

## Decision

The `Result` of a query computes rows as the client asks for them (`engine.StreamingResult` over
an `exec.Prepared.Cursor`). It reads through the snapshot of its statement and keeps that snapshot
pinned in `TxManager` until it is closed or exhausted, also after its transaction has committed.
Results of `INSERT`/`UPDATE`/`DELETE` (with or without `RETURNING`) and of `EXPLAIN` stay
materialised.

## Why

Snapshots removed the reason for ADR 0008: a reader holds no lock, so an open result blocks
nobody. It only holds back vacuum, like any old snapshot.

## Consequences

- An error in a row surfaces from `Result.next()`, not from `execute`. In a transaction block it
  makes the block fail like an error in a statement.
- A rollback — of the transaction, or to a savepoint — closes the open results of its session;
  reading on raises `24000`. Their page copies could still show rows the rollback has removed.
  A commit leaves results open.
- A statement that is executed again while its earlier result is still open gets a second plan;
  the plan cache keeps whichever instance is given back first (ADR 0007).
- A result holds the schema lock only while its statement starts. This is safe as long as the
  pages of dropped tables and indexes are never reused; whoever adds that reuse must first make
  open results fail or hold on to their objects.
- A result that is never closed nor read to its end pins its snapshot for good, which keeps
  vacuum from removing versions deleted since. Closing its session releases it.

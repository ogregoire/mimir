# 14. Foreign keys are checked after the write, against every stored version

Status: accepted (2026-12-02)

## Context

A foreign key has two sides that race: a transaction storing a referencing row while another
removes the referenced row must not both succeed. PostgreSQL closes the race with shared row
locks on the referenced row. Mimir has no shared row locks: a row is locked only by being
deleted or replaced (ADR 0010), and the only wait is for a transaction to end.

## Decisions

1. **Write first, then check, on both sides.** The referencing side stores its row and then
   looks for the referenced key; the referenced side marks its row deleted and then looks for
   referencing rows. Page latches order the writes, so of two racing transactions at least the
   one that checks second sees what the other wrote.
2. **A check reads every stored version**, not a snapshot (`exec.KeySearch`, shared with the
   unique check). A row exists for a writer if a committed transaction or the writer created it
   and nobody deleted it. A version that a transaction in progress created or deleted decides
   nothing: the check waits for that transaction to end and looks again. Rollback removes
   versions before the transaction ends, so nothing aborted is ever counted. Mutual waits are
   deadlocks, reported by the existing detector (`40P01`).
3. **Checks run when the statement ends**, except `RESTRICT`, which runs when the referenced row
   is removed. A statement may therefore insert a row before the row it references, or delete a
   whole tree that references itself. A failed check fails the statement, and the transaction's
   rollback undoes what it wrote.
4. **Actions are ordinary writes.** `CASCADE`, `SET NULL` and `SET DEFAULT` delete or update the
   referencing rows through `exec.TableWriter` with the referencing table's own rules, so they
   are logged, undone and recovered like any change, and they trigger the keys that point at the
   rows they touch. They are worked off a queue, not by recursion: chains of any length and
   cycles of rows end. A referencing row the statement's snapshot does not see is a write
   conflict (`40001`, or a statement restart under `READ COMMITTED`), as for any update.
5. **A foreign key references exactly one unique index** of the referenced table, and stores
   its column pairs in that index's key order, so a referencing row's values encode straight
   into a key to look up. Paired columns must share a key encoding: the same type kind, or both
   integer kinds.
6. **Referencing rows are found through an index that starts with the referencing columns, if
   the table has one, else by reading the whole table.** No index is created implicitly, as in
   PostgreSQL.
7. **No new storage.** The table's stored `CREATE TABLE` text carries the constraint; it is
   resolved when the catalog loads, after all tables and indexes. The format version is
   unchanged. Until `ALTER TABLE` came (ADR 0015), a referenced table could only be dropped together
   with the tables that reference it, and the index of a referenced key cannot be dropped.

## Consequences

- Correct under both isolation levels without a lock manager: `ConcurrencyTest` runs both sides
  against each other and finds no referencing row without its referenced row at any moment.
- Storing a referencing row waits while an open transaction is updating the referenced row,
  even in columns outside the key, because an update replaces the version. PostgreSQL's
  key-share locks avoid that wait. Heap-only updates (ADR 0013) do not remove it; a per-key
  lock would.
- Like PostgreSQL, a check sees rows committed after the transaction's snapshot: under
  `REPEATABLE READ` a row can reference a row its own transaction cannot read.
- Deleting or re-keying a referenced row costs a lookup per foreign key that points at it, and
  a scan of the referencing table when that table has no suitable index.
- Constraints cannot be deferred to the end of the transaction, and `MATCH FULL` is not offered.

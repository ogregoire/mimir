# 10. Multi-versioning without a commit log, until the WAL exists

Status: accepted (2026-12-02); the log arrived with ADR 0011, which keeps decisions 1 and 3–6 and
explains why decision 2 survives: recovery undoes unfinished transactions before anything is read

Refines ADR 0002 (row versions with `xmin`/`xmax`, READ COMMITTED and snapshot isolation).

## Decisions

1. **Rollback undoes physically.** Every change is logged in memory with its transaction
   (`Transaction.log`): a stored version, an index entry, an `xmax` mark. Rolling back — a
   transaction, to a savepoint, a failed statement — runs the log backwards. A transaction ends
   only after its undo has finished.
2. **No commit log.** Consequently a transaction id that is not in progress is committed, and
   after a reopen every stored id is. `TxManager` only keeps the ids in progress. The meta page
   holds an id above every id handed out, raised 4096 ids at a time.
3. **A statement is the unit of undo and of restart.** Each statement runs behind a mark in the
   undo log. Under READ COMMITTED, a statement that meets a row changed by a transaction that
   committed after its snapshot is undone to the mark and run again with a new snapshot
   (`WriteConflict`), where PostgreSQL re-evaluates the one row. Under REPEATABLE READ it fails
   with `40001`.
4. **Row locks are the `xmax` marks.** A writer waits for the transaction named by a mark it
   finds, through `TxManager.awaitEnd`, which keeps the waits-for graph and refuses cycles. After
   the wait it reads the version again; a mark that survived the end of its transaction is a
   committed delete.
5. **Unique keys under a table lock.** Checking the keys of a new row and storing it run under
   `Table.keyLock`, never held across a wait.
6. **Definitions are outside transactions.** `CREATE`/`DROP` take the schema lock exclusively,
   are refused inside a block and wait for writing transactions.

## Why

Without a WAL there is nothing to replay or roll back after a crash, so the only failure this
milestone can make safe is the absence of one: a clean close. Physical undo makes a clean file
self-describing — no version of an aborted transaction is ever on disk at rest — which a commit
log could only match by being written and flushed like the WAL that milestone 6 brings anyway.

Restarting the statement needs no machinery beyond the undo mark that statement atomicity already
requires, and never produces a result PostgreSQL could not: it is what the statement would have
returned had it started after the other commit.

One lock per table for unique checks serialises inserts into tables with unique indexes. It is
the simplest correct choice with index cursors that copy a leaf; milestone 8 can narrow it to the
index leaf.

## Consequences

- A statement that changes many rows may run more than once; after 1000 restarts it fails with
  `40001`. Identity values it consumed are not given back.
- If undoing fails (I/O error, no free buffer), the transaction stays in progress for good: its
  remaining versions are never taken for committed, and its row marks keep blocking writers.
- A waiter is woken when the transaction it waits for ends, not when that transaction rolls back
  to a savepoint that released the row.
- The undo log lives on the heap of the JVM: a transaction's size is bounded by memory.
- Milestone 6 replaces decisions 1 and 2 where it must: recovery needs to know which
  transactions committed, so the WAL will record commits, and crash recovery will undo or ignore
  the versions of the others. The tuple header and the visibility rules stay.

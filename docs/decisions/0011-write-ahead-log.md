# 11. Write-ahead log: physical redo captured at the latch, logical undo attached to it

Status: accepted (2026-12-02)

Replaces the "nothing is logged" premise of ADR 0010; its other decisions stand (physical undo at
run time, statement restart, `xmax` marks as row locks, the table key lock, definitions outside
transaction blocks).

## Decisions

1. **Redo is physical and generic.** Taking a frame's exclusive latch keeps a copy of the page.
   Releasing it after a change logs the byte ranges that differ and stores the record's LSN in the
   page, still under the latch (`storage.PageJournal`, `wal.PageLog`). No storage code builds log
   records; a change cannot be forgotten, and the log order of a page's records is the order of
   its changes.
2. **Full page images make torn pages harmless.** A page's first change after the redo position
   of the current checkpoint is logged as the whole page; redo replaces such a page without
   reading it. The decision and the append share a lock with the checkpoint that moves the redo
   position. The test is `page LSN <= redo position`: a page whose last record ends exactly at
   the redo position has no record after it.
3. **Multi-page changes are one record.** A B+tree split keeps its pages latched in a
   `ChangeGroup` and logs them together, or restores them from their before-images if it fails.
4. **Undo is logical and rides on the redo record.** The record of a change carries a note with
   the transaction id and how to undo the change (`tx.UndoNote`, `tx.Undo`): remove a version,
   remove an index entry, clear an `xmax` mark, remove or restore a catalog row. A change and its
   undo are durable together or not at all.
5. **Undo steps are logged as compensation.** Whenever a change is undone — rollback, savepoint,
   failed statement, recovery — the page change that undoes it carries a compensation note. Undo
   always runs newest first, so in log order each compensation cancels the newest forward note of
   its transaction not cancelled yet; recovery needs no back pointers and never undoes twice,
   even if it crashes itself.
6. **Commit is a record.** `COMMIT` is appended and, depending on `Durability`, forced (`SYNC`)
   or written (`RELAXED`) before the transaction ends; `ABORT` closes a finished rollback. Pages
   are written only after the log is forced up to their LSN, whatever the durability.
7. **Recovery** is redo from the checkpoint's redo position, analysis of the notes from its
   analysis position, undo of the transactions left without `COMMIT` or `ABORT`, then a
   checkpoint (`engine.Recovery`). It runs before the catalog is read, so definitions are
   recovered like rows. Afterwards "an id not in progress is committed" (ADR 0010) holds again,
   which is why the transaction layer needed no commit log.
8. **Checkpoints are fuzzy and run in the foreground.** The redo position is noted, every dirty
   page is flushed while statements go on, and a `CHECKPOINT` record with the redo and analysis
   positions is forced; older segments are dropped. They happen every 64 MB of log, on close
   and after recovery, in the session at hand.

## Why

Capturing redo at the latch costs a page copy and a comparison per exclusive latch, and full
images inflate the log after each checkpoint. In exchange the heap, the B+tree and every future
page structure are crash-safe without logging code of their own, and the one rule — change pages
only under the exclusive latch and mark them dirty — is checked by a test that shadows the
journal (`PageJournalTest`). Explicit, smaller records per operation are an optimisation for
milestone 8, with the same record format.

Logical undo keeps what milestone 5 built: rollback is the same code at run time and in recovery,
and other transactions may reuse the space an undo freed, which physical undo images would
forbid.

## Consequences

- A long-running transaction keeps the log from being truncated beyond its first record.
- `CREATE INDEX` on a large table writes its whole build to the log in one statement; no
  checkpoint runs inside it.
- Pages allocated by a change that is undone or never logged are leaked, like the pages of
  dropped objects.
- After a log I/O error the database refuses further work; a commit whose record may or may not
  be durable is not rolled back in memory.
- The crash tests simulate lost and torn page writes and a log cut after its last forced byte
  (`engine.CrashRecoveryTest`, `FaultyPageStore`). They do not kill a process, and they run one
  session at a time; concurrency is covered separately without crashes.

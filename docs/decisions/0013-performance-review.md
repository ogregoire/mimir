# 13. Performance review of the structural choices

Status: accepted (2026-12-02)

## Context

Milestones 1 to 7 chose designs for correctness and measured nothing. Four of those choices
shape the on-disk format and most of the engine, so they get more expensive to change with
every milestone. Milestone 8 measured them (`docs/BENCHMARKS.md`, baseline of 2026-12-02); this
record says, for each, what the current choice costs, what the alternative would save and cost,
and what is done. Measured values are from that baseline. Everything called an estimate is
derived from those values and from reading the code, and has not been measured.

## Decisions

### 1. Row versions live in the heap, with an index entry per version — change

Measured cost:

- An update that changes no indexed column still adds an entry to every index. With 0, 1 and 3
  secondary indexes: 27,748, 19,233 and 10,622 updates per second, and 1,744, 3,239 and 7,727
  bytes of log per update. Each secondary index costs about 1.5 to 2 KiB of log and a quarter
  to a third of the throughput for an update that does not concern it.
- A read walks every entry of the key and visits the heap for each: 388,082 lookups per second
  for a row without dead versions, 91,120 with 100, 12,214 with 900.
- Dead versions and their entries are removed only by a vacuum of the whole table, run by the
  session that crosses the threshold: 15 % of the time of an update, 27 % with three indexes.

Alternatives:

- *Heap-only updates.* When no indexed column changes and the page has room, the new version
  goes on the same page, linked from the old one, and no index gets a new entry; a reader
  reaches it from the old entry through the link. Dead versions of a page are removed when a
  writer needs room on it. Estimate: the update rate no longer depends on the number of
  indexes the update leaves alone (about 2.5 times at three indexes), the index part of the
  log disappears for such updates, and the 900-version case cannot build up unless a snapshot
  holds the versions. Cost: a link and flags in the tuple header (format change), new code in
  `TableWriter`, `IndexScan`, `Vacuum` and index build, each crossed with recovery.
- *Versions in an undo log, rows updated in place.* Removes versions from the heap altogether,
  but replaces ADR 0010 and most of milestones 5 and 6. Not justified by anything measured.

Decision: **keep versions in the heap; add heap-only updates and page-level pruning in
milestone 9.** The format version becomes 4.

### 2. Heap plus a separate primary-key index, instead of a table clustered on its key — keep

Measured cost:

- Space: the primary-key index adds 29 bytes per row; 44 % on a row of two integers, 17 % on
  the 173-byte row. The log of an insert doubles on the narrow row (129 to 258 bytes).
- Time, data in memory: of a point lookup, finding the index entry is 66 % (50 of those points
  are a page copy that is a defect, not a design) and fetching the row from the heap is 15 %,
  nearly all of it decoding the row, which a clustered table would also do. The heap visit as
  such is about 1 to 2 %.
- Time, table six times the buffer pool: 121,229 lookups per second against 268,801. Each
  lookup then misses on an index leaf and on a heap page.

Alternative: rows in the leaves of the primary-key tree. Estimate: saves the index space above,
the index part of an insert's log, and one of the two page misses of a cold lookup (not measured
on a slow disk: the benchmark's misses were served by the operating system's cache). Cost: rows
move when leaves split, so secondary indexes must store the primary key and pay two descents;
versions in leaves make splits and vacuum much harder; tables without a primary key need a
hidden one; the storage, execution and recovery layers and their tests are largely rewritten.

Decision: **keep.** With data in memory the gain is a few percent of time and 17 % of space on
ordinary rows, against the largest rewrite of the four. To be reopened only if a benchmark on a
disk with slow reads shows the second page read dominating; that benchmark does not exist yet.

### 3. The 24-byte tuple header — keep the size

Measured cost: 24 of the 37.2 bytes of a row of two integers (65 %), 14 % of the 173-byte row.

Alternative: 48-bit transaction ids and one command id give 16 bytes. Estimate: 22 % less space
on the narrowest rows, 5 % on ordinary ones, and proportionally less log for inserts. Cost: a
format change, and a table per transaction to tell apart the command that created a version
from the one that deleted it when both are in the same transaction.

Decision: **keep 24 bytes.** The saving on ordinary rows is small, and 64-bit ids are what
spares the engine wraparound and freezing. The link and flags that decision 1 needs are to be
fitted into these 24 bytes; how is settled with that work.

### 4. Journaling pages as byte differences, with whole pages after a checkpoint — change

Measured cost:

- Volume: 1,657 bytes of log per update of a 130-byte row in a long run, 487 per insert of
  such a row, 129 per insert of a 37-byte row. An entry inserted in the middle of a sorted
  leaf shifts on average half of its 4-byte slots, and every shifted slot is logged as changed.
- After a checkpoint: 10,441 bytes per update over the first 2,000 updates, because the first
  change of each page logs the page. Estimate: with a checkpoint every 64 MiB of log and about
  2,400 pages in the table and its index, whole pages are roughly 30 % of the long-run volume.
- Time: copying the page before each change and comparing it afterwards is 27 % of the
  execution time of an update (`PageLog.log` 21 %, `Frame.keepBefore` 6 %), more with indexes.
- The volume feeds back: more log means more frequent checkpoints, each followed by whole
  pages, and more to force before a dirty page can be evicted.

Alternative: log what was done to the slotted page — insert an item at a slot, remove a slot,
overwrite bytes of an item, set a header field — and redo by doing it again; keep byte
differences for rare operations (splits, compaction, the meta page) and whole pages after a
checkpoint, which protect against torn writes. Estimate: an index insert logs its cell and
about 20 bytes instead of 1 to 1.5 KiB; an update without secondary indexes about 400 bytes of
records, about 550 with its share of whole pages, a third of today; no page copy or comparison
on the common paths. Cost: a redo routine per operation, which recovery must replay exactly;
ADR 0011 chose differences because redo could not then disagree with the change. The handful
of operations lives in `Page`, below both the heap and the tree, and `CrashRecoveryTest` with
its torn-write injection is the safety net.

Decision: **change in milestone 9**: operation records for the slotted-page primitives,
differences as the fallback, whole pages after a checkpoint unchanged. The log format changes;
data pages do not.

## What the measurements added

None of these is an on-disk choice, and all are ahead of the structural changes in cost per
gain. They are listed in the order milestone 9 takes them.

1. Every index seek allocates 8 KiB and copies a leaf: half of a point lookup.
2. Commit. `RELAXED` writes to the log file at each commit: 32 % of an update, 77 % of an
   insert. `SYNC` forces 1.3 to 2.2 commits per force at 16 threads instead of all that wait.
   Evicting a dirty page under `RELAXED` forces the log from the evicting session.
3. After every statement, every table is listed to ask whether one needs vacuum: 8 % of an
   update.
4. One lock per table serialises all inserts and updates of the table: 63 to 80 % of the time
   writers wait under `RELAXED`, where 4 threads are slower than 1.
5. Vacuum scans the whole table inside the session that crosses the threshold.
6. Every column of every row is decoded, read or not: 76 % of a full scan.
7. The buffer pool is 32 MiB with no setting.

## Corrections after measuring (2026-12-03)

The first two items of the list above are done (`docs/BENCHMARKS.md`). Where the estimates and
the measurements differ:

- Item 1: estimated about 2 times for point lookups; measured 1.5 times on one thread and
  nothing beyond noise on four, where the transaction manager's lock and shared latch words
  now limit.
- Item 2: `RELAXED` keeps its write per commit, because it promises that a commit survives a
  crash of the process; the saving was moved to a new level, `ASYNC`. Reusing the log's buffer
  alone made `RELAXED` commits much cheaper than estimated.

## Consequences

- Milestone 9 starts with the items above, then decisions 1 and 4, and only then the batch
  operators, kernels and compiled expressions it was first meant for: scans already run at
  7 million rows per second on one thread, while the transactional paths have the larger and
  cheaper gains.
- Two format changes are planned (data format 4 for decision 1, a new log record format for
  decision 4). No released database exists yet, so neither needs a migration.
- Every step is measured again with `mimir-benchmarks` and added to `docs/BENCHMARKS.md`; an
  estimate above that a measurement contradicts is corrected there and here.
- The clustered-table question stays open in one respect: nothing measured a disk with slow
  reads.

# Benchmarks

Dated results of the `mimir-benchmarks` module. The numbers describe one machine on one day; they
are for comparing Mimir with itself across changes, not with other databases.

## Running them

The module is compiled and checked by the build but never run by it. After `./mvnw -B -ntp verify`,
from the repository root:

```bash
/opt/jdk/25/bin/java \
  -p mimir/target/classes:mimir-jdbc/target/classes:mimir-benchmarks/target/classes \
  -m be.imgn.mimir.benchmarks/be.imgn.mimir.benchmarks.Benchmarks
```

Arguments name the scenarios to run, none for all: `fsync`, `load`, `lookup`, `range`, `scan`,
`insert`, `update`, `transaction`, `jdbc`, `large`, `indexes`, `versions`, `space`, `log`.

| System property | Default | Meaning |
|---|---|---|
| `mimir.bench.seconds` | `5` | length of a timed run |
| `mimir.bench.dir` | `mimir-benchmarks/target/benchmarks` | where the databases are created |
| `mimir.bench.report` | `mimir-benchmarks/target/benchmarks.txt` | file the results are appended to |
| `mimir.bench.profiles` | none | directory for a Flight Recorder file and a summary per measurement |

A measurement is a warm-up of half the run length followed by two timed runs. The rate is the
mean of the two; the report also gives how far apart they were. Every scenario checks what it
read or wrote (row counts, sums), so a failing operation cannot pass for a fast one. The
benchmarks use only the exported `be.imgn.mimir` API and the JDBC driver. Log volume is the
movement of the end of the log, read from the segment files while the database is closed.

The profile summary (`<measurement>.txt`) lists self time by method, inclusive time by engine
method, sampled allocation, time spent waiting for locks by engine method, and the number of
file forces. Execution samples only see threads running Java code: time spent waiting or inside
a force is not in the percentages.

## 2026-12-02 — baseline before any tuning (commit of milestone 8)

Machine: cloud container, 4 virtual CPUs (Intel Xeon 2.10 GHz), 15 GB RAM, ext4 on a virtual
disk (`/dev/vda`), Linux 6.18, Java 25.0.5. Buffer pool: the fixed default of 4096 pages (32 MiB).
Table: `t (id INT PRIMARY KEY, v INT NOT NULL, pad TEXT)`, 100,000 rows with a 100-character pad
(17 MiB, it fits the buffer pool) unless said otherwise. Timed runs of 5 s. The value is that of
an unprofiled run; the range is over three runs (the other two were profiled, which cost nothing
measurable).

### Throughput

| Operation | Durability | Threads | Per second | Range over 3 runs |
|---|---|---:|---:|---|
| Raw 100-byte write + force (the disk, no engine) | — | 1 | 4,730 | one run |
| Load 100,000 rows in one transaction | RELAXED | 1 | 104,524 rows | 96,000–105,000 once warm |
| Point lookup by primary key | — | 1 | 268,801 | 268,801–276,943 |
| Point lookup by primary key | — | 4 | 540,916 | 503,215–540,916 |
| Range of 100 rows by primary key | — | 1 | 29,933 | 29,800–30,618 |
| Range of 100 rows by primary key | — | 4 | 113,903 | 102,164–113,903 |
| Full scan, `count(*)` | — | 1 | 7,390,000 rows | 7.13–7.59 M |
| Full scan, `sum(v) WHERE v % 3 = 0` | — | 1 | 7,520,000 rows | 6.66–7.52 M |
| Insert one row | SYNC | 1 | 4,134 | 4,134–4,672 |
| Insert one row | SYNC | 4 | 4,951 | 4,951–5,155 |
| Insert one row | SYNC | 16 | 5,107 | 5,107–5,574 |
| Insert one row | RELAXED | 1 | 48,777 | 48,777–49,657 |
| Insert one row | RELAXED | 4 | 27,481 | 26,304–28,604 |
| Update one row by primary key | SYNC | 1 | 3,556 | 3,409–3,655 |
| Update one row by primary key | SYNC | 4 | 4,997 | 4,538–4,997 |
| Update one row by primary key | SYNC | 16 | 5,013 | 5,013–5,193 |
| Update one row by primary key | RELAXED | 1 | 23,996 | 23,883–25,142 |
| Update one row by primary key | RELAXED | 4 | 17,662 | 15,930–19,888 |
| Transaction: 2 reads, 2 updates | SYNC | 1 | 2,901 | 2,328–2,901 |
| Transaction: 2 reads, 2 updates | SYNC | 4 | 4,943 | 4,525–4,943 |
| Transaction: 2 reads, 2 updates | SYNC | 16 | 5,392 | 3,506–6,595 |
| Transaction: 2 reads, 2 updates | RELAXED | 1 | 13,555 | 13,555–14,071 |
| Transaction: 2 reads, 2 updates | RELAXED | 4 | 12,185 | 11,274–12,485 |
| Point lookup, API / JDBC | — | 1 | 272,626 / 262,840 | within 4 % of each other |
| Update one row, API / JDBC | RELAXED | 1 | 24,445 / 24,779 | no measurable difference |

Table of 1,000,000 rows (about 200 MiB of rows and index, six times the buffer pool; the file
is in the operating system's cache, so a miss costs a read call and a checksum, not a disk seek):

| Operation | Durability | Threads | Per second |
|---|---|---:|---:|
| Point lookup by primary key | — | 1 | 121,229 |
| Point lookup by primary key | — | 4 | 273,539 |
| Update one row by primary key | RELAXED | 1 | 9,276 |

What the numbers say:

- **Reads** scale 2.0 times from 1 to 4 threads for point lookups and 3.8 times for ranges.
- **Writes do not scale.** Under `RELAXED`, 4 threads insert and update more slowly than 1.
  Under `SYNC`, 16 threads commit 1.4 times as many updates as 1: about as many as the disk
  forces per second for a single thread.
- **The JDBC driver costs nothing measurable** over the API.

### Measurements for the structural review

Secondary indexes on columns the update does not change (1 thread, `RELAXED`):

| Secondary indexes | Updates per second | Log bytes per update (200,000 updates) |
|---:|---:|---:|
| 0 | 27,748 | 1,744 |
| 1 | 19,233 | 3,239 |
| 3 | 10,622 | 7,727 |

Dead versions of the row being read (1 thread; below the automatic vacuum threshold of 1,000):

| Dead versions | Lookups per second |
|---:|---:|
| 0 | 388,082 |
| 100 | 91,120 |
| 900 | 12,214 |

Space, for 100,000 rows loaded in key order in one transaction:

| Row | Data file, bytes per row | Log of the load, bytes per row |
|---|---:|---:|
| 2 integers, no index | 37.2 | 129.2 |
| 2 integers, primary key | 66.5 | 258.5 |
| 2 integers and 100 characters, primary key | 173.0 | 472.5 |

Log volume of single-row transactions, for batches that each start right after a checkpoint
(random rows for updates, increasing keys for inserts; rows of about 130 bytes):

| Batch | Log bytes per update | Log bytes per insert |
|---:|---:|---:|
| 2,000 | 10,441 | 516 |
| 20,000 | 1,907 | 490 |
| 200,000 | 1,657 | 487 |

Forces of the log against commits, `SYNC`, from the profiled run (10 s of timed runs):

| Operation | Threads | Commits | Forces | Commits per force |
|---|---:|---:|---:|---:|
| Update one row | 1 | 36,550 | 36,551 | 1.0 |
| Update one row | 4 | 45,970 | 31,319 | 1.5 |
| Update one row | 16 | 51,930 | 33,099 | 1.6 |
| Insert one row | 16 | 55,740 | 42,372 | 1.3 |
| Transaction | 16 | 35,060 | 15,698 | 2.2 |

A force took 0.22 ms on average; with one thread 80 % of the elapsed time is spent in it.

### Where the time goes (Flight Recorder, 1 thread unless said)

Percentages are shares of the execution samples of the measurement: inclusive for a named
engine method, so they overlap.

**Point lookup** (3.7 µs each):

| Share | Where |
|---:|---|
| 66 % | `BTree.seek`: finding the index entry |
| 50 % | — of which `BTreeCursor.<init>`: allocating 8 KiB and copying the leaf into it for every lookup (95 % of all bytes allocated) |
| 14 % | — of which the descent itself |
| 15 % | `HeapFile.read`: fetching the row from the heap, nearly all of it decoding the row |
| 4 % | ending the read (unpinning the snapshot, closing) |

**Update one row, `RELAXED`** (41 µs each):

| Share | Where |
|---:|---|
| 32 % | `FileWal.write` at commit: one write call to the log file per transaction, with a new 64 KiB buffer each time |
| 21 % | `PageLog.log`: comparing each changed page with its copy and encoding the difference |
| 6 % | `Frame.keepBefore`: copying each page before changing it |
| 15 % | `Vacuum.run`: the automatic vacuum, run by the session that crosses the threshold, scanning the whole table |
| 10 % | `BTree.seek`, mostly the page copy seen in lookups |
| 8 % | `ConcurrentHashMap` traversal: listing every table after every statement to ask whether one needs a vacuum |

With three secondary indexes, `BTree.insert` and `BTree.delete` (by vacuum) take 34 % and 23 %.

**Insert one row, `RELAXED`** (20 µs each): 77 % in the write call at commit, 11 % in page
logging.

**Full scan** (135 ns per row): 76 % in decoding rows, of which most is building the
100-character string of every row although the query never reads it; 12 % in reading pages.

**Range of 100 rows** (334 ns per row): 41 % fetching rows from the heap one index entry at a
time, 20 % decoding them, 16 % in `IndexScan.matches` on each entry.

**Lookup of a row with 900 dead versions** (82 µs): 71 % in visiting the heap for each of the
900 index entries of the row to find that the version is dead.

**Table larger than the buffer pool**: lookups spend 18 % in `BufferPool.pin` (9 % loading and
checking pages) and still 49 % in the leaf copy. Updates spent 40 % of the elapsed time in 209
forces of the log: a dirty page cannot be evicted before the log is forced up to its last change,
and under `RELAXED` nothing else forces the log.

### Where threads wait

| Measurement | Waiting, all threads, in 10 s | Where |
|---|---:|---|
| Update, `RELAXED`, 4 threads | 24 s of 40 | 63 % on the table's key lock in `TableWriter.insert`, 31 % on the log's locks |
| Insert, `RELAXED`, 4 threads | 26 s of 40 | 80 % on the table's key lock, 15 % on the log's locks |
| Update, `SYNC`, 16 threads | 148 s of 160 | 99.5 % in `FileWal.force` |
| Point lookup, 4 threads | 3 s of 40 | 52 % `TxManager.unpin`, 38 % `BufferPool.lookup` |

- Every insert, and every update since it stores a new version, takes one lock per table while
  it checks the unique keys, stores the row and adds the index entries. Writers to one table
  therefore run one at a time.
- A committer waits for the log's flush lock, and a thread whose commit another thread has
  already forced still has to take that lock, in turn, to find out. Threads leave the queue one
  by one while the thread at its head starts the next force with little to force: 1.3 to 2.2
  commits per force instead of one force for all waiting commits. (The cause is read from the
  code; the count of forces is measured.)

### Not covered

- A database on a disk where reads are slow: the larger table was served from the operating
  system's cache.
- Long runs: steady-state behaviour over many checkpoints and vacuums, growth of the data file.
- Concurrent readers and writers together, long transactions holding back vacuum, joins,
  aggregates over groups, sorts.
- Other hardware, and other databases: the JDK-only rule excludes bringing one in to compare.
- The buffer pool is fixed at 32 MiB with no public setting; no other size was measured.

## 2026-12-03 — index seeks and the commit path

Same machine as the baseline (4 virtual CPUs, ext4 on a virtual disk), Java 25.0.5, timed runs of
5 s. "Before" is the build of the day before (commit `02060df`), "after" the build with the
bounded index seek, the shared flush of the log and `Durability.ASYNC` (commit `aa8d510`). The two
builds were run alternately, twice each; both values are given, because this machine's numbers
move by up to a quarter between runs, and the factor is that of the sums. Operations per second.

| Operation | Durability | Threads | Before | After | Factor |
|---|---|---:|---:|---:|---:|
| Point lookup by primary key | — | 1 | 286,310 / 288,964 | 447,783 / 464,492 | 1.59 |
| Point lookup by primary key | — | 4 | 437,893 / 454,967 | 544,825 / 352,403 | 1.00 |
| Range of 100 rows by primary key | — | 1 | 32,211 / 31,590 | 33,035 / 31,651 | 1.01 |
| Range of 100 rows by primary key | — | 4 | 111,016 / 109,472 | 114,639 / 105,784 | 1.00 |
| Insert one row | SYNC | 1 | 5,314 / 5,527 | 5,527 / 5,552 | 1.02 |
| Insert one row | SYNC | 4 | 5,553 / 6,050 | 11,991 / 10,867 | 1.97 |
| Insert one row | SYNC | 16 | 5,893 / 6,048 | 25,919 / 23,278 | 4.12 |
| Insert one row | RELAXED | 1 | 52,367 / 55,526 | 142,527 / 141,775 | 2.64 |
| Insert one row | RELAXED | 4 | 28,692 / 29,100 | 67,595 / 67,514 | 2.34 |
| Insert one row | ASYNC | 1 | — | 173,067 / 166,685 | — |
| Insert one row | ASYNC | 4 | — | 91,597 / 96,366 | — |
| Update one row by primary key | SYNC | 1 | 3,932 / 3,944 | 4,483 / 4,677 | 1.16 |
| Update one row by primary key | SYNC | 4 | 5,761 / 5,710 | 8,329 / 8,052 | 1.43 |
| Update one row by primary key | SYNC | 16 | 5,720 / 5,714 | 18,459 / 18,494 | 3.23 |
| Update one row by primary key | RELAXED | 1 | 28,697 / 27,030 | 45,186 / 46,075 | 1.64 |
| Update one row by primary key | RELAXED | 4 | 18,466 / 16,037 | 31,106 / 31,973 | 1.83 |
| Update one row by primary key | ASYNC | 1 | — | 51,244 / 50,449 | — |
| Update one row by primary key | ASYNC | 4 | — | 39,934 / 40,509 | — |
| Transaction: 2 reads, 2 updates | SYNC | 1 | 2,962 / 2,980 | 3,460 / 3,790 | 1.22 |
| Transaction: 2 reads, 2 updates | SYNC | 4 | 5,843 / 5,260 | 6,025 / 6,764 | 1.15 |
| Transaction: 2 reads, 2 updates | SYNC | 16 | 7,286 / 6,634 | 14,399 / 13,766 | 2.02 |
| Transaction: 2 reads, 2 updates | RELAXED | 1 | 15,851 / 14,750 | 20,583 / 22,248 | 1.40 |
| Transaction: 2 reads, 2 updates | RELAXED | 4 | 12,702 / 12,273 | 16,725 / 17,353 | 1.36 |
| Transaction: 2 reads, 2 updates | ASYNC | 1 | — | 22,627 / 23,456 | — |
| Transaction: 2 reads, 2 updates | ASYNC | 4 | — | 18,829 / 18,236 | — |

Measured apart, with the seek change only (two runs each): a lookup of the same row over and
over went from about 402,000 to 1,025,000 per second; a row with 100 or 900 dead versions is
read as fast as before (0.98 and 1.05 times), since such a key has more than eight entries and
takes the full copy of the leaf.

Commits per force under `SYNC`, from the profile of the first run of each build:

| Operation | Threads | Before | After |
|---|---:|---:|---:|
| Insert one row | 4 | 1.2 | 2.5 |
| Insert one row | 16 | 1.3 | 7.4 |
| Update one row | 4 | 1.5 | 2.3 |
| Update one row | 16 | 1.6 | 7.6 |
| Transaction | 16 | 2.7 | 6.6 |

What the numbers say:

- **Point lookups on one thread are 1.6 times as fast**; the copy of a leaf per seek is gone
  for scans that end within eight entries. Range scans are unchanged, as expected.
- **Point lookups on four threads did not move**, and vary more than anything else here
  (352,000 to 545,000 for the same build). The profile shows the time going to the shared words
  of read latches (`StampedLock.tryUnlockRead`, 15 %) and to the transaction manager's lock,
  which every statement takes several times. That is now what limits concurrent reads.
- **Commits under `SYNC` are shared**: at 16 threads one force serves about 7 commits, and
  single-row writes run 3 to 4 times as fast. With one thread nothing changes: a commit is a
  force.
- **`RELAXED` gained more than expected**, 1.6 to 2.6 times, from the log no longer allocating
  a 64 KiB buffer at every commit. It still makes its write per commit.
- **`ASYNC` is 1.1 to 1.4 times `RELAXED`**, not the several times estimated before the buffer
  was reused: once the allocation is gone, the write call that `ASYNC` saves is a smaller part.
- **Writes on four threads are still slower than on one** under `RELAXED` and `ASYNC`: the lock
  per table remains (next in milestone 9).

Not measured again: scans, the larger-than-memory table, bytes of log per change.

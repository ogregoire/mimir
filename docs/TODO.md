# TODO — known gaps

Everything known to be missing or weak in the database, the driver and their verification.
Remove an item in the commit that closes it. `docs/ROADMAP.md` says what is being worked on;
this file says what is not there. "M9" marks what milestone 9 already schedules (see the
roadmap and ADR 0013). Items were checked against the code and the other documents on
2026-12-02.

## Data integrity and schema

- [ ] **Foreign keys, what is left** (ADR 0014): no deferrable constraints, no `MATCH FULL`;
  no `DROP TABLE ... CASCADE`; no index is created or suggested for the referencing columns,
  without which removing a referenced row reads the whole referencing table; no
  `information_schema` views of constraints (`table_constraints`, `referential_constraints`,
  `key_column_usage`, `check_constraints`).
- [ ] **`ALTER TABLE`, what is left** (ADR 0015): adding, dropping or retyping a column writes
  the whole table again and logs it (rows do not say how many columns they hold); the old pages
  are not reclaimed; no `ADD/DROP IDENTITY`, `SET SCHEMA`, `ALTER INDEX ... RENAME`,
  `NOT VALID` / `VALIDATE CONSTRAINT`; `ALTER COLUMN TYPE` casts without asking for `USING`
  where PostgreSQL would; a table's identity columns share one counter.
- [ ] **Transactional DDL.** `CREATE`, `ALTER` and `DROP` cannot run inside a transaction block (`0A000`),
  so a migration of several statements is not atomic.
- [ ] **Schemas.** `public` is the only one; no `CREATE/DROP SCHEMA`, no three-part names.
- [ ] **Sequences.** No `CREATE/DROP SEQUENCE`, `nextval`, `currval`; identity columns only.
- [ ] **Identity counters after a reopen** are recomputed as `max(column)`: a value whose row
  was deleted can be handed out again.
- [ ] **Views**, **triggers**, **stored procedures and functions**, generated (computed) columns.
- [ ] **`CREATE TABLE AS`**, temporary tables, `COMMENT ON`.
- [ ] **Constraints**: no deferrable constraints, no exclusion constraints; subqueries are not allowed in `CHECK` or `DEFAULT`.
- [ ] **Indexes**: B+tree only; no partial indexes, no indexes on expressions, no `INCLUDE`
  columns, no `CREATE INDEX CONCURRENTLY` (a build blocks writers), no `REINDEX`.

## Transactions and locking

- [ ] **`SELECT ... FOR UPDATE / FOR SHARE`.** No way to lock rows that were read.
- [ ] **`SERIALIZABLE`** is rejected (`0A000`); `REPEATABLE READ` is snapshot isolation, which
  allows write skew.
- [ ] **Timeouts and cancellation, what is left**: no idle-in-transaction timeout, so a
  forgotten open transaction still holds its rows until someone ends it (others now give up
  instead of hanging, if they set `lock_timeout`); no `SET LOCAL`, and `SET` is not undone by
  a rollback; a statement cannot be stopped while it commits, waits for the log to be forced,
  or runs the automatic vacuum; no default limits (both timeouts are off unless set).
- [ ] **Writers to one table run one at a time**: one lock per table around unique checks and
  row storage. (M9)
- [ ] **Undo log in memory.** A transaction that changes many rows can exhaust the heap.
- [ ] **`READ COMMITTED` restarts the whole statement** when it meets a row committed after it
  began (PostgreSQL re-checks the one row); after 1000 restarts it fails with `40001`.
- [ ] **Storing a referencing row waits for an open transaction that updates the referenced
  row**, even outside the key: there are no key-share locks (ADR 0014).
- [ ] **A long transaction** holds back vacuum (dead versions pile up, reads slow down) and log
  truncation (the log grows without bound). Nothing warns about it or ends it.
- [ ] `BEGIN` inside a block and `COMMIT`/`ROLLBACK` outside one do nothing, without a warning.
- [ ] No two-phase commit, no advisory locks, no `LOCK TABLE`.

## Queries and planner

- [ ] **No cost model and no statistics.** Joins run in the order written, any usable index is
  taken even when it selects most of the table, there is no `ANALYZE`.
- [ ] **Join methods.** One operator: the right input is always read whole into memory, hashed
  when the condition has an equality, compared pair by pair otherwise. No merge join, and no
  join that looks rows up in an index of the inner table, so joining one row to a large table
  reads all of it.
- [ ] **Correlated subqueries** are run again for every outer row, never use an index on the
  correlation, and are never turned into joins.
- [ ] **`ANY` / `ALL` / `SOME`**, row-valued `IN`, row constructors.
- [ ] **`JOIN ... USING`**, `NATURAL JOIN`, `LATERAL`.
- [ ] **`UPDATE ... FROM`**, `DELETE ... USING`, `MERGE`.
- [ ] **`IS [NOT] TRUE / FALSE / UNKNOWN`**, `IS [NOT] DISTINCT FROM`.
- [ ] **Window functions.**
- [ ] **Recursive `WITH`**; data-changing statements inside `WITH`.
- [ ] **Aggregates**: only `count`, `sum`, `avg`, `min`, `max`; no `FILTER`, no `string_agg`,
  `bool_and`/`bool_or`, statistical aggregates, `GROUPING SETS`/`ROLLUP`/`CUBE`.
- [ ] **`DISTINCT ON`**, `FETCH FIRST n ROWS`, `TABLESAMPLE`.
- [ ] **Functions.** Present: `coalesce`, `nullif`, `greatest`, `least`, `lower`, `upper`,
  `length`, `trim` family, `substr`, `replace`, `abs`, `round`, `floor`, `ceil`, `sqrt`, `now`.
  Missing: everything on dates and times (`extract`, `date_trunc`, `age`, `current_date`,
  `current_timestamp`, arithmetic on dates), `position`, `left`/`right`, `lpad`/`rpad`,
  `concat`, `to_char`, regular expressions (`~`, `regexp_replace`, `SIMILAR TO`), `power`,
  `mod`, `ln`/`exp`, trigonometry, `random`, `gen_random_uuid`, `md5`, encoding functions.
- [ ] **Subqueries in `RETURNING`.**
- [ ] **Lexer**: no `E''` strings, dollar quoting, Unicode escapes, bit strings.
- [ ] **`EXPLAIN`** does not show subplans and has no `ANALYZE` (no measured rows or times).
- [ ] **Plan cache**: only queries keep their plan; `INSERT`, `UPDATE` and `DELETE` are compiled
  at every execution (ADR 0007). The cache is per session.
- [ ] **`COPY`** or any other bulk load and export.
- [ ] `SET` / `SHOW` of session settings (only `SET TRANSACTION` exists).

## Types

- [ ] **`INTERVAL`**, so no date arithmetic.
- [ ] **JSON / JSONB**, **arrays**, enums, composite types, domains, ranges, `MONEY`, bit
  strings, network types.
- [ ] **Collations**: text compares by code point only; no locale-aware order, no
  case-insensitive collation.
- [ ] **Session time zone**: `TIMESTAMPTZ` is held and printed in UTC.
- [ ] `CHAR(n)` is not blank-padded; `FLOAT(p)` ignores its precision.
- [ ] `NUMERIC` division and `avg` keep a fixed 16 decimal places; `sum` of integers is `BIGINT`
  and overflows with `22003` where PostgreSQL widens.
- [ ] **Large values**: a row must fit in a page (about 8 KiB); no out-of-line storage, so no
  long `TEXT` or `BYTEA`.

## Memory and space

- [ ] **Sorts, joins, aggregates and `DISTINCT` are in memory only**: no spilling to disk, no
  memory limit. A large one exhausts the heap.
- [ ] **Results of data-changing statements with `RETURNING` are materialised.**
- [ ] **Buffer pool fixed at 32 MiB** with no public setting. (M9)
- [ ] **Dropped tables and indexes do not free their pages.**
- [ ] **`TRUNCATE` deletes row by row**: as slow as `DELETE`, logged in full, and the space
  comes back only through vacuum.
- [ ] **B+tree nodes never merge** and empty leaves are not freed: an index on an
  ever-increasing key grows forever although vacuum empties its old leaves.
- [ ] **Free space is remembered in memory only**: after a reopen, pages with room are reused
  only once the next vacuum has visited them.
- [ ] **The data file never shrinks**; no `VACUUM FULL`.
- [ ] Rows are `Object[]` with boxed values (ADR 0006): allocation on every row.

## Durability and operations

- [ ] **Backup and restore.** No online backup, no point-in-time recovery, no log archiving.
  The only copy is the directory of a closed database.
- [ ] **Crash tests simulate crashes**; none kills a real process, and none runs on a
  filesystem that really loses unforced writes.
- [ ] **Checkpoints and vacuum run in the session that crosses the threshold**, which pays for
  them; there is no background worker. (vacuum: M9)
- [ ] **`CREATE INDEX` logs its whole build** without a checkpoint in between.
- [ ] **Whole pages after every checkpoint and byte differences otherwise**: 1.7 KiB of log for
  an update of a 130-byte row. (M9)
- [ ] **Configuration**: `Durability` is the only option. No setting for the buffer pool,
  checkpoint interval, log segment size or vacuum thresholds.
- [ ] **Read-only open**, and opening a database from several processes: the data file is
  locked exclusively.
- [ ] **Observability**: no statistics tables (sizes, index usage, locks, running statements,
  transactions), no slow-statement log, no logging at all.
- [ ] **Format upgrades**: a database of an older format version is refused; there is no
  migration tool.
- [ ] **Corruption**: a page with a bad checksum fails the statement; nothing repairs or skips
  it, and nothing verifies a whole database on demand.
- [ ] **Encryption at rest**, compression.
- [ ] **Disk full and I/O errors**: after a failed log write the database refuses further work
  until reopened; behaviour on a full disk is not tested.

## Performance

Measured in `docs/BENCHMARKS.md`; ordered and explained in the roadmap and ADR 0013.

- [ ] Evicting a dirty page forces the log from the evicting session. (M9)
- [ ] `ASYNC`'s interval (100 ms) is fixed, and there is no way to ask for one transaction to be
  durable at once (PostgreSQL's `synchronous_commit` per transaction).
- [ ] Every table is listed after every statement to look for a due vacuum. (M9)
- [ ] Vacuum scans the whole table, in the foreground. (M9)
- [ ] Every update adds an entry to every index, changed or not. (M9, heap-only updates)
- [ ] Every column of every row is decoded, read or not. (M9)
- [ ] One row at a time through the operators; no batches, no vector kernels, expressions are
  interpreted (ADR 0005). (M9)
- [ ] `BufferPool` does I/O while holding a page-table stripe lock.
- [ ] Point lookups do not scale past about 500,000 per second on 4 threads: every statement
  takes the `TxManager` lock several times and shares the latch words of the schema lock and
  of the index root.
- [ ] A range scan fetches heap rows one index entry at a time; no index-only scans.
- [ ] No read-ahead, no direct I/O, no asynchronous I/O.

## JDBC driver

- [ ] **No result or parameter metadata before execution**: `PreparedStatement.getMetaData()`
  and parameter types are unknown until the statement has run. Frameworks ask for both.
- [ ] **Not tried with a connection pool, an ORM or a migration tool.**
- [ ] `Statement.cancel()` cancels whatever its connection is running, also when another
  statement of the same connection started it; `setQueryTimeout` has whole seconds only.
- [ ] **Closing the last connection closes the database**, which checkpoints; connect-per-request
  code pays that each time.
- [ ] `executeQuery` on a statement that returns no rows fails only after running it.
- [ ] Several statements in one string.
- [ ] Scrollable and updatable result sets; `CallableStatement`; escape syntax (`{fn …}`,
  `{d …}`).
- [ ] `Blob`/`Clob` locators (streams are read fully into memory), arrays, structs, `SQLXML`,
  `RowId`, `Ref`, URL values, type maps.
- [ ] Generated keys by column index, or for `UPDATE`/`DELETE`.
- [ ] XA and pooled-connection interfaces.
- [ ] Not published anywhere: no release, no Maven Central coordinates in use.

## Platform

- [ ] **In-memory databases** (`MemoryPageStore` and a no-op log behind the existing SPIs).
- [ ] **Network server** and a remote `Session`, which the driver was written to allow.
- [ ] **Users, roles, privileges**, authentication.
- [ ] **Replication**, read replicas, change data capture.
- [ ] A command-line shell.

## Verification

- [ ] **Benchmarks on a disk with slow reads**; data larger than memory was only measured from
  the operating system's cache. The clustered-table decision of ADR 0013 waits on this.
- [ ] **Long runs**: steady state over many checkpoints and vacuums, growth of the files.
- [ ] **Mixed loads**: readers with writers, long transactions next to short ones, joins,
  grouped aggregates, sorts.
- [ ] **No comparison with another database** (the JDK-only rule keeps one out of the build).
- [ ] **No fuzzing** of the parser, of the executor against a reference, or of recovery beyond
  the random crash test.
- [ ] **No isolation test suite** beyond the scripts and `ConcurrencyTest` (nothing in the
  style of a history checker).
- [ ] **One platform**: only Linux on ext4 in a container has ever run the tests.
- [ ] The estimates of ADR 0013 are estimates until milestone 9 measures them.

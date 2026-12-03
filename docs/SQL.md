# SQL dialect

Mimir starts from PostgreSQL's syntax and semantics. This file is the reference for what is
supported and where Mimir deviates. Items move from *planned* to *supported* as their test
scripts pass. Error codes are PostgreSQL SQLSTATEs.

## Supported

Everything below is covered by scripts in `mimir/src/test/resources/sql`.

- **Types**: `BOOLEAN`, `SMALLINT`, `INTEGER`, `BIGINT`, `REAL`, `DOUBLE PRECISION`, `NUMERIC(p, s)`,
  `TEXT`/`VARCHAR(n)`, `BYTEA`, `DATE`, `TIME`, `TIMESTAMP`, `TIMESTAMPTZ`, `UUID`; `SERIAL`/`BIGSERIAL`.
- **DDL**: `CREATE TABLE [IF NOT EXISTS]` with `NOT NULL`, `DEFAULT`, `PRIMARY KEY`, `UNIQUE`, `CHECK`,
  `REFERENCES` / `FOREIGN KEY` (see *Foreign keys*), identity columns; `ALTER TABLE` (see below);
  `DROP TABLE [IF EXISTS]`; `CREATE [UNIQUE] INDEX [IF NOT EXISTS]`, `DROP INDEX [IF EXISTS]`.
- **DML**: `INSERT ... VALUES | query | DEFAULT VALUES`, `ON CONFLICT [(columns)] DO NOTHING | DO UPDATE SET ... [WHERE]`
  (the target names the columns of a unique index; `excluded` is the proposed row), `UPDATE`, `DELETE`,
  `TRUNCATE`, all with `RETURNING`.
- **Queries**: `SELECT [DISTINCT]`, `WHERE`, joins (`INNER`, `LEFT`, `RIGHT`, `FULL`, `CROSS`, comma),
  `GROUP BY`, `HAVING`, `ORDER BY` (expressions, output names, ordinals, `NULLS FIRST/LAST`),
  `LIMIT`/`OFFSET`, `UNION`/`INTERSECT`/`EXCEPT` `[ALL]`, `VALUES`, derived tables, non-recursive `WITH`
  with optional column lists.
- **Expressions**: arithmetic, `||`, comparisons, `AND/OR/NOT` with three-valued logic, `IS [NOT] NULL`,
  `[NOT] BETWEEN`, `[NOT] IN (list)`, `[NOT] LIKE/ILIKE` (escape `\`), `CASE`, `CAST`/`::`, parameters.
- **Subqueries**: scalar, `[NOT] IN (query)`, `[NOT] EXISTS`, uncorrelated or correlated at any depth,
  wherever a query or an `UPDATE`/`DELETE` takes an expression; not in `CHECK`, `DEFAULT` or `RETURNING`.
- **Functions**: `coalesce`, `nullif`, `greatest`, `least`, `lower`, `upper`, `length`/`char_length`,
  `trim`/`ltrim`/`rtrim`, `substr`/`substring`, `replace`, `abs`, `round`, `floor`, `ceil`/`ceiling`,
  `sqrt`, `now`.
- **Aggregates**: `count(*)`, `count`, `sum`, `avg`, `min`, `max`, each with `DISTINCT`.
- **Foreign keys**, declared in `CREATE TABLE` on a column (`REFERENCES t [(c)]`) or as a table
  constraint (`FOREIGN KEY (a, b) REFERENCES t [(x, y)]`). The referenced columns are the primary
  key when none are named, and must be exactly a primary key or a unique constraint. A row whose
  key has a null column references nothing (`MATCH SIMPLE`). `ON DELETE` and `ON UPDATE` take
  `NO ACTION` (the default, checked when the statement ends), `RESTRICT` (checked at once),
  `CASCADE`, `SET NULL` or `SET DEFAULT`; actions follow chains of keys and stop at cycles.
  Violations raise `23503`. Paired columns must be of the same type, or both integers (`42804`).
  `MATCH SIMPLE`, `NOT DEFERRABLE` and `INITIALLY IMMEDIATE` are accepted; `MATCH FULL`,
  `DEFERRABLE` and `INITIALLY DEFERRED` raise `0A000`. A table that others reference cannot be
  dropped without them (`2BP01`) nor truncated (`0A000`), and the index of a referenced key
  cannot be dropped (`2BP01`).
- **`ALTER TABLE [IF EXISTS] t action [, action]...`**, all actions applied or none:
  - `ADD [COLUMN] [IF NOT EXISTS] column-definition` — with any column constraint; the default is
    evaluated for every row, so `now()` or an identity fills the rows that exist;
  - `DROP [COLUMN] [IF EXISTS] c [RESTRICT | CASCADE]` — the table's own keys, indexes and
    foreign keys that use the column go with it; a `CHECK` that mentions it, or another table's
    foreign key to a key that contains it, needs `CASCADE` (`2BP01`); a table keeps one column;
  - `ALTER [COLUMN] c [SET DATA] TYPE type [USING expression]` — without `USING` the values are
    cast; the default and the foreign keys on both sides must suit the new type;
  - `ALTER [COLUMN] c SET DEFAULT expression | DROP DEFAULT | SET NOT NULL | DROP NOT NULL`;
  - `ADD [CONSTRAINT n] PRIMARY KEY (…) | UNIQUE (…) | CHECK (…) | FOREIGN KEY (…) REFERENCES …`,
    checked against the rows that exist (`23502`, `23505`, `23514`, `23503`);
  - `DROP CONSTRAINT [IF EXISTS] n [RESTRICT | CASCADE]` — a key that foreign keys reference
    needs `CASCADE`, which drops them;
  - `RENAME TO t`, `RENAME [COLUMN] a TO b`, `RENAME CONSTRAINT a TO b` — checks, keys, indexes
    and the foreign keys of other tables follow; constraints and indexes keep their names when
    the table is renamed.

  Constraints without a name get PostgreSQL's: `t_pkey`, `t_c_key`, `t_c_check`, `t_check`,
  `t_c_fkey`. Two constraints of a table cannot share a name (`42710`).
- **Timeouts**: `SET lock_timeout = v` and `SET statement_timeout = v` (`=` or `TO`), where `v`
  is a number of milliseconds, a string with a unit (`'500ms'`, `'2s'`, `'3 min'`, `'1h'`,
  `'1d'`) or `DEFAULT`; `RESET name`; `SHOW name`. `0` means no limit, which is the default. A
  statement that waits longer than `lock_timeout` for a row another transaction holds, or for
  the schema, fails with `55P03`; one that runs longer than `statement_timeout`, the reading of
  its result included, fails with `57014`, as does one that is cancelled (`Session.cancel()`,
  JDBC `Statement.cancel()`). The statement fails like any other: in a transaction block, the
  block is failed until rolled back, wholly or to a savepoint.
- `EXPLAIN query`.
- **Catalog**, read-only: `information_schema.tables` (`table_catalog`, `table_schema`,
  `table_name`, `table_type`), `information_schema.columns` (`table_catalog`, `table_schema`,
  `table_name`, `column_name`, `ordinal_position`, `column_default`, `is_nullable`, `data_type`,
  `character_maximum_length`, `numeric_precision`, `numeric_scale`, `is_identity`) and
  `mimir_catalog.index_columns` (`table_name`, `index_name`, `is_unique`, `is_primary`,
  `ordinal_position`, `column_name`, `is_descending`) and `mimir_catalog.foreign_keys`
  (`constraint_name`, `table_name`, `column_name`, `ordinal_position`, `referenced_table_name`,
  `referenced_column_name`, `referenced_index_name`, `update_rule`, `delete_rule`; one row per
  column pair, in the order of the referenced key). The only schema for tables is `public`.
- `VACUUM [table]`: removes row versions nobody can see any more. It also runs by itself after a
  commit once a table has collected 1000 deleted versions and a fifth of its size. Not allowed
  inside a transaction block (`25001`).
- **Transactions**: `BEGIN`/`START TRANSACTION [ISOLATION LEVEL ...]`, `COMMIT`/`END`, `ROLLBACK`,
  `SAVEPOINT`, `ROLLBACK TO [SAVEPOINT]`, `RELEASE [SAVEPOINT]`, `SET TRANSACTION ISOLATION LEVEL`.
  `READ COMMITTED` (default; `READ UNCOMMITTED` is the same) and `REPEATABLE READ` (snapshot
  isolation, first updater wins with `40001`). An error makes a block fail (`25P02`) until it is
  rolled back, wholly or to a savepoint. Deadlocks are detected (`40P01`).

## Deviations from PostgreSQL

- Tables and indexes cannot be created or dropped inside a transaction block (`0A000`). Such a
  statement waits for writing transactions to end and gives up after its `lock_timeout`, or
  after 10 seconds when it has none (`55P03`; system property `mimir.schemaLockTimeoutMillis`).
- `SET` of a setting is not undone when its transaction rolls back, and there is no
  `SET LOCAL`. The only settings are `lock_timeout` and `statement_timeout`. A cancel or a
  timeout is noticed within about ten milliseconds while waiting and every 1024 rows while
  working, not instantly; a statement that has begun to commit completes.
- Under `READ COMMITTED`, a statement that meets a row changed by a transaction that committed
  after the statement began is undone and run again as a whole, where PostgreSQL re-checks that
  one row. Its result is that of a statement started after the other commit. After 1000 such
  restarts it fails with `40001`.
- `SERIALIZABLE` is not supported (`0A000`).
- Foreign keys (ADR 0014): storing a referencing row waits for an open transaction that is
  updating the referenced row, even in columns outside the key, where PostgreSQL does not wait.
  Constraints cannot be deferred, and `DROP TABLE` has no `CASCADE`: drop the foreign keys
  first with `ALTER TABLE ... DROP CONSTRAINT`.
- `ALTER TABLE` (ADR 0015) cannot run inside a transaction block (`0A000`), like the other
  definitions. `ADD COLUMN`, `DROP COLUMN` and `ALTER COLUMN TYPE` always write the table
  again, where PostgreSQL often changes only its catalog. A transaction that was reading the
  table under `REPEATABLE READ` goes on seeing its rows, in the new columns, except deleted
  versions that could not be converted. `ALTER COLUMN TYPE` casts any type that can be cast
  without asking for `USING`. A default shown in `information_schema.columns` is printed back
  from the definition once the table has been altered, and may be parenthesised differently
  from what was written.
- `BEGIN` inside a block and `COMMIT`/`ROLLBACK` outside one do nothing, without a warning.
- Identity values handed out are not given back when a transaction rolls back (as PostgreSQL
  sequences).

## Grammar

The full grammar the parser accepts:

- Queries: `[WITH ...] SELECT [DISTINCT] ... FROM ... [WHERE] [GROUP BY] [HAVING]`, `VALUES`,
  `UNION/INTERSECT/EXCEPT [ALL]` (`INTERSECT` binds tighter), `ORDER BY ... [ASC|DESC] [NULLS FIRST|LAST]`,
  `LIMIT`/`OFFSET` in either order, inner/left/right/full/cross joins with `ON`, comma joins,
  derived tables (alias required), scalar/`IN`/`EXISTS` subqueries.
- Expressions: literals (integer, numeric, string, boolean, null, typed such as `DATE '...'`),
  `+ - * / %`, `||`, comparisons, `AND/OR/NOT`, `IS [NOT] NULL`, `ISNULL`/`NOTNULL`,
  `[NOT] BETWEEN`, `[NOT] IN`, `[NOT] LIKE/ILIKE`, `CASE`, `CAST(x AS t)` and `x::t`, function calls
  including `f(DISTINCT x)` and `count(*)`, parameters `$n` and `?`.
- DML: `INSERT ... VALUES | query | DEFAULT VALUES [ON CONFLICT [(cols)] DO NOTHING | DO UPDATE SET ... [WHERE]] [RETURNING]`,
  `UPDATE ... SET ... [WHERE] [RETURNING]`, `DELETE FROM ... [WHERE] [RETURNING]`, `TRUNCATE [TABLE]`.
- DDL: `CREATE TABLE [IF NOT EXISTS]` with column constraints (`NOT NULL`, `NULL`, `PRIMARY KEY`,
  `UNIQUE`, `DEFAULT`, `CHECK`, `REFERENCES`, `GENERATED ... AS IDENTITY`, `SERIAL`/`BIGSERIAL`) and
  table constraints (`PRIMARY KEY`, `UNIQUE`, `CHECK`, `FOREIGN KEY`); after `REFERENCES t [(cols)]`,
  in any order: `ON DELETE action`, `ON UPDATE action` (`NO ACTION`, `RESTRICT`, `CASCADE`,
  `SET NULL`, `SET DEFAULT`), `MATCH SIMPLE`, `NOT DEFERRABLE`, `INITIALLY IMMEDIATE`; `DROP TABLE [IF EXISTS]`;
  `CREATE [UNIQUE] INDEX [IF NOT EXISTS] [name] ON t (cols [ASC|DESC])`; `DROP INDEX [IF EXISTS]`.
- `ALTER TABLE [IF EXISTS] name` followed by the actions listed above, separated by commas.
- Transactions: `BEGIN`/`START TRANSACTION [ISOLATION LEVEL ...]`, `COMMIT`/`END`, `ROLLBACK [TO [SAVEPOINT] s]`,
  `SAVEPOINT s`, `RELEASE [SAVEPOINT] s`,
  `SET TRANSACTION ISOLATION LEVEL ...`.
- `EXPLAIN statement`.
- Lexical rules as PostgreSQL: unquoted identifiers fold to lower case, `"quoted"` identifiers keep
  case, `''` escapes a quote in strings, `--` and nested `/* */` comments.

## Planned first surface

- **DDL**: `CREATE/DROP SCHEMA`; `CREATE/DROP TABLE [IF (NOT) EXISTS]` with `PRIMARY KEY`, `UNIQUE`,
  `NOT NULL`, `DEFAULT`, `CHECK`, `REFERENCES`; `CREATE [UNIQUE] INDEX`, `DROP INDEX`;
  `CREATE/DROP SEQUENCE`; `GENERATED … AS IDENTITY`.
- **DML**: `INSERT … VALUES/SELECT [ON CONFLICT DO NOTHING/UPDATE] [RETURNING]`, `UPDATE`, `DELETE`, `TRUNCATE`.
- **Queries**: `SELECT` with `DISTINCT`, `WHERE`, inner/left/right/full/cross joins, `GROUP BY`, `HAVING`,
  `ORDER BY … NULLS FIRST/LAST`, `LIMIT/OFFSET`, `UNION/INTERSECT/EXCEPT [ALL]`, subqueries
  (scalar, `IN`, `EXISTS`), non-recursive `WITH`.
- **Expressions**: arithmetic, comparison, `AND/OR/NOT`, `IS [NOT] NULL`, `BETWEEN`, `IN`, `LIKE/ILIKE`,
  `CASE`, `CAST` and `::`, `COALESCE`, `NULLIF`, `||`, common string/math/date functions,
  `COUNT/SUM/AVG/MIN/MAX`. Parameters `$1`; `?` through JDBC.
- **Types**: `BOOLEAN`, `SMALLINT`, `INTEGER`, `BIGINT`, `REAL`, `DOUBLE PRECISION`, `NUMERIC`,
  `TEXT`, `VARCHAR(n)`, `BYTEA`, `DATE`, `TIME`, `TIMESTAMP`, `TIMESTAMPTZ`, `UUID`.
- **Transactions**: `BEGIN/COMMIT/ROLLBACK`, `SAVEPOINT`, `SET TRANSACTION ISOLATION LEVEL`
  (`READ COMMITTED` default, `REPEATABLE READ` = snapshot isolation).
- `EXPLAIN`.

## Deferred

Window functions, recursive CTEs, views, triggers, stored procedures, JSON, arrays.

## Deviations from PostgreSQL

- `VARCHAR(n)`, `CHAR(n)` and `TEXT` are one type family (`TEXT` with an optional length limit);
  `CHAR(n)` is not blank-padded.
- `FLOAT` is `DOUBLE PRECISION` regardless of a precision argument.
- A numeric literal with an exponent (`1e5`) is `NUMERIC`, as in PostgreSQL.
- Syntax errors report a character position instead of PostgreSQL's separate `LINE`/caret output.
- `?` is accepted as a positional parameter (for JDBC); `?` and `$n` cannot be mixed in a statement.
- Text compares and sorts by code point (the `C` collation); there are no other collations.
- `sum` of integers is `BIGINT` (PostgreSQL widens `sum(bigint)` to `numeric`); overflow raises `22003`.
- `NUMERIC` division and `avg` keep 16 decimal places.
- Booleans print as `true`/`false` when cast to text.
- `TIMESTAMPTZ` values are held in UTC and printed with a `+00` offset; there is no session time zone.
- Error messages follow PostgreSQL's wording where practical, but only the SQLSTATE is contractual.

## Decisions log

Syntax decisions taken with the project owner are recorded here, newest first.

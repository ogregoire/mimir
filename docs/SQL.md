# SQL dialect

Mimir starts from PostgreSQL's syntax and semantics. This file is the reference for what is
supported and where Mimir deviates. Items move from *planned* to *supported* as their test
scripts pass. Error codes are PostgreSQL SQLSTATEs.

## Supported

Nothing executes yet.

## Parsed (syntax accepted, execution pending)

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
  table constraints (`PRIMARY KEY`, `UNIQUE`, `CHECK`, `FOREIGN KEY`); `DROP TABLE [IF EXISTS]`;
  `CREATE [UNIQUE] INDEX [IF NOT EXISTS] [name] ON t (cols [ASC|DESC])`; `DROP INDEX [IF EXISTS]`.
- Transactions: `BEGIN`/`START TRANSACTION [ISOLATION LEVEL ...]`, `COMMIT`/`END`, `ROLLBACK [TO [SAVEPOINT] s]`,
  `SAVEPOINT s`, `RELEASE [SAVEPOINT] s`.
- `EXPLAIN statement`.
- Lexical rules as PostgreSQL: unquoted identifiers fold to lower case, `"quoted"` identifiers keep
  case, `''` escapes a quote in strings, `--` and nested `/* */` comments.

## Planned first surface

- **DDL**: `CREATE/DROP SCHEMA`; `CREATE/DROP TABLE [IF (NOT) EXISTS]` with `PRIMARY KEY`, `UNIQUE`,
  `NOT NULL`, `DEFAULT`, `CHECK`, `REFERENCES`; `CREATE [UNIQUE] INDEX`, `DROP INDEX`;
  `CREATE/DROP SEQUENCE`; `GENERATED … AS IDENTITY`; `ALTER TABLE ADD/DROP COLUMN`.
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

## Decisions log

Syntax decisions taken with the project owner are recorded here, newest first.

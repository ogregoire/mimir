# SQL dialect

Mimir starts from PostgreSQL's syntax and semantics. This file is the reference for what is
supported and where Mimir deviates. Items move from *planned* to *supported* as their test
scripts pass. Error codes are PostgreSQL SQLSTATEs.

## Supported

Nothing yet.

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

None decided yet.

## Decisions log

Syntax decisions taken with the project owner are recorded here, newest first.

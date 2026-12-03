# JDBC driver

Module `be.imgn.mimir.jdbc` (artifact `mimir-jdbc`), JDBC 4.3. It is registered with
`DriverManager` through the service loader; `be.imgn.mimir.jdbc.MimirDataSource` is the
`DataSource`. The driver is not JDBC-compliant in the formal sense (`jdbcCompliant()` is false):
what it does not support is listed at the end.

## Connecting

| | |
|---|---|
| URL | `jdbc:mimir:file:<directory>[?durability=sync\|relaxed\|async&lockTimeout=<ms>&statementTimeout=<ms>]` |
| Property | `durability` = `sync` (default), `relaxed` or `async` (see `Durability`); the URL wins over the property |
| Reserved | `jdbc:mimir:mem:<name>`, `jdbc:mimir://host:port/db` (`0A000`) |

The directory is created if absent. All connections to one directory in a JVM share one database:
it is opened for the first connection and closed with the last, so keep a connection (or a pool)
open to avoid reopening. A second connection asking for another durability is refused (`08001`),
as is a directory already open in another process or through `Mimir.open` (`55006`).

To use JDBC on a database the application opened with `Mimir.open`, create
`new MimirDataSource(database)`; the driver never closes that database.

## Transactions

- Autocommit is on by default: every statement commits on its own.
- With autocommit off, a transaction starts with the first statement after a commit or
  rollback. `setAutoCommit(true)` commits the open transaction.
- **`CREATE`, `DROP` and `VACUUM` commit the open transaction and run on their own**
  (`DatabaseMetaData.dataDefinitionCausesTransactionCommit()` is true): the engine does not run
  them inside a transaction.
- After a statement fails inside a transaction the engine refuses further statements (`25P02`)
  until a rollback, or a rollback to a savepoint. `commit()` on such a transaction rolls it back
  and throws `SQLTransactionRollbackException` (`40000`).
- Isolation: `READ_UNCOMMITTED` and `READ_COMMITTED` run as READ COMMITTED, `REPEATABLE_READ` as
  snapshot isolation (a conflicting write fails with `40001`; retry the transaction).
  `SERIALIZABLE` is not supported. The level can only change between transactions.
- Savepoints are supported. Transaction control sent as SQL (`BEGIN`, `COMMIT`, `SAVEPOINT`, …)
  works and keeps the connection's state in step.
- Closing a connection rolls back its open transaction.
- A transaction that has written keeps other connections from creating or dropping tables and
  indexes; they wait up to 10 seconds and then fail with `55P03`.

## Statements and results

- Parameters are `?`. One statement per string.
- Result sets are forward-only and read-only and stream from the engine: rows are computed as
  `next()` is called, from the data as it was when the statement started. An error in a row is
  therefore thrown by `next()`. A result set stays open over a commit; a rollback of its
  connection closes it (`24000` on the next call). Executing a statement again closes its
  previous result set.
- `execute` returns true whenever the result has columns, so `INSERT … RETURNING` is a result set.
- Generated keys: with `RETURN_GENERATED_KEYS` an `INSERT` returns its identity columns; with
  column names, those columns. Other statements return an empty key set.
- Batches run their statements in order; a failure stops the batch with a
  `BatchUpdateException` carrying the counts so far.
- `Statement.setQueryTimeout(seconds)` limits each execution of the statement and the reading
  of its result; when it passes, the statement fails with `SQLTimeoutException` (`57014`).
  `Statement.cancel()`, from any thread, stops the statement the connection is running, which
  fails with `57014` (not a `SQLTimeoutException`); it does nothing when none is running. The
  URL settings or connection properties `lockTimeout` and `statementTimeout`, in milliseconds,
  set the connection's `lock_timeout` and `statement_timeout`; `SET` changes them later. A
  wait for a lock that lasts longer than `lock_timeout` fails with `55P03`.
- Accepted and ignored: fetch size, network timeout, `setSchema`, `setCatalog`,
  `setReadOnly`, client info.

## Types

| SQL type | `java.sql.Types` | `getObject` | Also readable as |
|---|---|---|---|
| `BOOLEAN` | `BOOLEAN` | `Boolean` | numbers, text |
| `SMALLINT`, `INTEGER` | `SMALLINT`, `INTEGER` | `Integer` | any numeric getter within range (`22003` otherwise) |
| `BIGINT` | `BIGINT` | `Long` | idem |
| `REAL` | `REAL` | `Float` | |
| `DOUBLE PRECISION` | `DOUBLE` | `Double` | |
| `NUMERIC(p, s)` | `NUMERIC` | `BigDecimal` | integer getters cut the fraction |
| `TEXT`, `VARCHAR(n)` | `VARCHAR` | `String` | parsed by the numeric, boolean and date getters |
| `BYTEA` | `VARBINARY` | `byte[]` | `getBinaryStream` |
| `DATE` | `DATE` | `java.sql.Date` | `LocalDate` |
| `TIME` | `TIME` | `java.sql.Time` (milliseconds) | `LocalTime` (full precision) |
| `TIMESTAMP` | `TIMESTAMP` | `java.sql.Timestamp` | `LocalDateTime` |
| `TIMESTAMPTZ` | `TIMESTAMP_WITH_TIMEZONE` | `OffsetDateTime` (UTC) | `Instant`, `ZonedDateTime`, `Timestamp` |
| `UUID` | `OTHER` | `java.util.UUID` | `String` |

`getObject(column, Class)` serves the classes above plus `BigInteger`. Every value can be read
with `getString`.

Dates and times without a zone meet points in time in the zone of the `Calendar` passed to the
getter or setter, else in the JVM's default zone. A `java.sql.Timestamp` parameter is stored as
its wall-clock reading in a `TIMESTAMP` column and as its instant in a `TIMESTAMPTZ` column.
`java.time` values, `UUID`, `BigInteger`, `Character` and enums (by name) are accepted by
`setObject`; the target SQL type argument is ignored, the engine converts by the column.

## Metadata

`DatabaseMetaData` lists tables, columns, primary keys, indexes, schemas (one: `public`),
catalogs (one: `mimir`), table types and types, and foreign keys (`getImportedKeys`,
`getExportedKeys`, `getCrossReference`, with the JDBC rule codes; never deferrable; `KEY_SEQ`
follows the referenced key). Procedures, functions, privileges and user-defined types list as
empty. `ResultSetMetaData` reports labels and types; nullability
is unknown and table names are empty. `ParameterMetaData` reports the number of parameters only.
`PreparedStatement.getMetaData()` returns null before the statement is executed.

## Not supported

Scrollable or updatable result sets; `CallableStatement`; JDBC escape syntax (`{fn …}`,
`{d …}`); several statements in one string; `Blob`/`Clob` locators (streams and readers are read
fully into `BYTEA`/`TEXT` values), arrays, structs, `SQLXML`, `RowId`, `Ref`, URL values;
XA and pooled-connection interfaces; generated keys by column
index or for `UPDATE`/`DELETE`; type maps.

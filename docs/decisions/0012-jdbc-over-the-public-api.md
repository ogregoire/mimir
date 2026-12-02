# 12. The JDBC driver is a client of the public API

Status: accepted (2026-12-02)

## Decisions

1. **Only `be.imgn.mimir`.** The driver uses `Mimir`, `Database`, `Session`, `PreparedQuery` and
   `Result` and nothing internal, so a remote session can replace the embedded one. What it
   needed and the API lacked was added to the API, small and general: `PreparedQuery.kind()`,
   `Session.prepare(sql, returning)`, `OffsetDateTime` parameters.
2. **The catalog is read through SQL** (`information_schema.tables`, `information_schema.columns`,
   `mimir_catalog.index_columns`), not through a metadata interface. Any client, local or remote,
   in any language, gets the schema the same way.
3. **One database per directory per JVM, shared by its connections.** The data file is locked
   exclusively, so the driver keeps a registry by real path with a reference count and closes the
   database with its last connection. `MimirDataSource(Database)` covers applications that open
   the database themselves.
4. **Definitions commit.** With autocommit off, `CREATE`, `DROP` and `VACUUM` commit the open
   transaction and run alone. The alternative, failing them, would make every schema migration
   tool unusable, and the engine's refusal would also leave the transaction failed.
5. **The driver tracks transaction state.** It begins transactions lazily, mirrors the engine's
   failed state so that `commit()` cannot silently roll back, and follows transaction control an
   application sends as SQL by its leading keyword — the engine says it *is* transaction control.
6. **Conversions go by the class of the value**, the column type only narrows integers and
   floats, because a column's declared type can differ from what it holds.
7. **Unsupported parts of the JDBC interfaces live in generated base classes**
   (`UnsupportedConnection`, `UnsupportedStatement`, `ResultSetBase`, `ParameterSetters`,
   `MetaDataDefaults`), produced once from the interfaces and then kept as ordinary sources. The
   hand-written classes contain only behaviour.

## Consequences

- A long transaction on one connection delays definitions on others (the schema lock), and a
  definition inside a transaction ends it: both are documented in `docs/JDBC.md`.
- Closing the last connection closes the database, which checkpoints; applications that connect
  per request pay that each time unless they keep a pool or a data source over their own
  `Database`.
- `PreparedStatement.getMetaData()` cannot describe a result before execution, and parameter
  types are unknown, until the engine exposes a statement's shape without running it.
- `executeQuery` on a statement that returns no rows fails after the statement has run.

# Mimir

A very performant, embedded SQL database engine written in Java 25 with nothing but the JDK,
and a JDBC driver for it. The SQL dialect starts from PostgreSQL.

**Status: early development.** The build skeleton exists; the engine is being built milestone by
milestone. See [docs/ROADMAP.md](docs/ROADMAP.md).

## Modules

| Artifact | Purpose |
|---|---|
| `be.imgn.mimir:mimir-parent` | Build parent of the modules below. |
| `be.imgn.mimir:mimir` | The database engine. No dependencies beyond the JDK. |
| `be.imgn.mimir:mimir-jdbc` | JDBC driver (`jdbc:mimir:file:<path>`). |

## Building

Requires JDK 25.

```bash
./mvnw verify
```

## Documentation

- [Architecture](docs/ARCHITECTURE.md)
- [SQL dialect](docs/SQL.md)
- [Roadmap](docs/ROADMAP.md)
- [Decisions](docs/decisions)

## License

Apache License 2.0.

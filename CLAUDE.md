# Mimir

A very performant, embedded, OLTP SQL DBMS in Java 25 using nothing but the JDK, plus a JDBC driver.
Maven multi-module: `mimir-parent` (root), `mimir` (engine), `mimir-jdbc` (driver), `mimir-benchmarks`
(benchmarks run by hand, sources in `src/benchmarks/java`).

**When resuming work, read `docs/ROADMAP.md` first.** It says what is done and what is next.

## Toolchain

- JDK 25 and Maven ≥ 3.10 are required (enforced by the parent POM). Always build with `./mvnw`.
- The cloud image ships JDK 21 with `JAVA_HOME` set to it. The environment's setup script installs
  JDK 25 under `/opt/jdk/25` and writes `JAVA_HOME=/opt/jdk/25` to `/etc/mavenrc`, which `./mvnw` reads.
  If `./mvnw -v` does not report Java 25, redo that by hand:
  `mkdir -p /opt/jdk && curl -fsSL https://download.oracle.com/java/25/latest/jdk-25_linux-x64_bin.tar.gz | tar xz -C /opt/jdk`,
  `ln -sfn /opt/jdk/jdk-25* /opt/jdk/25`, `echo JAVA_HOME=/opt/jdk/25 > /etc/mavenrc`.
- Maven Central sometimes answers 429 to this container; wait and retry, do not change repositories.

## Commands

- Full build, all gates: `./mvnw -B -ntp verify`
- One module: `./mvnw -B -ntp verify -pl mimir` (add `-am` when `mimir-jdbc` needs a fresh `mimir`)
- One test class / method: `./mvnw -B -ntp verify -pl mimir -Dtest=ClassName` / `-Dtest=ClassName#method`
- Format only: `./mvnw -B -ntp spotless:apply` (also runs automatically at `validate`)
- Benchmarks, after a build (scenario names as arguments, none for all; options in `docs/BENCHMARKS.md`):
  `/opt/jdk/25/bin/java -p mimir/target/classes:mimir-jdbc/target/classes:mimir-benchmarks/target/classes
  -m be.imgn.mimir.benchmarks/be.imgn.mimir.benchmarks.Benchmarks`

## Hard rules

- Runtime dependencies: the JDK only. `org.jspecify:jspecify` (annotations) is the single exception.
- Test dependencies: JUnit 6 and AssertJ only. No JMH, no Mockito, no Testcontainers.
- `mimir-benchmarks` uses only the exported `be.imgn.mimir` API and the JDBC driver, and the JDK (Flight Recorder).
- `mimir` must not depend on `java.sql`. Only package `be.imgn.mimir` is exported; the rest is internal.
- `mimir-jdbc` uses only the exported `be.imgn.mimir` API (so a remote implementation can replace the embedded one).
- Nothing above `.storage` / `.wal` may assume a file exists (in-memory databases come later behind the same SPIs).
- Table rows are read through a `tx.Snapshot` and changed through `exec.TableWriter`, which logs an undo for every
  change; code that must see every stored version (index build, vacuum) says so (see `ARCHITECTURE.md`, Invariants).
- Pages are changed only under their frame's exclusive latch, followed by `markDirty`: that is what logs the change.
  A change a rollback must undo passes its undo as a note to the storage call (see ADR 0011).
- Only `VectorKernels` may reference `jdk.incubator.vector`; `ScalarKernels` must always give identical results.
- Never weaken, skip or delete a test to get a green build.
- On-disk format changes bump the format version documented in `docs/ARCHITECTURE.md`.

## Quality gates (from `be.imgn.parent:parent`) and how to satisfy them

- Spotless (palantir-java-format) rewrites sources at `validate`; do not hand-format, re-read files after a build.
- javac `-Xlint:all -Werror`; Error Prone; NullAway on `be.imgn` — every package has a `@NullMarked`
  `package-info.java`, use `@Nullable` from jspecify. `System.out`/`System.err` are errors.
- No fully qualified names in code, including `module-info.java` (use imports).
- Checkstyle highlights: line ≤ 120; method ≤ 60 lines; cyclomatic complexity ≤ 12; ≤ 7 parameters;
  ≤ 4 returns per method (≤ 2 for void); no magic numbers in main code (named constants; 0, 1, 2 allowed);
  no trailing comments; try nesting depth ≤ 1; classes final unless designed for extension; no public
  fields; public types and methods need Javadoc including `@throws` for declared-in-body exceptions;
  declaration order (static fields, instance fields, constructors, methods; inner types last);
  overloads adjacent. Tests are exempt from MagicNumber, Javadoc, MethodLength and MethodName.
- A record with Javadoc needs a `@param` tag for every component (also nested records).
- Error Prone warnings are fatal too: no `Enum.ordinal()` (use `EnumMap` or enum fields), no
  `Boolean.TRUE` where `true` works, `toLowerCase(Locale.ROOT)`.
- Checkstyle counts every `case` towards complexity: dispatch through `EnumMap`s of handlers or
  lookup tables instead of large switches (see `sql.parse.QueryParser`).
- Tests run inside the JPMS module: reflection-based AssertJ features (`usingRecursiveComparison`,
  `extracting("field")` on non-exported types) fail. Compare records with `equals` or `toString`.
  `hasFieldOrPropertyWithValue` works on public getters such as `sqlState`.
- Tests are null-checked by NullAway as well: wrap nullable accessors in `requireNonNull`.
- `dependency:analyze` fails on unused or undeclared dependencies.
- Parsers and codecs must be table-driven or split into small methods to respect the complexity limits.

## Conventions

- Conventional Commits 1.0.0. Each commit builds green. Commit per coherent unit.
- **Push after every commit** (`git push`), never batch several commits before pushing: the owner
  follows progress on GitHub.
- Update `docs/ROADMAP.md` in the same commit as the work it describes, and `docs/TODO.md` when a gap
  is closed or found.
- Record a design choice that could be re-litigated as `docs/decisions/NNNN-title.md`.
- SQL behaviour follows PostgreSQL unless `docs/SQL.md` says otherwise; SQLSTATE codes follow PostgreSQL's table.
- A SQL feature is done when its script under `mimir/src/test/resources` passes. Scripts can run several sessions
  (`session NAME`); anything that needs threads goes in `ConcurrencyTest`, and anything that
  touches what is logged or recovered must keep `CrashRecoveryTest` green.

## Documentation map

- `docs/ROADMAP.md` — milestones, status, next steps.
- `docs/TODO.md` — every known gap; remove an item in the commit that closes it, add one when a gap is found.
- `docs/ARCHITECTURE.md` — layers, SPIs, on-disk formats, invariants.
- `docs/SQL.md` — supported dialect and deviations from PostgreSQL.
- `docs/decisions/` — architecture decision records.
- `docs/BENCHMARKS.md` — dated benchmark results (from milestone 8).
- `docs/JDBC.md` — driver URL, type mapping, behaviour and limits (from milestone 7).

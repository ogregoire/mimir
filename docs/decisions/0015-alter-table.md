# 15. ALTER TABLE replaces the table by its altered definition

Status: accepted (2026-12-02)

## Context

A table is stored as the text of its `CREATE TABLE`, re-parsed when the database opens, and its
rows carry no description of themselves: the null bitmap of a row is sized from the table's
column count, which the row does not store. An alteration must therefore produce a new
definition text, and any change of the stored columns must write the rows again.

## Decisions

1. **One canonical definition per table.** `Table.definition()` is a `CREATE TABLE` tree in
   which columns carry only type, nullability, identity and default, and every key, check and
   foreign key is a named table constraint (checks get PostgreSQL's default names).
   `sql.ast.SqlPrinter` writes it back as SQL that parses to the same tree. A table keeps the
   text it was created with until it is first altered; from then on its printed definition is
   stored.
2. **An alteration is computed, then applied.** `catalog.Alteration` applies the actions of a
   statement, in order, to a copy of the definition and enforces what depends on what; it also
   yields the new definitions of other tables whose foreign keys name something renamed or
   depend on something dropped. `Catalog.alter` then erases the catalog rows of the table and
   its indexes and records new ones. Both are ordinary catalog changes with their undo, so an
   alteration that fails, or that a crash interrupts, leaves the old rows; several actions in
   one statement are all applied or none.
3. **Storage is kept or copied, never changed in place.** Renames, defaults, `NOT NULL` and
   constraints keep the heap and the index trees; the new catalog rows point at them. `ADD
   COLUMN`, `DROP COLUMN` and `ALTER COLUMN TYPE` copy: `exec.TableCopy` converts every stored
   version into a new heap and all indexes are rebuilt. The old heap is not touched, so nothing
   has to be undone if the statement does not commit; its pages are not reclaimed.
4. **A copy keeps version headers.** Each version is stored with the `xmin`, `xmax` and command
   ids it had, so snapshots opened before the alteration go on seeing their rows, in the new
   columns. Versions nobody deleted must satisfy the altered table's rules. A deleted version
   that cannot be converted is left out, so, as in PostgreSQL, a copy is not perfectly
   snapshot-safe.
5. **Existing rows are checked against what is new**: a pass over the versions nobody deleted
   for `SET NOT NULL`, a new `CHECK` or a new foreign key; a new key builds its index, which
   finds duplicates.
6. **Foreign keys are resolved per state of the catalog**, from the definitions, instead of
   being kept on the tables. They then follow every change, including one that is undone, with
   no bookkeeping in the alteration.
7. **Like other definitions, `ALTER TABLE` runs alone** under the exclusive schema lock and not
   inside a transaction block. That is what makes the copy simple: no transaction is writing,
   so no version in the table belongs to a transaction in progress.

## Consequences

- Adding a column costs a copy of the table and logs it, where PostgreSQL only changes its
  catalog. Avoiding that needs rows that say how many columns they hold: a format change, left
  for when it is measured to matter.
- Every copy leaks the old heap and index pages until dropped pages are reclaimed
  (`docs/TODO.md`).
- Plans are recompiled after any alteration (the catalog generation changes); statements
  prepared before it keep working.
- Constraint names are now part of what a table is: two constraints of a table cannot share a
  name, and an index that enforces a key is renamed with its constraint.
- Not offered: `ALTER TABLE` inside a transaction, `ADD/DROP IDENTITY`, `SET SCHEMA`,
  `ALTER INDEX`, constraints added `NOT VALID`, `DROP TABLE ... CASCADE`.

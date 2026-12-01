# 2. OLTP row store with PostgreSQL-style MVCC

Status: accepted (2026-12-01)

## Decision

Row-oriented slotted pages, B+tree indexes, and multi-versioning with `xmin`/`xmax` in the tuple header. READ COMMITTED by default; REPEATABLE READ is snapshot isolation; first updater wins.

## Why

The target workload is point lookups, small writes and short transactions. The model matches PostgreSQL, whose SQL semantics Mimir follows. A columnar or hybrid executor may be added on top later.

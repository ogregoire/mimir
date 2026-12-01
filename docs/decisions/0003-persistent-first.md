# 3. Persistent first; in-memory and network server deferred behind SPIs

Status: accepted (2026-12-01)

## Decision

Only file-backed embedded databases are built now. In-memory databases and a network server come later and must plug in without changing the layers above: storage goes through `PageStore` and `Wal`, clients through the public `Session` interface.

## Why

Durability is hard to retrofit, the other two are not, provided nothing above the storage layer assumes a file and the JDBC driver uses only the public API.

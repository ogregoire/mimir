# 6. Rows are `Object[]` in the first executor

Status: accepted (2026-12-02), to be revisited in the performance milestone

## Decision

The first executor represents a row as `Object[]` (`Long`, `Double`, `BigDecimal`, `String`, …),
compiles expressions to closures over such rows, and materialises results. Binary tuples exist
only at the storage boundary (`RowCodec`, `KeyCodec`).

## Why

It gets complete, testable SQL semantics quickly, and the SQL script suite then protects those
semantics while the hot paths are rewritten. The intended end state is unchanged: expressions
evaluated directly over binary tuples (later compiled to bytecode), no per-row allocation in
scans, batch `Kernels`. Nothing outside `.exec` and `.engine` depends on the `Object[]` form.

# 4. Hand-written recursive-descent and Pratt parser

Status: accepted (2026-12-01)

## Decision

The SQL lexer and parser are written by hand: offset-based lexing over the SQL string, perfect-hash keyword lookup, one-token lookahead, Pratt parsing for expressions.

## Why

It is the fastest approach and the only one that needs no dependency (ANTLR needs a runtime, there is no JDK parser generator). Parse cost is further amortised by the plan cache.

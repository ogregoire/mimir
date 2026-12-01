# 1. JDK-only runtime, jspecify as the single exception

Status: accepted (2026-12-01)

## Decision

The engine and driver depend on nothing but the JDK. `org.jspecify:jspecify` (annotations only) is allowed. Tests use JUnit 6 and AssertJ only.

## Why

A goal of the project. jspecify is needed because the parent POM enforces NullAway; it adds no code at runtime.

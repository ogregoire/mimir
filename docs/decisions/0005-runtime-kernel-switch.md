# 5. Scalar and Vector API kernels, chosen at runtime

Status: accepted (2026-12-01)

## Decision

Hot batch primitives sit behind an internal `Kernels` interface with two implementations. `VectorKernels` is used when module `jdk.incubator.vector` is resolved, `ScalarKernels` otherwise; `mimir.kernels` overrides. Both are tested for identical results. When the Vector API is final, the scalar implementation and the switch are removed.

## Why

The Vector API is still an incubator module in Java 25 and needs `--add-modules`. Mimir must run with no JVM flags, yet use SIMD where the user opts in.

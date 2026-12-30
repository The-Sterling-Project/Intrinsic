# Intrinsic

Intrinsic is a Java 25+ library that lets mods and Java apps use internal JVM tools, fast native calls, lazy `@Stable` values, 5-type SIMD vector kernels, HyperLane LLVM-to-JVM auto-vectorization, and bytecode optimizations without extra startup flags.

For full details and examples, refer to [DOCS.md](DOCS.md).

## Install

Gradle:

```kotlin
repositories {
    mavenCentral()
}

dependencies {
    implementation("io.github.the-sterling-project:intrinsic:0.4.0")
}
```

Fabric (`fabric.mod.json`):

```json
{
  "depends": {
    "fabricloader": ">=0.20.1",
    "minecraft": "*",
    "java": ">=25",
    "intrinsic": "*"
  }
}
```

On Fabric, Intrinsic starts itself automatically. On NeoForge or standalone Java, call `Intrinsic.initialize()` before using `Unsafe`, `IntrinsicFloat8`, or `Stable*` directly.

## Highlights (`0.4.0`, JDK 25 AVX2+FMA)

* `IntrinsicFloat8.fmaLoop`: **124.16 GB/s** (`2.35×` vs scalar off-heap)
* `IntrinsicFloat8.dotF32`: **118.74 GB/s** / **29.69 GFLOP/s** (`6.78×`)
* `IntrinsicFloat8.sum`: **80.63 GB/s** / **20.16 GFLOP/s** (`8.89×`)
* `IntrinsicDouble4.fmaLoop`: **111.71 GB/s** (`2.07×`), `dot`: **107.41 GB/s** (`3.21×`)
* `IntrinsicInt8.dotI8I8`: **25.09 GOPS** (`3.31×`), `dotU8I8`: **26.59 GOPS** (`3.39×`)
* `IntrinsicInt16.dotI16I16`: **48.35 GB/s** / **24.17 GOPS** (`3.23×`)
* `IntrinsicLong4.sumI64`: **66.97 GB/s** / **8.37 GOPS** (`2.16×`)
* `HyperLane.getvExpr(affinePoly)`: **120.40 GB/s** / **30.10 GFLOP/s** (`3.12×`), `leakyReLU`: **88.05 GB/s** (`6.54×`)
* `SlpVectorizer.rgbaXform8`: **4.9 ns** (`1.02×`); `mat4Vec4` kept scalar at **6.1 ns** via `ProfitabilityModel.evaluateSlpBlock`
* `LoopNestVectorizer.gemm128`: **249.10 GB/s** / **61.55 GFLOP/s** (`8.15×`)

Benchmark environment: 13th Gen Intel Core i5-1334U (10 cores / 12 threads, AVX2), 16 GiB RAM, Arch Linux (kernel 7.3.11), OpenJDK 25.

See [BENCHMARKS.md](BENCHMARKS.md) for the full suite and methodology.

## Build

```bash
JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew build test
```

## User-class `@Stable` / `@Contended`

For ordinary (non-`java.base`) classes, `Intrinsic.optimize(MyClass.class)` applies runtime Intrinsic annotations in place.

```java
import intrinsic.Intrinsic;
import intrinsic.annotation.Contended;
import intrinsic.annotation.Stable;

class Counter {
    @Stable int foldedAfterInit;
    @Contended("hot") volatile long a;
    @Contended("hot") volatile long b;
    @Contended volatile long c;
}

Intrinsic.optimize(Counter.class);
```

- `@Stable` (field): `Intrinsic.optimize(...)` / `HotSpotMetaspace.applyAnnotations(...)` sets HotSpot's internal stable `FieldFlags` bit for the field, so C2 can constant-fold non-zero/non-null reads like JDK internal stable fields.
- `@Contended` (field/type): layout padding requires load-time bytecode transformation. Use `intrinsic.bytecode.ClassPatcher.transformClassBytes(byte[])` (or a `ClassFileTransformer`) before defining the class. When HotSpot `RestrictContended` is unlocked (default via `Intrinsic.initialize()`), the pass rewrites `@intrinsic.annotation.Contended` to `@jdk.internal.vm.annotation.Contended` (preserving the contention group `value`) for genuine VM contended layout. On non-HotSpot/non-unlockable JVMs, it falls back to injecting 128-byte synthetic `long` padding fields (same-named groups share a padded block, ungrouped/different groups are separated, **best-effort**, since HotSpot may reorder ordinary fields), and this fallback padding is skipped for Java records, interfaces, annotation types, and static fields.

## More Info

* [DOCS.md](DOCS.md)
* [BENCHMARKS.md](BENCHMARKS.md)
* [CONTRIBUTING.md](CONTRIBUTING.md)

## License

LGPL 3.0 only. Copyright © 2026 ExodusCoder9.

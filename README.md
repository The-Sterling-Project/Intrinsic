# Intrinsic

Fabric mod for Java 25+ that gives mods access to a few JDK internals without runtime `--add-exports` / `--add-modules` flags. It ships a bootstrap-defined `intrinsic.internal.misc.Unsafe` wrapper, helpers for defining hidden classes with VM annotation access, and `IntrinsicFloat8` (8 lane off-heap float SIMD with scalar fallback).

## Features

- Bootstrap-defined `intrinsic.internal.misc.Unsafe` (`@ForceInline` static wrappers over `jdk.internal.misc.Unsafe`).
- `IntrinsicFloat8`: off-heap 8-float `add`/`mul`/`fma` loops via runtime-generated `VectorSupport` classes, with scalar tail/fallback.
- `Intrinsic.defineInJavaBase(...)`: remap a template into `java.lang.invoke` / `java.base` with `ACCESS_VM_ANNOTATIONS` (`@ForceInline`, `@Stable`, `@Contended`).
- `Intrinsic.loadPrivileged(...)` / `definePrivilegedHiddenClass(...)`: define hidden classes through `IMPL_LOOKUP` with VM annotation access.
- No runtime JVM flags needed.

## Start

Add Intrinsic as a dependency in your mod's `fabric.mod.json`:

```json
{
  "depends": {
    "fabricloader": ">=0.20.1",
    "minecraft": "~26.4.1",
    "java": ">=25",
    "intrinsic": "*"
  }
}
```

Define a template class in `java.base` with VM annotation access:

```java
MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(MyTemplate.class);
int result = (int) lookup.findStatic(lookup.lookupClass(), "run", MethodType.methodType(int.class))
        .invokeExact();
```

Compile time edge case: if your template uses `@ForceInline`, `@Stable`, or `@Contended` directly, `javac` needs `--add-exports java.base/jdk.internal.vm.annotation=ALL-UNNAMED`.

Lambdas inside the template are fine. Separate nested/inner helper classes are not name-discoverable as hidden classes (see [DOCS.md](DOCS.md)).

## Standalone Java (Non-Fabric)

The JAR is also a normal Java 25 library. You don't need Fabric Loader, `fabric.mod.json`, or `PreLaunchEntrypoint` for plain Java usage.

Gradle:

```kotlin
dependencies {
    implementation("com.intrinsic:intrinsic:0.1.0")
}
```

For local testing you can also use `mavenLocal()` after `./gradlew publishToMavenLocal --offline`, or use the built JAR directly.

In plain Java, call `Intrinsic.initialize()` yourself before using the APIs. If you call from reflective/dynamic contexts, prefer `Intrinsic.unlockModule(MyClass.class.getModule())` over `Intrinsic.unlock()` because `unlock()` is caller-sensitive.

```java
import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import intrinsic.vector.IntrinsicFloat8;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

Intrinsic.initialize();

long address = Unsafe.allocateMemory(16L);
try {
    Unsafe.putInt(address, 1234);
    int value = Unsafe.getInt(address);
} finally {
    Unsafe.freeMemory(address);
}

IntrinsicFloat8.addLoop(srcA, srcB, dst, count);

MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(MyTemplate.class);
Class<?> hidden = lookup.lookupClass();
```

## JVM Compatibility

| JVM | Behavior |
| --- | --- |
| HotSpot JDK 25-27 | Full support (bootstrap Unsafe, module unlocks, hidden-class VM annotations, `VectorSupport` SIMD when available) |
| Non-HotSpot JVMs (e.g. GraalVM/OpenJ9) | Graceful fallback where possible (guarded init/unlock, scalar `IntrinsicFloat8` when vector setup isn't available) |

## Building

```bash
./gradlew build --offline
```

Regenerate the `Unsafe` wrapper source with `intrinsic.gen.UnsafeWrapperGenerator` (source: `src/generator/java/intrinsic/gen/UnsafeWrapperGenerator.java`, output: `src/main/java/intrinsic/internal/misc/Unsafe.java`). The generator reflects `jdk.internal.misc.Unsafe` and emits the bootstrap wrapper class.

See [DOCS.md](DOCS.md) for more details, or the [wiki](https://github.com/The-Sterling-Project/Intrinsic/wiki).

## License

LGPL-3.0-only. Copyright © 2026 ExodusCoder9.

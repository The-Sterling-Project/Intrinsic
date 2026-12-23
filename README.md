# Intrinsic

A small Java 25 library for accessing normally restricted JDK features (off heap `Unsafe`, `@ForceInline`/`@Stable`/`@Contended` hidden classes, lazy `@Stable` containers, FFM native calls, and SIMD) without runtime `--add-exports`, `--add-modules`, or `--enable-native-access` flags.

For more details , see **[DOCS.md](DOCS.md)**.

## Install

**Fabric** (`fabric.mod.json`):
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

**NeoForge:** Intrinsic ships `META-INF/neoforge.mods.toml` (`lowcodefml`). Because `lowcodefml` has no prelaunch hook, call `Intrinsic.initialize()` before touching `Unsafe` or `IntrinsicFloat8` directly.

**Gradle (JitPack):**
```kotlin
repositories {
    maven("https://jitpack.io")
}

dependencies {
    implementation("com.github.The-Sterling-Project:Intrinsic:v0.2.0")
}
```

For local testing after `./gradlew publishToMavenLocal --offline`, use `mavenLocal()` with `com.intrinsic:intrinsic:0.2.0`.

## Quick Start

```java
Intrinsic.initialize(); // automatic on Fabric preLaunch

// 1. Bootstrap-trusted Unsafe wrapper
long addr = Unsafe.allocateMemory(16L);
Unsafe.putInt(addr, 42);
Unsafe.freeMemory(addr);

// 2. Define a template class in java.base (supports @ForceInline, @Stable, @Contended)
MethodHandle run = Intrinsic.bindStatic(MyTemplate.class, "run");

// 3. Lazy @Stable value
StableInt value = new StableInt();
int x = value.orElseSet(() -> 42);

// 4. Off heap 8 lane float SIMD
IntrinsicFloat8.addLoop(srcA, srcB, dst, count);
```

## Building

```bash
./gradlew build test --offline
```

See [DOCS.md](DOCS.md) for everything else, [CONTRIBUTING.md](CONTRIBUTING.md) for contribution rules, or the [wiki](https://github.com/The-Sterling-Project/Intrinsic/wiki).

## License

LGPL-3.0-only. Copyright © 2026 ExodusCoder9.

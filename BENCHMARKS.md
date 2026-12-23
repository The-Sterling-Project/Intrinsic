# JMH Benchmarks

Benchmarks live in `src/jmh/java/intrinsic/bench/` and are meant to validate the library's hot path claims (thin wrappers, hidden-class/static-final MethodHandle inlining, stable-container read cost, Float8 vector path, native binder overhead).

## Run

Use JDK 25:

```bash
JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew --offline jmh
```

Run a subset:

```bash
JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew --offline jmh -PjmhInclude=Float8Bench
JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew --offline jmh -PjmhInclude=UnsafeBench -PjmhArgs="-prof gc"
JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew --offline jmh -Pjmh.includes=NativeBinderCondyBench -Pjmh.prof=gc
```

The `jmh` task accepts `-Pjmh.includes=<regex>` and `-Pjmh.prof=<profiler>` (in addition to the older `-PjmhInclude`/`-PjmhArgs`). Extra JMH args can be passed with `-PjmhArgs="..."` (e.g. `-prof perfasm:intelSyntax=true`, `-f 1`, `-wi 1`, `-i 2`).

## What to look at

- **UnsafeBench**: `intrinsicUnsafe_*` should be close to `jdkInternalUnsafe_*` (same off-heap loop). Buffer/MemorySegment baselines show alternative APIs.
- **HiddenClassBench**: `hiddenClass_bindStatic_invokeExact` should be close to `plainJava_add` on HotSpot C2 when the handle is `static final` and called with `invokeExact`. `mutableMethodHandle_invokeExact` is a negative control. `hiddenStable_get` vs `plainStaticFinal_get`/`volatile_get` shows stable-read behavior.
- **StableValueBench**: `stableInt_get` / `stableValue_get` / array/map reads should be close to plain/atomic baselines after initialization (steady-state fast path). Do not benchmark first-time initialization in the same method.
- **Float8Bench**: prints `vectorAvailable`/`initError` once. Compare `intrinsicFloat8_*` against `scalarOffHeap_*` and `javaArray_*` for the same size. Use `-PjmhArgs="-prof perfasm:intelSyntax=true"` to confirm vector instructions when available.
- **NativeBindBench**: compares a `NativeIntrinsicBinder.bindMachineCode(...)` handle (static final, invokeExact) against plain Java and a fallback-bound handle. Use perfasm/profilers to inspect call overhead.
- **NativeBinderCondyBench**: `create(...)` result held in a `static final Ops` field so C2 sees a monomorphic `$$AppImpl` receiver, folds `BSM_CLASS_DATA_AT` condy, and inlines through `baseClass.invokeN`. Compare `nativeBinder_create_condy_fallback` vs `plainJava_staticMethod` and `nativeBinder_bind_fallback` (pure dispatch, no FFM transition), and `nativeBinder_create_condy_abs` vs `nativeBinder_bind_abs` (native `abs` downcall). All variants should show ~0 B/op allocation.

## Notes

- Benchmarks call `Intrinsic.initialize()` in setup/static init (Fabric preLaunch does not run).
- `@Fork` includes `--enable-native-access=ALL-UNNAMED` for native/FFM cases; the Gradle `jmh` task also passes required `--add-exports`/`--add-modules` to the JMH runner JVM.
- For inlining/folding evidence, prefer JMH profilers (`perfasm`, `gc`, async-profiler/perf) over raw score-only comparisons.

## Latest Results (HotSpot JDK 25, Compiler Blackholes)

### `StableValueBench` (ops/ns — after bootstrapping `Stable*` directly)

| Benchmark | Before (hidden wrapper) | After (bootstrap direct) | Notes |
| --- | ---: | ---: | --- |
| `stableValue_staticFinal_get` | `1.631` | **`4.237 ± 0.092`** | Matches `plainString_get` (`4.176 ± 0.053`) |
| `stableValue_staticFinal_getAcquire` | `1.557` | **`4.313 ± 0.060`** | Matches/beats `plainString_get` |
| `stableInt_staticFinal_get` | `1.798` | **`2.782 ± 0.616`** | Matches `volatileInt_get` (`2.780 ± 0.457`) |
| `stableInt_staticFinal_getAcquire` | `1.856` | **`3.510 ± 0.446`** | Close to `plainInt_get` (`3.740 ± 0.309`) |
| `stableInt_get` (non-final field) | `1.602` | **`2.343 ± 0.242`** | Matches `atomicInt_get` (`2.491 ± 0.082`) |
| `stableValue_get` (non-final field) | `1.317` | **`1.938 ± 0.025`** | Matches `atomicRef_get` (`1.941 ± 0.080`) |
| `stableIntArray_get` | `1.067` | **`1.461 ± 0.060`** | **+37%** |
| `stableIntMap_getHit` | `0.616` | **`0.810 ± 0.041`** | **+31%** (`int[]` keys + bootstrap direct) |
| `stableIntMap_containsMiss` | `0.217` | `0.268 ± 0.629` | High variance |

### `NativeBinderCondyBench` (avgt, ns/op, JDK 25, `@Fork(3)`, `-prof gc`, no `--add-opens`/`--enable-native-access`)

| Benchmark | Score | Error | Units |
|---|---:|---:|---|
| `plainJava_staticMethod` | 0.484 | ± 0.036 | ns/op |
| `nativeBinder_bind_fallback` | 0.498 | ± 0.041 | ns/op |
| `nativeBinder_create_condy_fallback` | 0.498 | ± 0.031 | ns/op |
| `nativeBinder_bind_abs` | 3.286 | ± 0.947 | ns/op |
| `nativeBinder_create_condy_abs` | 2.434 | ± 0.188 | ns/op |

GC: `gc.alloc.rate.norm` ≈ `10⁻⁵ B/op` (~0 B/op) for all variants; `gc.count` ≈ 0.

### `Float8Bench` (ops/ms — after 2× loop unrolling & offset dedup)

| Benchmark | size=256 | size=4096 | size=65536 |
| --- | ---: | ---: | ---: |
| `intrinsicFloat8_addLoop` | **`59270.703 ± 9179.573`** | `2581.921 ± 1344.993` | **`123.699 ± 30.172`** |
| `javaArray_addLoop` | `65937.354 ± 2544.395` | `5528.484 ± 1078.322` | `172.082 ± 2.239` |
| `scalarOffHeap_addLoop` | `16298.238 ± 947.034` | `1151.757 ± 35.707` | `55.359 ± 5.159` |
| `intrinsicFloat8_fmaLoop` | **`49051.214 ± 4374.571`** | `1291.176 ± 840.157` | **`86.802 ± 2.461`** |
| `scalarOffHeap_fmaLoop` | `13519.311 ± 101.329` | `692.733 ± 33.066` | `43.644 ± 2.516` |
| `intrinsicFloat8_sum` | **`74187.573 ± 8138.610`** | **`5698.084 ± 380.676`** | **`279.948 ± 6.082`** |
| `javaArray_sum` | `12300.193 ± 259.112` | `545.150 ± 40.203` | `34.598 ± 0.257` |
| `scalarOffHeap_sum` | `12430.888 ± 119.016` | `540.664 ± 45.198` | `34.187 ± 0.323` |

### `HiddenClassBench` (ops/ns)

| Benchmark | Score |
| --- | ---: |
| `hiddenClass_bindStatic_invokeExact` | `2.139 ± 0.253` |
| `plainMethodHandle_invokeExact` | `2.141 ± 0.407` |
| `plainJava_add` | `2.343 ± 0.086` |
| `mutableMethodHandle_invokeExact` | `0.499 ± 0.004` |
| `hiddenStable_get` | **`3.659 ± 0.328`** |
| `plainStaticFinal_get` | `3.323 ± 0.864` |
| `volatile_get` | `3.097 ± 0.150` |

### `NativeBindBench` (ops/ns)

| Benchmark | Score | Notes |
| --- | ---: | --- |
| `nativeBinder_missingSymbolFallback` | **`2.352 ± 0.060`** | Matches `plainJava_staticMethod` (`2.369 ± 0.070`) |
| `nativeBinder_bindMachineCode` | `0.144 ± 0.011` | Bench passes `critical = false` (full FFM state transition) |

### `UnsafeBench` (ops/us)

| Benchmark | Score |
| --- | ---: |
| `intrinsicUnsafe_getLongSum` | **`4.516 ± 0.042`** |
| `jdkInternalUnsafe_getLongSum` | `4.621 ± 0.023` |
| `memorySegment_getLongSum` | `4.575 ± 0.047` |
| `directByteBuffer_getLongSum` | `4.294 ± 0.259` |
| `intrinsicUnsafe_putLong` | **`7.443 ± 0.156`** |
| `jdkInternalUnsafe_putLong` | `7.731 ± 0.201` |

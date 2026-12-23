# Intrinsic Docs

A practical guide to every part of Intrinsic `0.3.0` and how it works under the hood.

---

## 1. Setup & Module Unlocking

### How initialization works
When `Intrinsic.initialize()` runs (safe to call more than once), it reads `MethodHandles.Lookup.IMPL_LOOKUP` via `sun.misc.Unsafe` and:

1. Loads `intrinsic.internal.misc.Unsafe` onto the bootstrap classloader (`null`) and unlocks its module.
2. Loads `intrinsic.vector.IntrinsicFloat8` onto the bootstrap classloader and unlocks its module.
3. Unlocks Intrinsic's own module and any other modules in the same module layer.

Each step is guarded so a JVM that blocks one feature won't crash startup.

- **Fabric:** `IntrinsicPreLaunch` runs `Intrinsic.initialize()` automatically during `preLaunch`.
- **NeoForge / Standalone Java:** Call `Intrinsic.initialize()` yourself before using `Unsafe`, `IntrinsicFloat8`, or `Stable*` directly. Other APIs (`Intrinsic.*`, `NativeIntrinsicBinder.*`) trigger it automatically on first use.

### `unlock()` and `unlockModule(Module target)`
- `Intrinsic.unlock()` finds the caller's module with `StackWalker` and calls `unlockModule(...)`.
- `Intrinsic.unlockModule(target)` is safer inside reflection or generated code (and a no-op for `null`). It:
  - Exports and opens `jdk.internal.misc` and `jdk.internal.vm.annotation` from `java.base`.
  - Exports `jdk.internal.classfile.components` from `java.base`.
  - Exports and adds a read edge for `jdk.incubator.vector`, if available — so your own code can use the standard Vector API (`FloatVector`, `IntVector`, etc.) directly without `--add-modules jdk.incubator.vector` at runtime (you still pass it at compile time).
  - For named modules (e.g. NeoForge), adds read edges to the bootstrap unnamed modules holding `Unsafe` and `IntrinsicFloat8`, and enables native access for that module.
  - For unnamed modules, enables native access for all unnamed modules.

---

## 2. Hidden Classes in `java.base`

HotSpot only honors `@ForceInline`, `@Stable`, and `@Contended` on classes loaded with bootstrap/platform privileges. Intrinsic lets you define template classes with those annotations enabled.

### Methods
- **`Intrinsic.defineInJavaBase(Class<?> template)` / `(byte[] classBytes)`**
  Remaps the class (and `$`-nested names with the same prefix) to `java/lang/invoke/<SimpleName>`, rewrites any `intrinsic.annotation.*` mirror annotations to `jdk.internal.vm.annotation.*`, and defines it as a hidden class with VM annotation access. Returns a `MethodHandles.Lookup`, or `null` on failure.
- **`Intrinsic.defineInJavaBaseCached(Class<?> template)`**
  Same as above, backed by a `ClassValue` cache so repeated calls reuse one hidden class instead of creating duplicates in metaspace. Failures are never cached.
- **`Intrinsic.bindStatic(Class<?> template, String name [, MethodType type [, Object... leadingArgs]])`**
  Uses `defineInJavaBaseCached(...)` and returns a `MethodHandle` to a static method (optionally selecting an overload and binding leading arguments). Throws `IntrinsicDefineException` (a subclass of `IllegalStateException`) if definition or binding fails. Store the handle in a `static final` field and call `invokeExact(...)`.
- **`Intrinsic.definePrivilegedHiddenClass(Class<?> host, byte[] classBytes)`**
  Lower-level helper that defines a hidden class in `host`'s own package (no remapping, still rewrites `intrinsic.annotation.*` mirrors).
- **`Intrinsic.loadPrivileged(Class<?> template)`**
  Reads the template's `.class` bytes, calls `definePrivilegedHiddenClass(template, bytes)`, and returns the new `Class<?>`.
- **`Intrinsic.lastDefineError()`**
  Returns the most recent exception/error from any `define*` or `loadPrivileged` call that returned `null`.

### Template caveats
- **Lambdas work** (they stay in the same class via `invokedynamic`).
- **Separate helper inner classes** (like `MyTemplate$Helper`) cannot be looked up by name from a hidden class — pass them explicitly (e.g. as a `MethodHandle`) or keep them as top-level classes.
- **Self class literals (`MyTemplate.class`)** should be avoided inside hidden classes; use `MethodHandles.lookup().lookupClass()` instead.

---

## 3. Compile-Time Annotation Mirrors (`intrinsic.annotation.*`)

Importing `jdk.internal.vm.annotation.*` directly requires `--add-exports java.base/jdk.internal.vm.annotation=ALL-UNNAMED` at compile time.

To avoid that flag, annotate your template with Intrinsic's `CLASS`-retention mirrors instead:
- `@intrinsic.annotation.ForceInline`
- `@intrinsic.annotation.Stable`
- `@intrinsic.annotation.Contended` (optional group name `value`)

During `defineInJavaBase*`, `definePrivilegedHiddenClass`, and `loadPrivileged`, Intrinsic rewrites those descriptors to `jdk.internal.vm.annotation.*` and promotes them to runtime-visible annotations so HotSpot sees them.

---

## 4. `intrinsic.internal.misc.Unsafe`

A bootstrap-loaded wrapper exposing static `@ForceInline` methods and constants mirroring `jdk.internal.misc.Unsafe` (memory allocation/copy/set/free, fences, plain/volatile/opaque/acquire-release/unaligned reads & writes, atomics/CAS, field/array helpers, `park`/`unpark`, etc.).

It is machine-generated by `intrinsic.gen.UnsafeWrapperGenerator` (`src/generator/java/intrinsic/gen/UnsafeWrapperGenerator.java`). Don't hand-edit `Unsafe.java`; re-run the generator if you need to update it for a newer JDK. There is no separate Gradle generator source set — compile and run it manually with JDK 25:

```bash
javac --add-exports java.base/jdk.internal.misc=ALL-UNNAMED \
      --add-exports java.base/jdk.internal.vm.annotation=ALL-UNNAMED \
      -d /tmp/intrinsic-gen src/generator/java/intrinsic/gen/UnsafeWrapperGenerator.java
java --add-exports java.base/jdk.internal.misc=ALL-UNNAMED \
     --add-exports java.base/jdk.internal.vm.annotation=ALL-UNNAMED \
     -cp /tmp/intrinsic-gen intrinsic.gen.UnsafeWrapperGenerator \
     src/main/java/intrinsic/internal/misc/Unsafe.java
```

The generator intentionally skips plain `getReference`/`putReference`, `@CallerSensitive` methods, `forRemoval = true` deprecations, and methods using types other than primitives, `Object`, `Class`, `Field`, `String` (and arrays of those).

---

## 5. Lazy `@Stable` Containers (`intrinsic.stable.*`)

Public classes bootstrapped directly onto the bootstrap classloader (`null`) during `Intrinsic.initialize()` with `@Stable` and `@ForceInline` annotations rewritten to `jdk.internal.vm.annotation.*` — no wrapper `hidden` object or `MethodHandle.invokeExact` indirection on normal calls. (For groups like `StableIntMap`/`StableIntMap$Builder` and `StableIntArray`/`StableFlags`/`ReloadableFlags`, `Intrinsic.initialize()` skips bootstrapping a group if any member was already loaded by the app classloader to prevent `LinkageError` split-brain.)

### Available types
- **Scalars:** `StableInt`, `StableLong`, `StableFloat`, `StableDouble`, `StableBoolean`, `StableValue<T>`
  - Support `get()`, `isSet()`, `setOnce(value)`, `orElseSet(supplier)`, and `getterHandle()` / `asMethodHandle()`.
  - `StableInt` and `StableValue<T>` also expose `getAcquire()` for explicit release-acquire ordering across threads.
- **Arrays & matrix:** `StableIntArray`, `StableLongArray`, `StableFloatArray`, `StableDoubleArray`, `StableObjectArray<T>`, `StableIntMatrix`
  - Support `get(...)`, `isSet(...)`, `setOnce(...)`, `orElseSet(...)`, `length()` (or `rows()`/`cols()`), and `getterHandle()` / `asMethodHandle()`.
- **Maps:**
  - `StableEnumMap<E, V>`: supports `get(key)`, `isSet(key)`, `putOnce(key, value)`, `orElseSet(key, supplier)`, and `getterHandle()` / `asMethodHandle()`.
  - `StableIntMap<V>` and `StableLongMap<V>`: immutable hash maps built via `builder().put(k, v)...freeze()`, with `get(k)`, `containsKey(k)`, and `getterHandle()` / `asMethodHandle()`. Duplicate keys throw immediately in `Builder.put(...)` (`O(1)` lookup via `HashSet`).
- **Flags:**
  - `StableFlags`: immutable snapshot (`of(int...)`, `ofBooleans(boolean...)`, `getInt`, `getBoolean`, `size`).
  - `ReloadableFlags`: `volatile` holder for swapping `StableFlags` snapshots at runtime.
  - Note: `StableFlags` and `ReloadableFlags` do not expose `getterHandle()` / `asMethodHandle()`.

### Thread safety & edge cases
- Sentinel encoding lets you store default values (`0`, `false`, `null`, `-0.0`) without breaking `@Stable` constant folding.
- Writes happen inside `synchronized` slow paths using `jdk.internal.misc.Unsafe.put*Release`.
- **`StableInt` and `StableValue<T>` are fast by default:**
  - `get()` performs a direct `@Stable` field read so HotSpot C2 can constant-fold initialized `static final` containers to plain-field speed. Note that a plain read does **not** emit an acquire barrier on weakly ordered CPUs (ARM64/RISC-V).
  - `getAcquire()` uses `jdk.internal.misc.Unsafe.getLongAcquire` / `getReferenceAcquire` for full JMM release-acquire happens-before semantics (safe publication of non-`final` object fields and unrelated writes made before `setOnce`/`orElseSet`).
- Other `Stable*` containers use typed `Unsafe.get*Acquire` loads on their fast paths (`get`, `isSet`, `orElseSet`) so publication is ordered across threads on all architectures without a standalone `Unsafe.loadFence()`.
- `StableIntMap` and `StableLongMap` use `values[slot] == null` as the empty-slot marker (mapped `null`s use a `NULL` sentinel object), avoiding extra presence bits/arrays.
- Hot methods and fast-path checks (`get`, `getAcquire`, `isSet`, `orElseSet`, `setOnce`, `putOnce`) are `@ForceInline` in the templates; cold `*Slow` / `computeSlow` methods are not.

---

## 6. Off Heap Float SIMD (`intrinsic.vector.IntrinsicFloat8`)

Processes raw off heap `float` memory addresses 8 floats at a time.

### Public API
- `boolean isVectorSupportAvailable()`
- `Throwable initializationError()` — records any failure if setup fell back to scalar.
- `void addLoop(long srcA, long srcB, long dst, int count)`
- `void subLoop(long srcA, long srcB, long dst, int count)`
- `void mulLoop(long srcA, long srcB, long dst, int count)`
- `void minLoop(long srcA, long srcB, long dst, int count)`
- `void maxLoop(long srcA, long srcB, long dst, int count)`
- `void fmaLoop(long srcA, long srcB, long srcC, long dst, int count)`
- `float sum(long src, int count)`

### How it works
In `<clinit>`, `IntrinsicFloat8` only calls `Intrinsic.initialize()` reflectively if loaded on a non-bootstrap classloader (so the bootstrap copy never throws `NoClassDefFoundError` looking up `Intrinsic`). It then generates two classes in `jdk.internal.vm.vector`:
- `Float8Payload` (extends `VectorSupport$Vector`)
- `Float8Ops` (2× unrolled 8-wide vector loops — 16 floats/iter with an 8-wide remainder and scalar tail, plus 2 independent vector accumulators in `sum` — wired via `LambdaMetafactory` to `VectorSupport.load/store/binaryOp/ternaryOp`)

`VECTOR_OP_SUB`, `VECTOR_OP_MIN`, and `VECTOR_OP_MAX` are emitted only when present on the running JDK's `VectorSupport`; missing ops automatically fall back to `@ForceInline` scalar loops.

Do not confuse two different scalar layers:

- **Generated `Float8Ops` scalar tails / `loadImpl` / `storeImpl`** (inside `jdk.internal.vm.vector`) use `jdk.internal.misc.Unsafe.getIntUnaligned` / `putIntUnaligned` plus `Float.intBitsToFloat` / `Float.floatToRawIntBits` conversions for the remaining elements / unaligned vector lanes.
- **Java `scalarAdd` / `scalarSub` / `scalarMul` / `scalarMin` / `scalarMax` / `scalarFma` / `scalarSum` fallbacks** in `IntrinsicFloat8` use `intrinsic.internal.misc.Unsafe.getIntUnaligned` / `putIntUnaligned` with `Float.intBitsToFloat` / `Float.floatToRawIntBits` conversions (and `Math.min`/`max`/`fma`).

Runtime behavior:
- `count <= 0` short-circuits immediately (`return` for loop ops, `0.0f` for `sum`).
- `addLoop`–`maxLoop` and `fmaLoop` perform unsigned buffer-overlap checks (`Long.compareUnsigned` on the address distance vs `count * Float.BYTES`; equal pointers are treated as safe in-place) and fall back to the corresponding Java scalar loop when overlapping or when that vector op is unavailable.
- `AVAILABLE` (`isVectorSupportAvailable()`) is true once `Float8Payload`/`Float8Ops` load and **at least one** of the 7 vector handles binds; individual ops are queried via `hasVectorizedAdd()`, `hasVectorizedSub()`, `hasVectorizedMul()`, `hasVectorizedMin()`, `hasVectorizedMax()`, `hasVectorizedFma()`, and `hasVectorizedSum()`, each checking its own handle.
- `sum` uses `VectorSupport.reductionCoerced` (`useCoercedReduction` / `hasCoercedReduction()`) when available. On JDK 25 JMH (`Float8Bench.intrinsicFloat8_sum`, `-prof gc`, `-p size=4096`) this measured ~0.001 B/op allocation and ~5.9k ops/ms vs ~559 ops/ms for `scalarOffHeap_sum`, so the coerced reduction path is kept. (`-prof perfasm` could not be run in this environment because `perf` and `hsdis` are not installed.)

---

## 7. Zero Flag Native Calls (`intrinsic.nativeaccess.*`)

`NativeIntrinsicBinder` binds Foreign Function & Memory (FFM) downcalls without `--enable-native-access`.

### Binding a static method
```java
class Natives {
    @NativeIntrinsic(symbol = "strlen", critical = true, allowHeapAccess = true, fallback = "fallback")
    static long strlen(MemorySegment s) { return -1; }
    static long fallback(MemorySegment s) { return 0; }
}

MethodHandle strlen = NativeIntrinsicBinder.bind(
        Natives.class,
        "strlen",
        FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
```

- Pass a `MethodType` argument to `bind(owner, name, methodType, descriptor)` when a class has overloaded `@NativeIntrinsic` methods.
- `bind(...)` and `bindMachineCode(...)` return a `MethodHandle` backed by a generated `java.base` hidden trampoline class with a single `@Stable` `TARGET` field and a `@ForceInline` `invoke(...)` method. Store that handle in a `static final` field and call `invokeExact(...)` so C2 can constant-fold and inline it without an interface wrapper.
- If `@NativeIntrinsic(library = "...")` is set to a non-blank name/path, missing libraries or symbols do **not** silently fall back to libc/default lookup — they go straight to your `fallback` (or throw).
- Fallbacks can be `public`, package-private, or `private` static methods.

### Binding an interface
```java
public interface MyNatives {
    @NativeIntrinsic(symbol = "strlen", critical = true, allowHeapAccess = true, fallback = "fb")
    long strlen(MemorySegment s);

    default long lengthOf(byte[] bytes) {
        return strlen(MemorySegment.ofArray(bytes));
    }

    static long fb(MemorySegment s) { return -1; }
}

static final MyNatives NATIVES = NativeIntrinsicBinder.create(MyNatives.class);
```

- Descriptors are derived automatically from the Java signature (`void`, primitives, `MemorySegment`, and primitive arrays when `allowHeapAccess = true`).
- Interface `default` methods continue to work normally.
- Internally, targets sit in a `@Stable` array inside a `java.base` hidden invoker class with `@ForceInline static invokeN(...)` methods, forwarded from a hidden nestmate class implementing your interface via `defineHiddenClassWithClassData` and `BSM_CLASS_DATA_AT` condy constants (no non-constant `TARGETS` array load). `bind(...)` and `bindMachineCode(...)` use a single `@Stable` `TARGET` field trampoline instead. `bindMachineCode` registers its `ExecutableReleaser` against the underlying downcall handle so derived `MethodHandle`s (e.g. `insertArguments`) do not prematurely free the executable page, and POSIX page size is queried dynamically via `Unsafe.pageSize()`.
- If `specInterface` is non-public and `privateLookupIn` fails, `create(...)` throws `IllegalStateException` instead of falling back to `MethodHandles.lookup()`.

### Experimental: `bindMachineCode(...)`
Maps raw machine code bytes into executable memory and returns a downcall handle:
- **POSIX:** `mmap` RW → copy → `mprotect` RX (unmaps on failure).
- **macOS ARM64:** `MAP_JIT` + `pthread_jit_write_protect_np` + `sys_icache_invalidate`.
- **Linux ARM64:** `mprotect` RX + `__clear_cache` when available.
- **Windows:** `VirtualAlloc` + `VirtualProtect` (frees on failure).

If `downcallHandle(...)` or trampoline wrapping fails, the mapped page is freed automatically.

### Rules to remember
- `allowHeapAccess = true` requires `critical = true`.
- `critical = true` pauses safepoints during the native call — use it only for short, bounded kernels.
- `critical = false` `bindMachineCode(...)` handles should remain strongly referenced (for example `static final`) for the duration of any in-flight blocking native call, because the executable page is released by a `Cleaner` when the underlying downcall handle becomes unreachable.
- Primitive array parameters (`int[]`, `float[]`, `byte[]`, etc.) are automatically wrapped via `MemorySegment.ofArray(...)` when the descriptor layout is `ADDRESS` and `allowHeapAccess = true`.
- Binding, fallback, and definition failures throw `NativeBindingException` (a subclass of `IllegalStateException`).

---

## 8. LLVM IR → `@ForceInline` Bytecode Compiler (`intrinsic.llvm.*`)

Compiles a clean scalar subset of modern LLVM IR (`.ll`, opaque pointers, Clang/LLVM 22/23) directly to JVM bytecode via `java.lang.classfile`, runs runtime-aware optimization passes, stamps `@ForceInline`, and defines a bootstrap-privileged hidden class in `java.base`. Supports LLVM 22/23 scalar IR forms used by HyperLane/LlvmToBytecodeCompiler (including `ptrtoaddr`/`ptrtoint`/`inttoptr`, LLVM 23 float literal/cast/attribute forms, and canonicalized `i8` GEP+scale loop shapes).

### Public API
- **`LlvmToBytecodeCompiler.compileC(Path cFile, String functionName, String... extraFlags)`**
  Invokes `clang -O3 -fno-discard-value-names -fno-unroll-loops -fno-vectorize -fno-slp-vectorize -fno-math-errno -fno-trapping-math -fno-builtin-memcpy -fno-builtin-memset -fno-builtin-memmove -MMD -MF <depfile> -S -emit-llvm`, parses and optimizes the IR, defines the hidden class, and caches entries under `~/.cache/intrinsic-llvm/` (v4 layout).
- **`LlvmToBytecodeCompiler.compileIr(String llvmIr, String functionName)`**
  Parses, optimizes, compiles, and binds an LLVM IR function directly to a `MethodHandle`.
- **`LlvmToBytecodeCompiler.compileIrSpecialized(String llvmIr, String functionName, Map<String, IrOperand> constants)`**
  Binds known runtime arguments to constants (`IntConst`, `FloatConst`, `NullPtr`), drops those parameters from the generated method signature, folds dependent expressions into `ldc` constants, and prunes dead branches/blocks.
- **`LlvmToBytecodeCompiler.compileIrBytes(String llvmIr, String functionName)`**
  Returns the raw generated `.class` bytecode without defining a class.
- **`LlvmToBytecodeCompiler.isClangAvailable()`**
  Checks whether `clang` is available on `PATH`.
- **`LlvmIrOptimizer.optimize(IrFunction)` / `specializeAndOptimize(IrFunction, Map<String, IrOperand>)`**
  Runs fixed-point passes (using exact structural equality for convergence): runtime constant specialization, constant folding & algebraic identities, copy propagation, dead-branch pruning & unreachable block elimination, single-incoming `phi` collapse, linear block merging, and pure dead-code elimination (DCE).
- **`HyperLane.tryVectorize(IrFunction)` / `LlvmToBytecodeCompiler.lastHyperLaneReport()`**
  Auto-vectorizer pass wired into `compileC` / `compileIr` / `compileIrSpecialized`. Detects canonical counted off-heap `float` loops (`sum`, `addLoop`, `subLoop`, `mulLoop`, `minLoop`, `maxLoop`, `fmaLoop` — including Clang/LLVM 22/23 `zext nneg` preheader trip counts, `.loopexit` trampoline blocks, canonicalized `i8` GEP+scale forms, and `@llvm.fmuladd.f32`) and lowers them directly to `IntrinsicFloat8`'s 2× unrolled 8-lane `VectorSupport` kernels with zero `MemorySegment` wrapper overhead. `lastHyperLaneReport()` is `ThreadLocal` (default: `Report.skipped("not run")`), so concurrent compilations do not clobber each other's reports.

#### v4 disk cache layout (`~/.cache/intrinsic-llvm/`)
Each key is a SHA-256 hex digest incorporating the `"hyperlane-v4-meta"` / `"hyperlane-v4-dep"` tag, function name, `os.arch`, `clang --version` output, a **7-bit capability mask** (bits 0..6 = `hasVectorizedAdd`, `Sub`, `Mul`, `Min`, `Max`, `Fma`, `Sum`), and extra clang flags. `hyperlane-v4-meta` keys also include the normalized source file path (`cFile`) and working directory (`user.dir`). For dep keys, the normalized (absolute, deduplicated, sorted) `#include` dependency file contents from `clang -MMD -MF` are hashed as well.

Files per key:
- `<key>.class` — generated hidden-class bytecode; when HyperLane matches, the generated entry method dispatches directly to the `@Stable` `IntrinsicFloat8` vector handle via `invokeExact` (no duplicate scalar fallback/overlap guard)
- `<key>.sig` — JVM method descriptor
- `<key>.hl` — matched HyperLane pattern (`sum`, `addLoop`, ..., or empty)
- `<metaKey>.deps` — newline-separated normalized dependency paths for fast meta-key lookup

On cache load, if `<key>.hl` names a pattern that is not currently vectorized on the running JVM, the cache entry is ignored and the function is recompiled.

#### HyperLane safety requirements
- `sum` auto-vectorization requires `reassoc` (or `fast`) on the accumulating `fadd` — pass `-fassociative-math -fno-signed-zeros` to `compileC`; strict IEEE-754 `sum_f32` without them is reported as `vectorized() == false`.
- `llvm.minnum.f32` / `llvm.maxnum.f32` auto-vectorization requires `nnan` on the call; without `nnan`, vectorization is skipped so the scalar `minnum`/`maxnum` lowering preserves LLVM's return-non-NaN semantics.
- Loads and stores must be plain (non-volatile, non-atomic).
- The emitted vectorized entry point dispatches directly to the `@Stable` `IntrinsicFloat8` vector handle via `invokeExact`; `IntrinsicFloat8` performs the unsigned overlap/count checks once and falls back to its scalar path when required.

### Lowering details
- Out-of-SSA `phi` resolution uses the JVM operand stack (safe for simultaneous swap cycles) with critical edge splitting for conditional branches targeting phi-bearing blocks.
- Supports scalar `i1`, `i8`, `i16`, `i32`, `i64`, `float`, `double`, `ptr`, `[N x T]` byte-stride `getelementptr`, Clang/LLVM 22/23 attributes/forms such as `captures(none)`, `nneg`, `noipa`/`nooutline`/`nofreeobj`, `ptrtoaddr`/`ptrtoint`/`inttoptr`, LLVM 23 float literals (`f0x...`, `inf`/`nan`, C99 hex floats) and cast fast-math flags, off-heap `Unsafe` loads/stores (with `load i1` normalized to `0`/`1`), exact IEEE-754 ordered/unordered `fcmp` NaN semantics, `sext`/`zext`/`trunc`/`bitcast`/`sitofp`/`uitofp`/`fptosi`/`fpext`/`fptrunc` (including `uitofp i64 -> float/double` with unsigned long-to-double conversion, and `sext i1 1` producing `-1`), and `@IntrinsicCandidate` intrinsics (`llvm.fma.*`, `llvm.fmuladd.*`, `sqrt`, `fabs`, `minnum`/`maxnum`/`minimum`/`maximum`/`fminimumnum`/`fmaximumnum`, `ctpop`, `ctlz`, `cttz`, `bswap`, `smulh.i64`/`umulh.i64`, unsigned div/rem/cmp).
- Narrow integers (`i1`, `i8`, `i16`, `i32`) are canonically normalized to their exact bit width after arithmetic/shifts/casts; `lshr` masks the shifted value (not the shift count), and `i1` signed folding/extension uses two's-complement (`1` → `-1`).
- `llvm.minnum.f32` / `llvm.maxnum.f32` without `nnan` lower to NaN-exact bytecode that returns the non-NaN operand (and NaN if both operands are NaN).
- `Load` / `Store` lowering distinguishes plain accesses (`get*Unaligned`/`put*Unaligned` + raw-bit float/double conversions and `& 1` masking for `i1`) from non-plain accesses (`isVolatile()` → `Volatile`, `ACQUIRE` → `Acquire`, `RELEASE` → `Release`, `MONOTONIC`/`UNORDERED` → `Opaque`, `ACQ_REL`/`SEQ_CST` → `Volatile`).
- `unreachable` throws `new IllegalStateException("Reached LLVM unreachable")` rather than fabricating a default return value; global symbols (`@global`) are rejected at parse time, quoted identifiers are unquoted/unescaped, and multi-line instructions (`phi`/`call`) are joined before parsing.

### Producing Intrinsic-compatible LLVM IR
When passing `.ll` text to `compileIr` / `compileIrSpecialized` directly (instead of `compileC`), generate it with:
```bash
clang -O3 \
  -fno-discard-value-names \
  -fno-unroll-loops \
  -fno-vectorize -fno-slp-vectorize \
  -fno-math-errno -fno-trapping-math \
  -fno-builtin-memcpy -fno-builtin-memset -fno-builtin-memmove \
  -S -emit-llvm kernel.c -o kernel.ll
```
Keep kernels within the supported IR subset:
- **Types:** `void`, `i1`, `i8`, `i16`, `i32`, `i64`, `float`, `double`, opaque `ptr` (no structs/unions, varargs, or function pointers).
- **Control flow:** `ret`, `br`, `cond br`, `phi`, `unreachable` (no `switch`, `invoke`, or `alloca`).
- **For `HyperLane` auto-vectorization:** use a single counted `for (int i = 0; i < n; i++)` loop over `float*` arrays matching one of:
  - `float sum(const float* a, int n)`
  - `void op(const float* a, const float* b, float* out, int n)` (`+`, `-`, `*`, `minnum`, `maxnum`)
  - `void fma(const float* a, const float* b, const float* c, float* out, int n)` (`a[i] * b[i] + c[i]`)
  - Operand order is strictly checked (e.g. `b[i] - a[i]` and `a[i] * c[i] + b[i]` safely fall back to scalar bytecode instead of miscompiling).

---

## 9. Compatibility Notes

| JVM | Support |
| --- | --- |
| HotSpot JDK 25–27 | Full support (bootstrap `Unsafe`, module unlocks, hidden-class VM annotations, `VectorSupport` SIMD) |
| Non-HotSpot JVMs | Guarded fallbacks where possible (e.g. scalar `IntrinsicFloat8` if `VectorSupport` isn't available) |

On JDK 25 without `--sun-misc-unsafe-memory-access=allow`, reading `IMPL_LOOKUP` prints a one-time warning from `sun.misc.Unsafe::staticFieldBase`. This is expected.

Pass `-Dintrinsic.debug=true` to log internal `Intrinsic.invoke` / `bindStatic` failures to `stderr`.

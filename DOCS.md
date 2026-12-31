# Intrinsic Docs

A practical guide to every part of Intrinsic `0.4.1` and how it works under the hood.

> **Platform note:** Intrinsic targets HotSpot/JDK internals (`jdk.internal.*`, VM structs). It is not a portable Java SE API. Tested/developed against JDK 25+.

## 0. Overview & Architecture

Intrinsic uses a two-stage model:

1. **Bytecode / metadata specialization (load-time or runtime)**
   - `ClassPatcher` / `ContendedPass` rewrites `@intrinsic.annotation.Contended` to `@jdk.internal.vm.annotation.Contended` (preserving contention-group `value`) when HotSpot `RestrictContended` is unlocked, and falls back to synthetic `long` padding only on non-HotSpot/non-unlockable JVMs.
   - `Intrinsic.optimize(...)` / `HotSpotMetaspace.applyAnnotations(...)` applies runtime-supported annotations to already-loaded classes.
   - `BytecodePatcher` runs registered `BytecodePass`es (`MonomorphizePass`, `ScalarReplacePass`), defines a specialized hidden class, and redirects the original method entry points.

2. **HotSpot/JIT metadata & entry-point patching**
   - `@Stable` is applied by patching the field's HotSpot `FieldInfo` stable flag in Metaspace.
   - `@ForceInline` / `@DontInline` are applied by patching `MethodFlags` on the `Method*`.
   - Native/static redirects patch method entry points (`i2i` / `from_interpreted` / `from_compiled`, etc.).

Main entry points:
- `Intrinsic.initialize()` — idempotent bootstrap.
- `Intrinsic.optimize(Class<?>...)` / `optimizePackage(...)` — apply annotations/passes to user classes.
- `NativeIntrinsicBinder.bind(...)` / `create(...)` — FFM/JVMCI native binding.
- `HotSpotVmStructs` / `HotSpotMetaspace` — low-level VM interop.

---

## 1. Setup & Module Unlocking

### How initialization works
When `Intrinsic.initialize()` runs (safe to call more than once), it resolves `MethodHandles.Lookup.IMPL_LOOKUP` via `sun.misc.Unsafe` first, then falls back to a minimal C11 JNI bootstrap (`intrinsic.NativeBootstrap`) when `sun.misc.Unsafe` is denied, missing, or removed (or when `-Dintrinsic.forceNativeBootstrap=true` is set). The native bootstrap uses a bundled prebuilt stub from `/META-INF/native/<os>-<arch>/` when available, can compile `intrinsic_bootstrap.c` with `clang` as a local fallback, and caches the loaded library under `~/.cache/intrinsic-bootstrap/` (falling back to `<java.io.tmpdir>/intrinsic-bootstrap-<user>`, with a temp-directory fallback). It then:

1. Loads `intrinsic.internal.misc.Unsafe` onto the bootstrap classloader (`null`) and unlocks its module (skipped if already loaded on the app classloader).
2. When none of the vector classes or `BOOTSTRAP_EVAL_CLASSES` are loaded on the app classloader, first loads `BOOTSTRAP_EVAL_CLASSES` (`ProfitabilityModel`, `AdaptiveDispatch`, and their nested records/enums) onto the bootstrap classloader, then loads `intrinsic.vector.VectorSupportAbi` (startup-probed `jdk.internal.vm.vector.VectorSupport` ABI adapter), `intrinsic.vector.VectorKernelGenerator`, its nested types, the 9 flat plan records (`ExprNode`, `ScalarBinding`, `ExprKernelSpec`, `SlpNode`, `SlpStorePack`, `SlpKernelSpec`, `Elementwise2DKernelSpec`, `Stencil2DKernelSpec`, `GemmKernelSpec`), the `Vs*Emitter` classes, and all 5 vector classes (`IntrinsicFloat8`, `IntrinsicDouble4`, `IntrinsicLong4`, `IntrinsicInt16`, `IntrinsicInt8`) onto the bootstrap classloader and unlocks their module (skipped as a group if any member of `BOOTSTRAP_EVAL_CLASSES` or the vector classes is already loaded on the app classloader).
3. Loads `intrinsic.stable.*` classes/groups onto the bootstrap classloader (skipping any group with a member already loaded on the app classloader) and unlocks Intrinsic's own module and any other modules in the same module layer.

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

### Required JVM flags (JDK 25+)

From `build.gradle` (source of truth for this repo):

**Compile (`compileJava`. Javadoc uses the same exports as `compileJava`, and `compileJmhJava` omits `jdk.internal.vm.vector`):**
```bash
--add-exports java.base/jdk.internal.misc=ALL-UNNAMED
--add-exports java.base/jdk.internal.vm.annotation=ALL-UNNAMED
--add-exports java.base/jdk.internal.vm.vector=ALL-UNNAMED
--add-exports java.base/jdk.internal.classfile.components=ALL-UNNAMED
```

**Test runtime (`build.gradle` `test` task, with `jdk.internal.vm.ci` and its exports added only when `jmods/jdk.internal.vm.ci.jmod` exists):**
```bash
--add-modules=jdk.incubator.vector,jdk.internal.vm.ci
--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED
--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED
--add-exports=java.base/jdk.internal.vm.vector=ALL-UNNAMED
--add-exports=java.base/jdk.internal.classfile.components=ALL-UNNAMED
--add-exports=jdk.internal.vm.ci/jdk.vm.ci.runtime=ALL-UNNAMED
--add-exports=jdk.internal.vm.ci/jdk.vm.ci.code=ALL-UNNAMED
--add-exports=jdk.internal.vm.ci/jdk.vm.ci.hotspot=ALL-UNNAMED
--add-exports=jdk.internal.vm.ci/jdk.vm.ci.meta=ALL-UNNAMED
--enable-native-access=ALL-UNNAMED
-XX:+UseSerialGC
-Dintrinsic.debug=false
```

---

## 2. Hidden Classes in `java.base`

HotSpot normally honors `@Stable` and `@Contended` on bootstrap/platform-privileged classes. `@ForceInline` is also normally honored there, but Intrinsic can additionally patch `MethodFlags::_misc_force_inline` in place for normal (app-classloader) classes via `Intrinsic.optimize(...)` (see section 9). For ordinary user classes, `Intrinsic.initialize()` unlocks HotSpot `RestrictContended` before user classes load when VM flag access is available, and `intrinsic.bytecode.ClassPatcher.transformClassBytes(...)` rewrites `@intrinsic.annotation.Contended` to the real JDK annotation so HotSpot applies native contended layout/padding for transformed classes. If `RestrictContended` cannot be unlocked (for example non-HotSpot JVMs), `ClassPatcher` falls back to synthetic 128-byte `long` padding (best-effort). `Intrinsic.optimize(...)` / `HotSpotMetaspace.applyAnnotations(...)` can also set HotSpot's internal `FieldInfo` stable flag for fields annotated with `@intrinsic.annotation.Stable`.

### Methods
- **`Intrinsic.defineInJavaBase(Class<?> template)` / `(byte[] classBytes)`**
  Remaps the class (and `$`-nested names with the same prefix) to `java/lang/invoke/<SimpleName>`, rewrites any `intrinsic.annotation.*` mirror annotations to `jdk.internal.vm.annotation.*`, and defines it as a hidden class with VM annotation access. Returns a `MethodHandles.Lookup`, or `null` on failure.
- **`Intrinsic.defineInJavaBaseCached(Class<?> template)`**
  Same as above, backed by a `ClassValue` cache so repeated calls reuse one hidden class instead of creating duplicates in metaspace. Failures are never cached.
- **`Intrinsic.bindStatic(Class<?> template, String name [, MethodType type [, Object... leadingArgs]])`**
  Uses `defineInJavaBaseCached(...)` and returns a `MethodHandle` to a static method (optionally selecting an overload and binding leading arguments). Rejects a `null` template or blank method name with `IllegalArgumentException`. Clears `lastDefineError()` before defining, so a missing template resource produces `IntrinsicDefineException` (a subclass of `IllegalStateException`) with a clean `null` cause rather than a stale thread-local error, definition/binding failures keep their cause. Store the handle in a `static final` field and call `invokeExact(...)`.
- **`Intrinsic.definePrivilegedHiddenClass(Class<?> host, byte[] classBytes)`**
  Lower-level helper that defines a hidden class in `host`'s own package (no remapping, still rewrites `intrinsic.annotation.*` mirrors).
- **`Intrinsic.loadPrivileged(Class<?> template)`**
  Reads the template's `.class` bytes, calls `definePrivilegedHiddenClass(template, bytes)`, and returns the new `Class<?>`.
- **`Intrinsic.lastDefineError()`**
  Returns the most recent exception/error from any `define*` or `loadPrivileged` call that returned `null`, or `null` when the class resource was simply missing.
- **`Intrinsic.optimize(MethodHandles.Lookup lookup, Class<?> clazz)`**
  Calls `optimize(clazz)` and then recursively walks `clazz` and its declared nested classes (`Class.getDeclaredClasses()`), scanning declared static methods annotated with `@IntrinsicOptimize` (or on a `@IntrinsicOptimize`-annotated type) or registered via `Intrinsic.register(...)`, warming and caching their compiled `MethodHandle`s for subsequent `optimizeMethod(...)` calls.
- **`Intrinsic.optimize(Class<?> clazz)`** / **`Intrinsic.optimize(Class<?>... classes)`**
  Calls `initialize()` and then walks each provided class and its declared nested classes recursively (`Class.getDeclaredClasses()`), applying `HotSpotMetaspace.applyAnnotations(...)` to every visited class so supported runtime annotations are applied in place (`@IntrinsicCandidate`, `@ForceInline`/`@DontInline`, `BytecodePatcher` passes for `@Monomorphize`/`@ScalarReplace`, and static `@NativeIntrinsic` method redirect where resolvable). Note that these overloads do not scan `@IntrinsicOptimize` (use `optimize(MethodHandles.Lookup, Class<?>)` for that). `null` entries are skipped, nested-class discovery is guarded against `LinkageError`, and a visited set prevents duplicate work or cycles. It does not alter class loaders.
- **`Intrinsic.optimizePackage(String packagePrefix)`** / **`Intrinsic.optimizePackage(ClassLoader loader, String packagePrefix)`**
  The 1-arg overload starts from `Thread.currentThread().getContextClassLoader()` and falls back to `Intrinsic.class.getClassLoader()` when `null`, the 2-arg overload also falls back to `Intrinsic.class.getClassLoader()` when `loader` is `null`. Scans classpath classes under `packagePrefix` (loaded without forcing initialization), and optimizes classes that declare `@Contended` (type/field, both mirror and JDK), `@Stable` (field, both mirror and JDK), `@ForceInline` (mirror or JDK, method/constructor), `@DontInline` (JDK, method/constructor), `@IntrinsicCandidate` (method/constructor), `@NativeIntrinsic`, or any method matched by `BytecodePatcher.hasApplicablePass(...)` (`@Monomorphize`, `@ScalarReplace`). It also discovers classes with `@IntrinsicOptimize` or registered methods and warms/caches their compiled handles, while only the `Class<?>` / `Class<?>...` `optimize(...)` overloads (without a `MethodHandles.Lookup`) skip `@IntrinsicOptimize` scanning. `HotSpotMetaspace.applyAnnotations(...)` applies method annotations to declared methods only (constructors are not patched). Rejects `null` (`NullPointerException`) and blank (`IllegalArgumentException`) prefixes, and returns the count of top-level matching candidate classes that triggered `optimizeRecursive`.
- **`Intrinsic.explain(Class<?>... classes)`**
  Returns a diagnostic report for the explicitly passed classes and their declared nested classes. It reports active vs inactive/skipped status for supported Intrinsic annotations (`@Stable`, `@Contended`, `@ForceInline`, `@DontInline`, `@IntrinsicCandidate`, `@Monomorphize`, `@ScalarReplace`, `@NativeIntrinsic`), and includes `[BYTECODE->LLVM]` diagnostics from `explainMethod(...)` for static methods annotated with `@IntrinsicOptimize` (or on an `@IntrinsicOptimize` type) or registered via `Intrinsic.register(...)`.

### Template caveats
- **Lambdas work** (they stay in the same class via `invokedynamic`).
- **Separate helper inner classes** (like `MyTemplate$Helper`) cannot be looked up by name from a hidden class — pass them explicitly (e.g. as a `MethodHandle`) or keep them as top-level classes.
- **Self class literals (`MyTemplate.class`)** should be avoided inside hidden classes, use `MethodHandles.lookup().lookupClass()` instead.

---

## 3. Annotations (`intrinsic.annotation.*`)

All Intrinsic annotations are in `intrinsic.annotation` and are runtime-retained (`@Retention(RUNTIME)`) unless stated otherwise.

### Quick reference

| Annotation | Target | Applied when | Key attributes | Purpose |
|---|---|---|---|---|
| `@IntrinsicOptimize` | Method, Type | Runtime bytecode-to-LLVM lowering (`Intrinsic.register`/`registerAll`/`optimizeMethod`, or `Intrinsic.optimize(MethodHandles.Lookup, Class<?>)`) | `value() default ""` (reserved, external C/LLVM IR resource binding via `value` is not yet implemented) | Lowers static primitive/1D-primitive-array Java bytecode to LLVM IR, optimizes it, and compiles/caches a kernel `MethodHandle`. Class-level applies to eligible static methods. |
| `@FastMath` | Method, Type | Lowering-time (`BytecodeToLlvmIrLowerer`) | none | Attaches `reassoc`, `nnan`, and `nsz` fast-math flags to floating-point `fadd`/`fsub`/`fmul`/`fdiv` and `@llvm.fma.*` so reassociation/vector reductions are legal. |
| `@NoAlias` | Parameter | Lowering-time (`BytecodeToLlvmIrLowerer`) | none | Marks a primitive-array/pointer parameter as `noalias` (like C `restrict`) and skips the runtime overlap guard for vectorized loops. |
| `@Stable` | Field | Runtime (`Intrinsic.optimize` / `HotSpotMetaspace.applyAnnotations`) | none | Patches HotSpot `FieldInfo` stable flag so a non-null/non-zero value can be constant-folded after init. |
| `@Contended` | Field, Type | **Load-time bytecode transform** (`ClassPatcher` / `ContendedPass`) | `value() default ""` (contention group) | Rewrites to `@jdk.internal.vm.annotation.Contended` for genuine HotSpot contended layout when `RestrictContended` is unlocked, preserving the contention group `value`. Falls back to injecting 128-byte `long` padding fields on non-HotSpot/non-unlockable JVMs (best-effort, skipped for Java records, interfaces, annotation types, and static fields). |
| `@ForceInline` | Method, Constructor | Runtime (HotSpot `MethodFlags`) | none | Requests HotSpot force-inline. |
| `@DontInline` | Method, Constructor (JDK annotation) | Runtime (HotSpot `MethodFlags`) | n/a (`jdk.internal.vm.annotation.DontInline`) | Prevents inlining, recognized by `applyAnnotations`/opt flows. |
| `@IntrinsicCandidate` | Method, Constructor | Runtime (HotSpot `Method::_intrinsic_id`) | `value() default ""` | Sets/requests a HotSpot vmIntrinsic ID for the method. |
| `@Monomorphize` | Method | Runtime bytecode pass (`MonomorphizePass`, via `BytecodePatcher`) | `maxBranches() default 6`, `forceInlineTargets() default true` | Guarded devirtualization/specialization for virtual/interface call sites. |
| `@Calls` (repeatable, container `@CallsList`) | Method | Hint for `MonomorphizePass` | `owner()`, `method() default ""`, `targets()` | Declares likely receiver targets for a call. |
| `@CallsList` | Method | Container | `value()` (`Calls[]`) | Repeatable container for `@Calls`. |
| `@TypeHint` | Parameter, Method | Hint for `MonomorphizePass` | `value()` (Class[]) | Declares expected concrete receiver types (ordered). |
| `@ScalarReplace` | Method | Runtime bytecode pass (`ScalarReplacePass`, via `BytecodePatcher`) | `types() default {}`, `maxIterations() default 4` | Scalar-replaces provably non-escaping local allocations. |

### Compile-time VM annotation mirrors (no `--add-exports` for `jdk.internal.vm.annotation` at compile time)

Importing `jdk.internal.vm.annotation.*` directly requires compile-time exports. Intrinsic provides mirrors:
- `@intrinsic.annotation.ForceInline` (`RUNTIME`, method/constructor)
- `@intrinsic.annotation.Stable` (`RUNTIME`, field)
- `@intrinsic.annotation.Contended` (`RUNTIME`, field/type, optional group `value`)

`Intrinsic.defineInJavaBase*`, `definePrivilegedHiddenClass`, and `loadPrivileged` rewrite these mirror descriptors to `jdk.internal.vm.annotation.*` and promote them to runtime-visible annotations for HotSpot.

`@ForceInline`/`@Stable` are also readable directly by `Intrinsic.optimize(...)` / `HotSpotMetaspace.applyAnnotations(...)` on normal classes.

### `@Stable`

```java
import intrinsic.annotation.Stable;

class C {
    @Stable int x; // HotSpot stable flag patched at runtime
}
Intrinsic.optimize(C.class);
```

- Works on ordinary loaded classes (runtime Metaspace patching).
- `HotSpotMetaspace.isStableAnnotated(field)` reports the current HotSpot stable bit.

### `@Contended` (load-time layout transform)

Use `ContendedPass.transform(...)` / `ClassPatcher.transformClassBytes(...)` on class bytes **before defining the class** (agent/transformer), or pass already-transformed bytes to your own define path.

```java
import intrinsic.annotation.Contended;

class Padded {
    @Contended("a") volatile long a;
    @Contended("b") volatile long b;
}
```

- **HotSpot native path (default when available):** `Intrinsic.initialize()` unlocks `RestrictContended` early (after Unsafe bootstrap), and `ClassPatcher`/`ContendedPass` rewrites `@intrinsic.annotation.Contended` to `@jdk.internal.vm.annotation.Contended` while preserving the contention group `value`. The transformed class then gets genuine HotSpot contended layout/padding.
- **Fallback only:** when `RestrictContended` cannot be unlocked (for example non-HotSpot JVMs), the pass injects synthetic `long` padding fields (128 bytes before/after) for instance fields. This fallback is skipped for Java records, interfaces, annotation types, and static fields, and it is best-effort because HotSpot may reorder ordinary fields, so it is not equivalent to VM-honored internal `@Contended` layout.

- Layout padding is applied by bytecode transform (`intrinsic.bytecode.ClassPatcher.transformClassBytes(...)` / `ContendedPass`), typically at class-load/transform time.
- **Fallback is best-effort only:** when synthetic padding is used, HotSpot may reorder ordinary fields during layout, so injected padding is not a VM-guaranteed false-sharing barrier like true VM-honored `@Contended` layout.
- `Intrinsic.optimize(...)` does **not** rewrite object layout for already-loaded classes, it only warns when mirror `@intrinsic.annotation.Contended` annotations are present, or when `@jdk.internal.vm.annotation.Contended` is present and `RestrictContended` is not unlocked.

### `@ForceInline` / `@DontInline`

```java
import intrinsic.annotation.ForceInline;

class Hot {
    @ForceInline
    static int add(int a, int b) { return a + b; }
}
Intrinsic.optimize(Hot.class);
```

- `@ForceInline` is Intrinsic's mirror annotation.
- `jdk.internal.vm.annotation.DontInline` is also recognized by `applyAnnotations(...)`.
- Applied by patching HotSpot `MethodFlags` (see section 9).

### `@IntrinsicCandidate`

```java
@IntrinsicCandidate("_bitCount_i")
static int fastPopCount(int x) { return Integer.bitCount(x); }
```

- `value()` names a HotSpot vmIntrinsic (e.g. `_bitCount_i`, `_fmaD`, `_dsqrt`) or an explicit numeric ID.
- Consumed by `HotSpotMetaspace.applyAnnotations(...)`, patches the live `Method::_intrinsic_id` for the declaring class's method.
- No classloader change / no hidden-class definition required.
- Note: `applyAnnotations(...)` iterates declared methods (not constructors).

### `@Monomorphize` (+ `@TypeHint` / `@Calls`)

```java
import intrinsic.annotation.*;

interface Op { int apply(int v); }
static final class OpImpl implements Op { public int apply(int v) { return v + 1; } }

@Monomorphize(maxBranches = 2, forceInlineTargets = true)
static int run(@TypeHint({OpImpl.class}) Op op, int v) {
    return op.apply(v);
}
```

- `maxBranches`: max guarded fast paths before original-call fallback.
- `forceInlineTargets`: best-effort `setForceInline` on resolved direct-call targets.
- `@TypeHint` can be placed on parameters or method, `@Calls` can declare owner/method/targets for specific call sites.
- Pass applies to static methods (see section 10).

### `@ScalarReplace`

```java
import intrinsic.annotation.ScalarReplace;

@ScalarReplace(maxIterations = 4)
static int sum(int v) {
    Box b = new Box(v); // non-escaping
    return b.x;
}
```

- Replaces provably non-escaping local allocations with scalar locals/values.
- `types()` limits replacement to specific types (empty = any provably non-escaping local allocation eligible).
- `maxIterations` repeats when one rewrite exposes another.

## 3b. Java bytecode lowering (`@IntrinsicOptimize`)

`intrinsic.llvm.BytecodeToLlvmIrLowerer` can lower a static Java method's JVM bytecode (parsed with JDK 25 `java.lang.classfile`) into the project's LLVM IR (`LlvmIr` module). The lowered IR is optimized through `LlvmIrOptimizer` (module-level `InlinerPass`, then SROA/Mem2Reg plus the `PassPipelineScheduler` middle-end pipeline over the 21 optimization passes (plus 4 analysis and infrastructure classes: BasicAA, IrPass, IrPassContext, PassPipelineScheduler) in `intrinsic.llvm.pass`) and then compiled by `LlvmToBytecodeCompiler` (HyperLane/LoopNestVectorizer/SlpVectorizer plus `VectorKernelGenerator` SIMD codegen, or scalar hidden-class codegen when not vectorizable).

Supported subset (falls back cleanly when unsupported):
- static methods with primitive or 1D primitive array parameters and primitive/void returns
- primitive locals, constants, arithmetic/bitwise/shift/cast operations, branches, `tableswitch`/`lookupswitch`, returns
- 1D primitive array loads/stores and `arraylength` (heap arrays are passed as typed array objects, accessed via `Unsafe` with array base offsets, and length uses the Lilliput-safe `@llvm.jvm.arraylength` intrinsic)
- direct intrinsics (`Math.{sqrt,abs,min,max,fma,floor,ceil}`, `Integer.bitCount`, `Long.bitCount`, `Float.{floatToRawIntBits,intBitsToFloat}`, `Double.{doubleToRawLongBits,longBitsToDouble}`) and simple static helper lowering/inlining
- unsupported cases (instance methods, objects, exceptions, monitors, allocation, invokedynamic, reference arrays, etc.) return `LowerResult.unsupported(...)` and callers fall back to the original Java method

Programmatic API:
- `Intrinsic.register(Class<?> targetClass, String methodName, MethodType type)` registers a static method for bytecode lowering
- `Intrinsic.registerAll(Class<?> targetClass)` registers all static declared methods on a class
- `Intrinsic.optimizeMethod(MethodHandles.Lookup lookup, Class<?> targetClass, String methodName, MethodType type)` lowers, optimizes, compiles, and caches a method handle (falls back to the original method handle on unsupported/failure)
- `Intrinsic.explainMethod(Class<?> targetClass, String methodName, MethodType type)` returns the HyperLane/optimization diagnostic for the lowered method
- `@intrinsic.annotation.IntrinsicOptimize` marks methods (or types) for bytecode-to-LLVM optimization. Class-level applies to eligible static methods scanned by `Intrinsic.optimize(MethodHandles.Lookup, Class<?>)` and by `optimizePackage(...)`, while the `Class<?>` / `Class<?>...` `optimize(...)` overloads (without a `MethodHandles.Lookup`) do not scan `@IntrinsicOptimize`

### `@FastMath` and `@NoAlias`

- `@intrinsic.annotation.FastMath` (method or class) permits floating-point reassociation for lowered bytecode by attaching `reassoc`, `nnan`, and `nsz` fast-math flags to floating-point `fadd`/`fsub`/`fmul`/`fdiv` and `@llvm.fma.*` calls. This is what allows horizontal reductions such as `sum += a[i]` and dot products to vectorize across SIMD lanes.
- `@intrinsic.annotation.NoAlias` (parameter) promises that a primitive-array or off-heap pointer parameter does not alias other array/pointer arguments (like C `restrict`). When present, lowering sets the parameter `noalias` and skips the runtime overlap guard. When omitted, lowering keeps `noalias` disabled and emits a runtime alias check.

```java
import intrinsic.annotation.FastMath;
import intrinsic.annotation.IntrinsicOptimize;
import intrinsic.annotation.NoAlias;

@IntrinsicOptimize
static final class Kernels {
    @FastMath
    static float dot(@NoAlias float[] a, @NoAlias float[] b, int n) {
        float sum = 0.0f;
        for (int i = 0; i < n; i++) sum += a[i] * b[i];
        return sum;
    }

    static void saxpy(float[] x, float[] y, float[] out, float a, int n) {
        for (int i = 0; i < n; i++) out[i] = a * x[i] + y[i];
    }
}
```

### Heap primitive-array SIMD kernels

Lowered Java primitive-array kernels (for example `float[]`, `double[]`, `int[]`) keep the original Java method signature and are executed through HyperLane/LlvmToBytecodeCompiler hidden-class codegen. Kernels are GC-safe (`Object` array base + `long` byte offset, no raw-address pinning), alias-safe (runtime disjoint guard via reference identity / `IF_ACMPNE` when aliasing is possible, or omitted when `@NoAlias` is proven), and Lilliput-safe for array length (`@llvm.jvm.arraylength`). For heap-array streams, offsets are initialized from `Unsafe.ARRAY_*_BASE_OFFSET + baseOffsetBytes`, load/store uses the array object as the `Object` base (not `null`), and alignment peeling is skipped for heap arrays. When aliasing is possible, the generated kernel falls back to the scalar loop for overlapping cases such as `saxpy(arr, arr, arr, alpha, n)`. `src/main/java` has zero `jdk.incubator.vector` compile-time or runtime dependency and uses `jdk.internal.vm.vector.VectorSupport` directly for SIMD codegen.

## 4. `intrinsic.internal.misc.Unsafe`

A bootstrap-loaded wrapper exposing static `@ForceInline` methods and constants mirroring `jdk.internal.misc.Unsafe` (memory allocation/copy/set/free, fences, plain/volatile/opaque/acquire-release/unaligned reads & writes, atomics/CAS, field/array helpers, `park`/`unpark`, etc.).

It is machine-generated by `intrinsic.gen.UnsafeWrapperGenerator` (`src/generator/java/intrinsic/gen/UnsafeWrapperGenerator.java`). Don't hand-edit `Unsafe.java`, re-run the generator if you need to update it for a newer JDK. There is no separate Gradle generator source set — compile and run it manually with JDK 25:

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
  - `StableEnumMap<E, V>`: supports `get(key)`, `isSet(key)`, `putOnce(key, value)`, `orElseSet(key, supplier)`, and `getterHandle()` / `asMethodHandle()`. Unlike other `Stable*` containers, `get(key)` returns `null` when a key is unset, and `getterHandle()` / `asMethodHandle()` expose `getByOrdinal(int)` (`(int)Object`) rather than `get(E)`.
  - `StableIntMap<V>` and `StableLongMap<V>`: immutable hash maps built via `builder().put(k, v)...freeze()`, with `get(k)`, `containsKey(k)`, and `getterHandle()` / `asMethodHandle()`. Duplicate keys throw immediately in `Builder.put(...)` (`O(1)` lookup via `HashSet`).
- **Flags:**
  - `StableFlags`: immutable snapshot (`of(int...)`, `ofBooleans(boolean...)`, `getInt`, `getBoolean`, `size`).
  - `ReloadableFlags`: `volatile` holder for swapping `StableFlags` snapshots at runtime.
  - Note: `StableFlags` and `ReloadableFlags` do not expose `getterHandle()` / `asMethodHandle()`.

### Thread safety & edge cases
- Sentinel encoding lets you store default values (`0`, `false`, `null`, `-0.0`) without breaking `@Stable` constant folding.
- Writes happen inside `synchronized` slow paths using `jdk.internal.misc.Unsafe.put*Release`, publishing either the value itself (encoded/scalar/reference containers) or a separate `@Stable` presence flag after plain writes to the value fields (`StableDouble`, `StableLong`, `StableDoubleArray`, `StableLongArray`).
- All mutable `Stable*` containers (including `StableInt`, `StableValue<T>`, and the `StableIntArray` wrapped by `StableFlags`) use typed `Unsafe.get*Acquire` loads on their fast paths (`get`, `getAcquire`, `isSet`, `orElseSet`) paired with those `put*Release` stores so publication is ordered across threads on all architectures without a standalone `Unsafe.loadFence()`. By contrast, `StableIntMap` and `StableLongMap` are built once into `@Stable private final` arrays (no `Unsafe`), and `ReloadableFlags` is a `volatile` holder for swapping `StableFlags` snapshots.
- `StableIntMap` and `StableLongMap` use `values[slot] == null` as the empty-slot marker (mapped `null`s use a `NULL` sentinel object), avoiding extra presence bits/arrays.
- Hot methods and fast-path checks (`get`, `getAcquire`, `isSet`, `orElseSet`, `setOnce`, `putOnce`) are `@ForceInline` in the templates, cold `*Slow` / `computeSlow` methods are not.

---

## 6. Off-Heap SIMD Vector Kernels (`intrinsic.vector.*`)

Processes raw off-heap memory addresses using dynamically generated `jdk.internal.vm.vector` classes backed by `VectorSupport` (with automatic sequential scalar fallbacks when an op is unavailable or buffers forward-overlap. `prefixSum*` and `ema*` are unrolled Java `Unsafe` Hillis–Steele/EMA loops that guard on `AVAILABLE` rather than generated `VectorSupport` kernels, while `scalarPrefixSumF32`, `scalarEmaF32`, `scalarPrefixSumF64`, and `scalarEmaF64` intentionally mirror the same unrolled floating-point order without guarding on `AVAILABLE` so tests remain bit-exact).

### Vector classes & public API
- **`IntrinsicFloat8` (8-lane `float`)**: `addLoop`, `subLoop`, `mulLoop`, `minLoop`, `maxLoop`, `fmaLoop`, `axpyLoop`, `scaleLoop`, `sum`, `dotF32`, `minF32`, `maxF32`, `prefixSumF32`, `emaF32`, `loadHeap(Object,long)`, `storeHeap(Object,long,Object)` (plus `hasVectorized*()` capability queries and `isVectorSupportAvailable()` / `initializationError()`).
- **`IntrinsicDouble4` (4-lane `double`)**: `addLoop`, `subLoop`, `mulLoop`, `divLoop`, `minLoop`, `maxLoop`, `fmaLoop`, `axpyLoop`, `scaleLoop`, `sum`, `dot`, `prefixSumF64`, `emaF64`, `loadHeap(Object,long)`, `storeHeap(Object,long,Object)` (with `hasVectorized*()` checks).
- **`IntrinsicInt8` (8-lane `byte` / `int`)**: `dotI8I8`, `dotU8U8`, `dotU8I8`, bias/requantized/strided helpers (`dotI8I8WithBias`, `dotU8I8WithBias`, `dotI8I8Requantized`, `dotI8I8Strided`, `dotU8I8Strided`), scalar load helpers (`loadI8`, `loadU8`, `loadI8Strided`, `loadU8Strided`), `sumI8`, `sumU8`, `sumI32`, `minI32`, `maxI32`, `addI32Loop`, `subI32Loop`, `mulI32Loop`, `prefixSumI32`, `loadHeap(Object,long)`, `storeHeap(Object,long,Object)`. `IntrinsicInt8.LANES = 8`, widened `dotI8I8`/`dotU8U8`/`dotU8I8` load 8 bytes into `Byte8Payload` via `VectorSupport.load` and widen to 8-lane `Int8Payload` via `VectorSupport.convert` (`VECTOR_OP_CAST`/`VECTOR_OP_UCAST`) so C2 emits exact 64-bit widening loads rather than 32-byte `int` loads. Note that `sumI8`, `sumU8`, `dotI8I8Strided`, and `dotU8I8Strided` are currently scalar-only (`hasVectorizedSumI8()` / `hasVectorizedSumU8()` / `hasVectorizedDotStrided()` return `false`).
- **`IntrinsicInt16` (16-lane `short` / `int`)**: `dotI16I16`, `dotU16U16`, `dotU16I16`, bias variants (`dotI16I16WithBias`, `dotU16I16WithBias`), `sumI16`, `sumU16`, `addI16Loop`, `subI16Loop`, `mulI16Loop`, `andI16Loop`, `orI16Loop`, `xorI16Loop`, `loadHeap(Object,long)`, `storeHeap(Object,long,Object)`. Widened `dot*`/`sum*` load 8 shorts into `Short8Payload` via `VectorSupport.load` and widen to `Int8Payload` via `VectorSupport.convert` (`VECTOR_OP_CAST`/`VECTOR_OP_UCAST`).
- **`IntrinsicLong4` (4-lane `long`)**: `sumI64`, `addI64Loop`, `subI64Loop`, `mulI64Loop`, `andI64Loop`, `orI64Loop`, `xorI64Loop`, `prefixSumI64`, `loadHeap(Object,long)`, `storeHeap(Object,long,Object)`.
- **`VectorKernelGenerator`**: Shared bytecode generator for the `VectorSupport` kernel loops above, plus `emitExpressionTreeKernel` (GETV elementwise and reduction kernels), `emitSlpKernel` (straight-line SLP), `emit2DElementwiseKernel` (uses symmetric 4-arg overlap check so in-place 2D buffers fall back to scalar), `emit2DStencilKernel`, `emitTiledGemmKernel` (both SIMD and scalar/tail paths use fused `Math.fma`), directional `overlaps(long addrOut, long addrIn, long bytes)` (`bytes > 0 && addrOut != addrIn && Long.compareUnsigned(addrOut - addrIn, bytes) < 0` so both in-place and backward shifts vectorize while forward hazards fall back to scalar), symmetric 4-arg `overlaps(long aAddr, long aLenBytes, long bAddr, long bLenBytes)` (returns `true` for negative lengths and `false` for zero lengths, matching generated `ExprKernel.overlaps` bytecode), and overflow-safe `requantize(int acc, int bias, int multiplier, int shift, int minVal, int maxVal)`.
- **`VectorSupportAbi`**: Startup-initialized source of truth for `jdk.internal.vm.vector.VectorSupport` ABI shape. It inspects live `VectorSupport` methods once in `<clinit>` (no hardcoded JDK version checks), captures exact `MethodTypeDesc`s for load/store/binary/ternary/reduce/convert/fromBits/compare/blend, resolves lane basic-type codes, and emits the correct lane argument (class constant or BasicType int constant) plus exact `invokestatic` calls for generated kernels. This lets generated kernels adapt across JDK 25/26/27/28/master builds with `VectorSupport` signature drift and fall back cleanly when an op is unavailable. (Note: the public `loadHeap`/`storeHeap` convenience methods on the 5 `Intrinsic*` classes currently call `VectorSupport.load`/`store` directly using the compile-time signature.)
- **`ProfitabilityModel` / `AdaptiveDispatch` (`intrinsic.eval.*`)**: `ProfitabilityModel.HardwareProfile.detect()` detects x86_64 AVX-512 (Linux `/proc/cpuinfo` flags, macOS `sysctl hw.optional.avx512f`, Windows `IsProcessorFeaturePresent(40)` via `java.base` Panama FFM) and selects 32 vector registers with `128.0` B/cycle L1 throughput when AVX-512F is present, otherwise 16 registers and `64.0` B/cycle on AVX2 x86_64, while keeping 32 registers on AArch64. Cache sizes are detected from Linux sysfs, macOS `sysctl` perflevel/L1/L2/L3 keys, and Windows `GetLogicalProcessorInformationEx` (RelationCache, two-call FFM pattern), with safe fallbacks. `evaluateVectorKernel` adds load/store port roofline limits, stream-prefetcher contention scaling for >4 concurrent streams, and dTLB penalties for working sets above 256 KB and 8 MB. `recommendGemmBlockParams(profile, elemBytes, lanes)` derives register blocking (`mr`, `nrVecs`) from the register budget and L1-sized `kc`/`mc`, and `LoopNestVectorizer` uses it for GEMM tile sizing while respecting the generator's fixed micro-kernel bounds. `AdaptiveDispatch` calibrates `System.nanoTime()` overhead once at startup and subtracts it from probe samples. It tracks per-bucket warmup (`TINY`/`MEDIUM`/`LARGE`, `4,096` calls per bucket) and per-bucket Wald SPRT sampling (per-element minimum, `H1: meanV <= 0.90 * meanS`, Welford variance `sigma^2 = max(sS^2 + sV^2, (0.05 * muS)^2)`). Once all three buckets settle — or after one bucket settles and `4,096` additional calls hit an already-settled bucket without visiting the remaining buckets — any still-`UNDECIDED` bucket falls back to the analytical `ProfitabilityModel` decision (`tiny` -> scalar when `breakEvenN > 0`, `medium`/`large` -> vector when the representative size `>= breakEvenN`), then rewires the `MutableCallSite` to a scalar/vector handle or a cutoff guard. Warmup and SPRT probing use an unboxed `MethodHandle` combinator tree (`guardWithTest` + `tryFinally` + `foldArguments` + `dropArguments`) instead of `Object[]` collection/invocation, so probing is zero-GC on the calling thread for any primitive/reference `MethodType`.
- **Bootstrap-registered plan records**: `ExprNode`, `ScalarBinding`, `ExprKernelSpec` (GETV expression trees), `SlpNode`, `SlpStorePack`, `SlpKernelSpec` (straight-line SLP), and `Elementwise2DKernelSpec`, `Stencil2DKernelSpec`, `GemmKernelSpec` (2D/3D loop nests). All are flat, inner-class-free, and registered in `BOOTSTRAP_VECTOR_CLASSES` inside `Intrinsic`.

### How `IntrinsicFloat8` works
In `<clinit>`, `IntrinsicFloat8` only calls `Intrinsic.initialize()` reflectively if loaded on a non-bootstrap classloader (so the bootstrap copy never throws `NoClassDefFoundError` looking up `Intrinsic`). It then generates three classes in `jdk.internal.vm.vector`:
- `Float8Payload` (extends `VectorSupport$Vector`)
- `Float8MaskPayload` (extends `VectorSupport$VectorMask`)
- `Float8Ops` (dynamically unrolled 8-wide vector loops — unroll factor chosen via `ProfitabilityModel.recommendedUnroll(...)`, defaulting to 2× with an 8-wide remainder and scalar tail, plus independent vector accumulators in `sum` — wired via `LambdaMetafactory` to `VectorSupport.load/store/binaryOp/ternaryOp`)

`VECTOR_OP_SUB`, `VECTOR_OP_MIN`, and `VECTOR_OP_MAX` are emitted only when present on the running JDK's `VectorSupport`, missing ops automatically fall back to `@ForceInline` scalar loops.

Do not confuse two different scalar layers:

- **Generated `Float8Ops` scalar tails / `loadImpl` / `storeImpl`** (inside `jdk.internal.vm.vector`) use `jdk.internal.misc.Unsafe.getIntUnaligned` / `putIntUnaligned` plus `Float.intBitsToFloat` / `Float.floatToRawIntBits` conversions for the remaining elements / unaligned vector lanes.
- **Java `scalarAdd` / `scalarSub` / `scalarMul` / `scalarMin` / `scalarMax` / `scalarFma` / `scalarSum` fallbacks** in `IntrinsicFloat8` use `intrinsic.internal.misc.Unsafe.getIntUnaligned` / `putIntUnaligned` with `Float.intBitsToFloat` / `Float.floatToRawIntBits` conversions (and `Math.min`/`max`/`fma`).

Runtime behavior:
- `count <= 0` short-circuits immediately (`return` for loop ops, `0.0f` for `sum`).
- `addLoop`–`maxLoop`, `fmaLoop`, `axpyLoop`, and `scaleLoop` perform unsigned buffer-overlap checks (`Long.compareUnsigned` on the address distance vs `count * Float.BYTES`, equal pointers are treated as safe in-place) and fall back to the corresponding Java scalar loop when overlapping or when that vector op is unavailable.
- `AVAILABLE` (`isVectorSupportAvailable()`) is true once `Float8Payload`/`Float8Ops` load and **at least one** of the 12 vector handles binds, individual ops are queried via `hasVectorizedAdd()`, `hasVectorizedSub()`, `hasVectorizedMul()`, `hasVectorizedMin()`, `hasVectorizedMax()`, `hasVectorizedFma()`, `hasVectorizedSum()`, `hasVectorizedDot()`, `hasVectorizedAxpy()`, `hasVectorizedScale()`, `hasVectorizedMinF32()`, and `hasVectorizedMaxF32()`, each checking its own handle.
- `sum` uses `VectorSupport.reductionCoerced` (`useCoercedReduction` / `hasCoercedReduction()`) when available. On JDK 25 (`IntrinsicBenchmarkRunner`, `n = 16384`), `IntrinsicFloat8.sum` reaches **`80.63 GB/s`** (`8.89×` vs scalar), `IntrinsicFloat8.dotF32` reaches **`118.74 GB/s`** (`6.78×`), and `IntrinsicFloat8.fmaLoop` reaches **`124.16 GB/s`** (`2.35×`).
- All reduction/dot loops (`sum*`, `dot*`, `min*`, `max*`) emit a single clean counted vector loop (no nested outer strip-mining around live vector `Phi`s) and initialize every vector accumulator via `VectorSupport.fromBitsCoerced` with `MODE_BROADCAST`. Generated `static final int` constant fields omit `@Stable` because HotSpot's `ciField` does not fold zero-valued `@Stable` fields (`MODE_BROADCAST == 0`) to `ConI`, which would otherwise prevent `fromBitsCoerced` intrinsification. Streaming loops (`add*`, `sub*`, `mul*`, `fma*`, `axpy*`, `scale*`) retain L1d strip-mining since they carry no live vector `Phi`s across iterations.

---

## 7. Zero Flag Native Calls (`intrinsic.nativeaccess.*`)

`NativeIntrinsicBinder` binds Foreign Function & Memory (FFM) downcalls without `--enable-native-access`.

### Direct static method redirect (zero MethodHandle boilerplate)
```java
class NativeMath {
    @NativeIntrinsic(c = "int fast_calc(int a, int b) { return a * 10 + b; }", symbol = "fast_calc")
    static int fastCalc(int a, int b) {
        return -999; // plain Java fallback
    }
}

Intrinsic.optimize(NativeMath.class); // bind + java.base bridge + metaspace redirect
int r = NativeMath.fastCalc(4, 2);    // 42 when native bind succeeds, else -999 fallback
```

- `Intrinsic.optimize(...)` / `HotSpotMetaspace.applyAnnotations(...)` detects static `@NativeIntrinsic` methods, binds the native target via `NativeIntrinsicBinder` (source or symbol/library mode), generates a java.base hidden `@ForceInline` bridge with a `@Stable MethodHandle` target, and redirects the original method's interpreter/C1/C2 entry points to that bridge.
- The original method is marked `@DontInline` so C2 does not inline the stale Java fallback body.
- If binding/compilation fails, the original Java method body is left intact (no crash).

### Binding a static method handle manually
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

### Inline/file C or C++ source
`@NativeIntrinsic` can also carry C/C++ source directly:

```java
interface MathKernels {
    @NativeIntrinsic(
            c = "int add_mul(int a, int b, int c) { return a * b + c; }",
            symbol = "add_mul",
            fallback = "fallback")
    int addMul(int a, int b, int c);

    static int fallback(int a, int b, int c) { return a * b + c; }
}

MathKernels kernels = NativeIntrinsicBinder.create(MathKernels.class);
```

- Supported source attributes: `c`, `cpp`, `file`, `flags`.
- When source mode is used, the binder derives the `FunctionDescriptor` from the Java method signature automatically, so `bind(owner, "methodName")` works without a manual descriptor.
- Source binding routes through `JvmciNativeInstaller.installOrBindC(...)` / `installOrBindCpp(...)`, which compiles a shared library with `clang` and binds the symbol via the FFM downcall path honoring the annotation's `critical()` and `allowHeapAccess()` options.
- If clang is unavailable or compilation fails, the annotation `fallback()` method is used (or a `NativeBindingException` is thrown when no fallback is present).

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
- Internally, targets (including source-mode bindings, without an extra trampoline layer) sit directly in a `@Stable` `TARGETS` array inside a `java.base` hidden invoker class with `@ForceInline static invokeN(...)` methods (which index `TARGETS[i]`), forwarded from a hidden nestmate class implementing your interface via `defineHiddenClassWithClassData` and `BSM_CLASS_DATA_AT` condy constants (loading `invokers[i]`). `bind(...)` and `bindMachineCode(...)` use a single `@Stable` `TARGET` field trampoline instead. `bindMachineCode` registers its `ExecutableReleaser` with `Cleaner` against a dedicated `Object` token pinned in a `@Stable` `TOKEN` field with `Reference.reachabilityFence(TOKEN)` inside the generated trampoline class so executable pages cannot be freed during a call, and POSIX page size is queried dynamically via `Unsafe.pageSize()`.
- If `specInterface` is non-public and `privateLookupIn` fails, `create(...)` throws `NativeBindingException` (a subclass of `IllegalStateException`) instead of falling back to `MethodHandles.lookup()`. (For public exported interfaces that Intrinsic's module can read, it falls back to `MethodHandles.lookup()`.)

### Experimental: `bindMachineCode(...)`
Maps raw machine code bytes into executable memory and returns a downcall handle:
- **POSIX:** `mmap` RW → copy → `mprotect` RX (unmaps on failure).
- **macOS ARM64:** `MAP_JIT` + `pthread_jit_write_protect_np` + `sys_icache_invalidate`.
- **Linux ARM64:** `mprotect` RX + `__clear_cache` (throws `IllegalStateException` if `__clear_cache` cannot be resolved).
- **Windows:** `VirtualAlloc` + `VirtualProtect` (frees on failure).

If `downcallHandle(...)` or trampoline wrapping fails, the mapped page is freed automatically.

### Rules to remember
- `allowHeapAccess = true` requires `critical = true`.
- `critical = true` pauses safepoints during the native call — use it only for short, bounded kernels.
- `critical = false` `bindMachineCode(...)` handles should remain strongly referenced (for example `static final`) for the duration of any in-flight blocking native call, because the executable page is released by a `Cleaner` when the underlying downcall handle becomes unreachable.
- Primitive array parameters (`int[]`, `float[]`, `byte[]`, etc.) are automatically wrapped via `MemorySegment.ofArray(...)` when the descriptor layout is `ADDRESS` and `allowHeapAccess = true`.
- When a fallback is present, binding/fallback failures throw `NativeBindingException` (a subclass of `IllegalStateException`). When no fallback is specified, `bind(...)` rethrows `RuntimeException` directly (e.g. `IllegalStateException` when a symbol is missing) and wraps checked/linkage failures in `NativeBindingException`.

### `JvmciNativeInstaller` (JDK 25/26 JVMCI, optional)

`intrinsic.jvmci.JvmciNativeInstaller` is a reflection-only JVMCI helper for installing raw machine-code blobs into HotSpot's code cache as `HotSpotCompiledNmethod` (when a `javaMethod` is resolved and the constructor is available) or `HotSpotCompiledCode` (non-nmethod). It has no compile-time `jdk.vm.ci.*` references.

- `isAvailable()` is true only when the `jdk.internal.vm.ci` module is present, `EnableJVMCI` is enabled/usable (the static initializer attempts to enable `EnableJVMCI` or `EnableJVMCIProduct` via `Unsafe.putByte` when accessible), and JVMCI runtime initialization succeeds.
- `installOrBindC(...)` / `installOrBindCpp(...)` (and `bindSharedLibraryC(...)` / `bindSharedLibraryCpp(...)`) compile C/C++ source with clang into a shared library and bind the requested symbol via FFM `Linker.nativeLinker().downcallHandle(...)` with the requested `critical()` / `allowHeapAccess()` options. `installC(...)` / `installCpp(...)` / `installSymbolAddress(...)` attempt direct JVMCI code blob installation, `compileSharedLibrary(...)` returns the compiled platform shared-library path (`System.mapLibraryName(...)`, e.g. `.so`, `.dylib`, or `.dll`).
- Function names are validated as C identifiers, ELF symbol lookups require a defined `STT_FUNC`/`STT_NOTYPE` symbol with bounds-checked section offsets and relocation-free code, `-fno-plt` is only passed on Linux/ELF, and temporary `native.{c,cpp}` source files are deleted after compilation.
- Direct `.text` extraction is supported for simple Linux x86-64 C/C++ stubs (clang object -> relocation-free ELF symbol section -> JVMCI code blob), with no whole-`.text` fallback.

---

## 8. LLVM IR → `@ForceInline` Bytecode Compiler (`intrinsic.llvm.*`)

Compiles a clean scalar subset of modern LLVM IR (`.ll`, opaque pointers, Clang/LLVM 22/23) directly to JVM bytecode via `java.lang.classfile`, runs runtime-aware optimization passes, stamps `@ForceInline`, and defines a bootstrap-privileged hidden class in `java.base`. Supports LLVM 22/23 scalar IR forms used by HyperLane/LlvmToBytecodeCompiler (including `ptrtoaddr`/`ptrtoint`/`inttoptr`, LLVM 23 float literal/cast/attribute forms, and canonicalized `i8` GEP+scale loop shapes).

### Public API
- **`LlvmToBytecodeCompiler.compileC(Path cFile, String functionName, String... extraFlags)`**
  Invokes `clang -O3 -fno-discard-value-names -fno-unroll-loops -fno-vectorize -fno-slp-vectorize -fno-math-errno -fno-trapping-math -fno-builtin-memcpy -fno-builtin-memset -fno-builtin-memmove -MMD -MF <depfile> -S -emit-llvm` (plus `-ffreestanding -fno-builtin` on Windows), parses and optimizes the IR, defines the hidden class, and caches entries under `~/.cache/intrinsic-llvm/` (v5 layout, dynamic-spec `getv*`/`slp*`/`elem2D*`/`stencil2D*`/`gemm*` kernels are not persisted to disk).
- **`LlvmToBytecodeCompiler.compileIr(String llvmIr, String functionName)`**
  Parses, optimizes, compiles, and binds an LLVM IR function directly to a `MethodHandle`.
- **`LlvmToBytecodeCompiler.compileIrSpecialized(String llvmIr, String functionName, Map<String, LlvmIr.IrOperand> constants)`**
  Binds known runtime arguments to constants (`LlvmIr.IntConst`, `LlvmIr.FloatConst`, `LlvmIr.NullPtr`), drops those parameters from the generated method signature, folds dependent expressions into `ldc` constants, and prunes dead branches/blocks. (`IrOperand`/`Var`/`IntConst`/`FloatConst`/`NullPtr` are nested types in `LlvmIr`.)
- **`LlvmToBytecodeCompiler.compileIrResource(Class<?> owner, String resourcePath, String functionName)`** / **`compileIrResourceSpecialized(Class<?> owner, String resourcePath, String functionName, Map<String, LlvmIr.IrOperand> constants)`**
  Reads a UTF-8 `.ll` resource from `owner.getResourceAsStream(resourcePath)` (leading-slash and class-relative paths both work) and delegates to `compileIr(...)` / `compileIrSpecialized(...)`. This path has zero `clang` dependency at runtime, making it the right choice for shipping precompiled kernels inside a mod JAR.
- **`LlvmToBytecodeCompiler.explainIr(String llvmIr, String functionName)`** / **`explainIrResource(Class<?> owner, String resourcePath, String functionName)`**
  Parse, optimize, and run `HyperLane.tryVectorize(...)` without defining a class, returning a clear multi-line diagnostic (`VECTORIZED`/`SCALAR`, pattern, lanes, alias-check status, reason, and a suggested fix when scalar). Missing resources, parse failures, and missing function names return a clear diagnostic string (including available defined function names when a function is missing). The diagnostic call preserves the previous `lastHyperLaneReport()` value.
- **Fallback overloads:** `compileIr(String llvmIr, String functionName, MethodHandle fallback)`, `compileIrSpecialized(String llvmIr, String functionName, Map<String, IrOperand> constants, MethodHandle fallback)`, `compileIrResource(Class<?> owner, String resourcePath, String functionName, MethodHandle fallback)`, and `compileC(Path cFile, String functionName, MethodHandle fallback, String... extraFlags)`
  Validate a non-null `fallback`, try the primary compile/bind path, and return `fallback` when compilation, resource lookup, hidden-class binding, or signature verification fails (signature mismatch also falls back so `invokeExact` call sites stay safe). `VirtualMachineError` is rethrown. Enable `-Dintrinsic.debug=true` to log the fallback reason and the formatted HyperLane vectorization explanation.
- **`LlvmToBytecodeCompiler.compileIrBytes(String llvmIr, String functionName)`**
  Returns the raw generated `.class` bytecode without defining a class (runs `HyperLane.tryVectorize` and updates `lastHyperLaneReport()`).
- **`LlvmToBytecodeCompiler.isClangAvailable()`**
  Checks whether `clang` is available on `PATH`.
- **`LlvmIrOptimizer.optimize(IrFunction)` / `specializeAndOptimize(IrFunction, Map<String, IrOperand>)` / `optimizeModule(IrModule, ...)`**
  `InlinerPass` runs first at module level (before per-function optimization and `HyperLane`) to inline non-recursive/noinline-safe helper calls using `ProfitabilityModel.shouldInlineCallSite(...)` (pure primitive heuristic: specialized post-SCCP/fold/CFG-simplify cost, caller size cap, loop-depth multiplier, constant-arg/pruned-branch/alloca-promotion savings, and `alwaysInline`/`inlineHint`/`noInline` flags). It performs call-site constant specialization analysis, splits caller blocks at inline sites, rewrites phi predecessor labels to continuation blocks, hoists cloned allocas to the caller entry, merges multi-return values with a phi, and materializes call-dest substitutions. The optimizer then runs `SroaPass` to split non-escaping local aggregate `alloca`s (structs/fixed arrays accessed through constant offsets) into scalar `alloca`s, then runs `Mem2RegPass` to promote non-escaped `alloca`/`load`/`store` slots into SSA with `phi` nodes (fixed-width LLVM vectors are scalarized during parsing by `VectorScalarizerPass` in `LlvmIrParser`). After that, `PassPipelineScheduler.run(...)` drives the scheduled middle-end pipeline (priority worklist with empirical dirty-flag fixpoint wake-ups, cached `FunctionProfile` precondition gates, and anti-oscillation state guards).

  **Optimization passes in `intrinsic.llvm.pass` (21 pass classes) plus analysis/infra:**
  - `InlinerPass` — module-level call inlining / constant specialization (runs before per-function optimization).
  - `SroaPass` — scalar replacement of non-escaping aggregate allocas.
  - `Mem2RegPass` — promotes memory to SSA (`phi` insertion).
  - `VectorScalarizerPass` — scalarizes fixed-width LLVM vectors during parsing (used by `LlvmIrParser`).
  - `SccpPass` — Wegman–Zadeck sparse conditional constant propagation across executable CFG edges and `IrPhi` nodes, folding constant branches into unconditional `br`.
  - `FoldAndPropagatePass` — constant folding, algebraic identities, and copy propagation.
  - `CorrelatedValuePropagationPass` — dominator/edge-based signed and unsigned integer range propagation (`LazyValueInfo`-style), folding dominated `icmp`/`select`, narrowing non-negative `sdiv`/`srem` to `udiv`/`urem` and `sext` to `zext`, and canonicalizing non-negative signed comparisons to unsigned predicates.
  - `InstCombinePass` — bounded fixpoint instruction combining for cast chains, arithmetic/bitwise/shift identities, select simplifications, and icmp/fcmp canonicalization.
  - `JumpThreadingPass` — per-predecessor edge evaluation of `phi`s, pure instructions, and implied branch facts, redirecting threadable `CondBr`/`Switch` edges directly or through a bounded `.thread` clone while respecting SSA dominance and natural loop headers.
  - `CfgSimplifyPass` — dead-branch pruning, unreachable block elimination, single-incoming `phi` collapse, and linear block merging.
  - `LoopRotatePass` — rotates header-tested natural loops into bottom-tested latch-exiting form.
  - `IndVarSimplifyPass` — canonicalizes countdown and non-zero-start induction variables to `0 .. tripCount` and widens `i32` induction variables to `i64` to eliminate per-iteration `sext`/`zext` casts inside loops.
  - `LicmAndUnswitchPass` — backed by `BasicAA` (underlying-object/offset alias analysis), hoists loop-invariant pure expressions and `NO_ALIAS` loads to dedicated preheaders and unswitches loop-invariant conditional branches.
  - `LoopUnrollPass` — fully unrolls small constant-trip-count innermost natural loops (canonical latch-exiting form, exact trip count computed by step-by-step simulation with `evalICmp`, no in-loop `alloca`s), cloning iterations with fresh SSA/label mappings, rewriting header phis, redirecting the preheader and final latch to the exit, fixing exit phis and loop-defined live-out uses, then letting fold/CFG simplify/SLP pack the straight-line result. Profitability is gated by `ProfitabilityModel.shouldFullUnrollLoop(...)` (pure primitive heuristic: trip-count cap, body/caller growth budget, nested-loop rejection, higher memory-loop budget to expose SLP).
  - `ReassociatePass` — expression reassociation and canonicalization.
  - `EarlyCsePass` — dominator-scoped common subexpression elimination.
  - `GvnPass` — dominator-tree global value numbering with scoped congruence leaders, phi congruence collapse, and `BasicAA`-guarded dominated load forwarding across CFG paths.
  - `DseAndStoreForwardPass` — intra-block store-to-load and load-to-load forwarding plus dead-store elimination using `BasicAA`, with exit-dead store removal for non-escaping local allocas.
  - `LoopIdiomPass` — popcount / shift-until-zero recognition when the preheader branch is safely validated.
  - `AdcePass` — aggressive dead code elimination using post-dominance control dependence to remove dead instructions, unused `phi` cycles, and completely dead loops.
  - `DeadCodeEliminationPass` — pure DCE cleanup.

  **Analysis/infra:** `BasicAA` (alias analysis used by LICM/GVN/DSE/store-forward), `PassPipelineScheduler` (scheduled worklist/fixpoint driver), `IrPass`/`IrPassContext` (pass interfaces/context).
- **`HyperLane.tryVectorize(IrFunction)` / `LlvmToBytecodeCompiler.lastHyperLaneReport()`**
  Auto-vectorizer pass wired into `compileC` / `compileIr` / `compileIrSpecialized` / `compileIrBytes`. Detects canonical counted off-heap loops across all 5 vector classes (`IntrinsicFloat8`, `IntrinsicDouble4`, `IntrinsicInt8`, `IntrinsicInt16`, `IntrinsicLong4` — 50+ patterns including `sum*`, `dot*`, `axpy*`, `scale*`, `min*`/`max*`, `divF64Loop`, `fma*`, bitwise `and`/`or`/`xor` loops, and biased `int8`/`int16` dots). When no single guarded self-loop matches, `HyperLane` also routes functions through:
  - **`LoopNestVectorizer` (2D / 3D loop nests)**: Recognizes nested counted loops via dominator analysis for 2D matrix elementwise/FMA expressions (`elem2D*`, flattening to a single 1D pass when all leading dimensions equal `cols`), 2D spatial stencils (`stencil2D*`, FMA across neighbor taps with odd-width scalar tails), and cache-tiled GEMM (`gemm*`, both `i-j-k` and `i-k-j` orders, `C += A * B` and `C = A * B`, with `kc`/`mc` tile sizing and register blocking selected by `ProfitabilityModel.recommendGemmBlockParams(...)` from the detected hardware profile and L1 budget, while respecting the current fixed `4 × 2W` generator micro-kernel, plus runtime overlap guards).
  - **`GETV` expression-tree reductions (`getvReduce`)**: Recognizes arbitrary single-accumulator `sum(expr(i))`, `min(expr(i))`, and `max(expr(i))` reductions over `F32`, `F64`, `I32`, and `I64` using LLVM's `RecurrenceDescriptor` rules (`fadd` requires `reassoc`, FP `minnum`/`maxnum`/`fminimumnum`/`fmaximumnum`/`minimumnum`/`maximumnum` require `nnan` while `llvm.minimum.*`/`llvm.maximum.*` do not, integer `add`/`min`/`max` require no fast-math flags), sets `needsAliasCheck = false`, supports LICM preheader scalar bindings and if-converted predicates, and emits a single counted vector loop (`fromBitsCoerced` accumulator init -> unrolled vector body -> `1×` vector loop -> `VectorSupport.reductionCoerced` -> scalar tail) so C2 scalarizes all accumulators directly into YMM registers.
  - **`SlpVectorizer` (straight-line SLP)**: Packs loop-free basic blocks into 128-bit/256-bit SIMD (`slp*`) via adjacent store packs (`W = 8, 4` for `F32`/`I32`, `W = 4` for `F64`/`I64`), nested per-lane horizontal reductions (e.g. 4×4 matrix-vector multiply), and standalone horizontal reduction returns (`+`, `*`, `min`, `max`), gated by both `ProfitabilityModel.OpClass.SLP_PACK` and `ProfitabilityModel.evaluateSlpBlock(...)` (requiring at least a `1.25×` estimated speedup after fixed call/unbox, alias-guard/gather, and horizontal-shuffle costs so tiny 4-lane blocks stay scalar while multi-op 8-lane blocks vectorize). Partial 4-lane `F32`/`I32` loads/stores read/write strictly 16 bytes, and all loads/compute run before stores so aliased/in-place straight-line buffers stay safe.
  Scalar-only `IntrinsicInt8` methods (`sumI8`, `sumU8`, `dotI8I8Strided`, `dotU8I8Strided`) are gated behind capability checks returning `false` so they are never falsely reported as vectorized. `lastHyperLaneReport()` is `ThreadLocal` (default: `Report.skipped("not run")`).

#### v5 disk cache layout (`~/.cache/intrinsic-llvm/`)
Each key is a SHA-256 hex digest incorporating the `"hyperlane-v5-meta"` / `"hyperlane-v5-dep"` tag, function name, `os.arch`, `clang --version` output, a **58-bit `long` capability mask** (bits 0..57 covering `IntrinsicFloat8`, `IntrinsicInt8`, `IntrinsicDouble4`, `IntrinsicLong4`, and `IntrinsicInt16`, including per-class `isVectorSupportAvailable()` flags in bits 53..57), and extra clang flags. `hyperlane-v5-meta` keys also include the source file contents, normalized source file path (`cFile`), and working directory (`user.dir`). For dep keys, the normalized (absolute, deduplicated, sorted) `#include` dependency file contents from `clang -MMD -MF` are hashed as well. Dynamic-spec kernels (`getv*`, `slp*`, `elem2D*`, `stencil2D*`, `gemm*`) are skipped when writing to disk cache because their generated `VEC` handles cannot be reconstructed from a pattern name alone.

Files per key:
- `<key>.class` — generated hidden-class bytecode, when HyperLane matches with `needsAliasCheck == true`, `emitVectorDispatchWithAliasGuard(...)` emits an unsigned overlap guard plus an embedded scalar fallback copy of `fn`
- `<key>.sig` — JVM method descriptor
- `<key>.hl` — matched HyperLane pattern (appended with `:checked` when `needsAliasCheck` is true), or empty
- `<metaKey>.deps` — newline-separated normalized dependency paths for fast meta-key lookup

On cache load, if `<key>.hl` names a pattern that is not currently vectorized on the running JVM, the cache entry is ignored and the function is recompiled.

#### HyperLane safety requirements
- `sum` auto-vectorization requires `reassoc` (or `fast`) on the accumulating `fadd` — pass `-fassociative-math -fno-signed-zeros` to `compileC`, strict IEEE-754 `sum_f32` without them is reported as `vectorized() == false`.
- `llvm.minnum.f32` / `llvm.maxnum.f32` / `fminimumnum` / `fmaximumnum` and `fcmp`+`select` `minF32`/`maxF32` auto-vectorization require `nnan` (and ordered predicates `olt`/`ole`/`ogt`/`oge` for `fcmp`+`select`), without `nnan`, vectorization is skipped so the scalar lowering preserves LLVM's return-non-NaN semantics.
- Loads and stores must be plain (non-volatile, non-atomic).
- For patterns with `needsAliasCheck == true`, `emitVectorDispatchWithAliasGuard(...)` embeds an unsigned overlap check (or `IF_ACMPNE` reference equality check for heap-array pairs) and scalar fallback directly in the generated class — except for self-guarded kernels (`slp*`, `getv*`, `elem2D*`, `stencil2D*`, `gemm*`), which emit their own internal overlap checks and are invoked directly via `VEC.invokeExact(...)`. For non-aliased (`noalias`) or single-input patterns, the entry point also dispatches directly to the `@Stable` vector handle via `invokeExact`.

### Lowering details
- Out-of-SSA `phi` resolution uses the JVM operand stack (safe for simultaneous swap cycles) with critical edge splitting for conditional branches targeting phi-bearing blocks.
- Supports scalar `i1`, `i8`, `i16`, `i32`, `i64`, `float`, `double`, `ptr`, `[N x T]` byte-stride `getelementptr`, Clang/LLVM 22/23 attributes/forms such as `captures(none)`, `nneg`, `noipa`/`nooutline`/`nofreeobj`, `ptrtoaddr`/`ptrtoint`/`inttoptr`, LLVM 23 float literals (`f0x...`, `inf`/`nan`, C99 hex floats) and cast fast-math flags, off-heap `Unsafe` loads/stores (with `load i1` normalized to `0`/`1`), exact IEEE-754 ordered/unordered `fcmp` NaN semantics, `sext`/`zext`/`trunc`/`bitcast`/`sitofp`/`uitofp`/`fptosi`/`fpext`/`fptrunc` (including `uitofp i64 -> float/double` with unsigned long-to-double conversion, and `sext i1 1` producing `-1`), and `@IntrinsicCandidate`/library intrinsics (`llvm.fma.*`, `llvm.fmuladd.*`, `sqrt`, `fabs`, `floor`, `ceil`, `trunc`, `round`, `rint`/`nearbyint`, `copysign`, `sin`, `cos`, `exp`, `exp2`, `log`, `log2`, `pow`, `minnum`/`maxnum`/`minimum`/`maximum`/`fminimumnum`/`fmaximumnum`, `smin`/`smax`/`umin`/`umax`, `abs`, `fshl`/`fshr`, `bitreverse`, `ctpop`, `ctlz`, `cttz`, `bswap`, `smulh.i64`/`umulh.i64`, `memcpy`/`memmove`/`memset`, unsigned div/rem/cmp).
- Narrow integers (`i1`, `i8`, `i16`, `i32`) are canonically normalized to their exact bit width after arithmetic/shifts/casts, `lshr` masks the shifted value (not the shift count), and `i1` signed folding/extension uses two's-complement (`1` → `-1`).
- `llvm.minnum.f32` / `llvm.maxnum.f32` without `nnan` lower to NaN-exact bytecode that returns the non-NaN operand (and NaN if both operands are NaN).
- `Load` / `Store` lowering distinguishes plain accesses (`get*Unaligned`/`put*Unaligned` + raw-bit float/double conversions and `& 1` masking for `i1`) from non-plain accesses (`isVolatile()` → `Volatile`, `ACQUIRE` → `Acquire`, `RELEASE` → `Release`, `MONOTONIC`/`UNORDERED` → `Opaque`, `ACQ_REL`/`SEQ_CST` → `Volatile`).
- `unreachable` throws `new IllegalStateException("Reached LLVM unreachable")` rather than fabricating a default return value, global symbols (`@global`) are rejected at parse time, quoted identifiers are unquoted/unescaped, and multi-line instructions (`phi`/`call`) are joined before parsing.

### Build-time precompilation for `clang`-free runtime
Use `intrinsic.llvm.KernelPrecompiler` during your build to turn `.c` kernels into `.ll` resources, then load them at runtime with `compileIrResource(...)` (no `clang` required on end-user machines).

- **`KernelPrecompiler.precompileDirectory(Path sourceDir, Path outputDir, String... extraFlags)`** / **`precompileDirectory(Path sourceDir, Path outputDir, PrintStream reportOut, String... extraFlags)`**
  Scans `sourceDir` recursively for `.c` files, invokes `clang` with the canonical IR emission flags (`-O3 -fno-discard-value-names -fno-unroll-loops -fno-vectorize -fno-slp-vectorize -fno-math-errno -fno-trapping-math -fno-builtin-memcpy -fno-builtin-memset -fno-builtin-memmove -S -emit-llvm`, plus `-ffreestanding -fno-builtin` on Windows), and writes matching `.ll` files to `outputDir` preserving relative paths. After each successful `.ll` emit, it parses the module and writes per-function vectorization status lines to `reportOut` (defaults to `System.out`, no-op when `null`), for example `[SIMD: addLoop] add_f32` or `[SCALAR] sum_f32 - <reason> (<fix>)`. Diagnostic summary errors are caught and never fail the precompile step itself.
- **`KernelPrecompiler.main(String[] args)`**
  CLI entry point (`<sourceDir> <outputDir> [extraFlags...]`) for Gradle/CI invocation.

Example:
```bash
# Build time (requires clang)
java -cp <classpath> intrinsic.llvm.KernelPrecompiler src/main/c/kernels build/generated/resources/kernels

# Runtime (no clang)
MethodHandle fn = LlvmToBytecodeCompiler.compileIrResource(MyMod.class, "/kernels/add_f32.ll", "add_f32");
```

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
- **Types:** `void`, `i1`, `i8`, `i16`, `i32`, `i64`, `float`, `double`, opaque `ptr`, fixed-width `<N x T>` vectors (scalarized by `VectorScalarizerPass` during parsing), and literal/named struct types with constant-field `getelementptr` indexing (no unions, varargs, or function pointers).
- **Control flow:** `ret`, `br`, `cond br`, `switch`, `phi`, `unreachable`, and constant-count `alloca` (with optional `align`, including array/vector/struct allocas lowered to scalar-slot arrays or `i8` byte buffers and promoted by `Mem2RegPass`, no `invoke` or dynamic `alloca`).
- **For `HyperLane` auto-vectorization:** use a single counted `for (int i = 0; i < n; i++)` loop over `float*` arrays matching one of:
  - `float sum(const float* a, int n)`
  - `void op(const float* a, const float* b, float* out, int n)` (`+`, `-`, `*`, `minnum`, `maxnum`)
  - `void fma(const float* a, const float* b, const float* c, float* out, int n)` (`a[i] * b[i] + c[i]`)
  - Operand order is strictly checked (e.g. `b[i] - a[i]` and `a[i] * c[i] + b[i]` safely fall back to scalar bytecode instead of miscompiling).

---

## 9. HotSpot VM Structs & Metaspace (`intrinsic.vm.*`)

HotSpot-only runtime introspection/patching using `intrinsic.internal.misc.Unsafe` and FFM symbol lookup. Best-effort APIs expose `isAvailable()` / `initializationError()`.

### `HotSpotVmStructs`

`HotSpotVmStructs` resolves `libjvm` (`SymbolLookup`) and parses exported HotSpot metadata tables at class initialization:

- `gHotSpotVMStructs` -> field/type/static-address metadata (`StructField`)
- `gHotSpotVMTypes` -> type metadata (`VmType`)
- `gHotSpotVMFlags` -> VM flag addresses (`VmFlag`)
- `gHotSpotVMIntConstant*` / `gHotSpotVMLongConstant*` -> VM integer/long constants

Public API:
- `boolean isAvailable()`
- `Throwable initializationError()`
- `boolean hasField(String typeName, String fieldName)`
- `long fieldOffset(String typeName, String fieldName)`
- `long firstFieldOffset(String... typeAndFieldPairs)`
- `long staticFieldAddress(String typeName, String fieldName)`
- `long typeSize(String typeName)`
- `OptionalLong flagAddress(String flagName)` (reads `gHotSpotVMFlags`, and on Linux falls back to scanning readable `libjvm.so` segments from `/proc/self/maps` for `bool` flags (`type == 0`) when a flag is not exported)
- `OptionalLong vmIntConstant(String name)`
- `Map<String, Long> vmIntConstants()`

Records: `StructField(typeName, fieldName, typeString, isStatic, offset, address)`, `VmType(typeName, superclassName, isOop, isInteger, isUnsigned, size)`, `VmFlag(name, type, addr)`.

### `HotSpotMetaspace`

Resolves HotSpot metaspace/layout fields from `HotSpotVmStructs` and provides in-place method/field metadata access.

Public API:
- `boolean isAvailable()` / `Throwable initializationError()`
- `boolean isCompactObjectHeaders()`
- `long instanceKlassOf(Class<?> clazz)`
- `long methodOf(Method method)`
- `short getIntrinsicId(Method method)` / `void setIntrinsicId(Method method, short id)`
- `Optional<Short> resolveVmIntrinsicId(String name)`
- `long getFromCompiledEntry(Method method)` / `void setFromCompiledEntry(Method method, long codeAddr)`
- `void redirectMethod(Method target, Method replacement)`
- `void setForceInline(Method method, boolean enabled)`
- `void setDontInline(Method method, boolean enabled)`
- `boolean isStableAnnotated(Field field)`
- `void applyAnnotations(Class<?> clazz)`

#### Behavior notes

- **Klass resolution:** decodes the represented `InstanceKlass*` from the class mirror's injected klass field (compressed-klass aware). Handles CDS/`NARROW_KLASS_SHIFT == 0` by testing raw narrow value before adding base to avoid unsafe dereferences into the compressed-class-space reservation.
- **`resolveVmIntrinsicId(name)`:** accepts explicit numeric IDs, otherwise resolves by reading `Method::_intrinsic_id` from known JDK `@IntrinsicCandidate` methods (e.g. `Integer.bitCount` -> `_bitCount_i`), falls back to VM int constants (`vmIntrinsics::...`).
- **`unlockContended()` / `isContendedUnlocked()`:** clears HotSpot `RestrictContended` (product bool flag) through VM flag memory when available, stores a release fence, and verifies the flag is `0`. `Intrinsic.initialize()` calls this after Unsafe bootstrap so ordinary user classes can use real JDK `@Contended` layout when transformed at load time.
- **`isContendedAnnotated(Field field)`:** reports whether the HotSpot field metadata marks the field contended (packed FieldInfo flags on JDK 25+), using VM int constants for flag-bit ordinals when exported.
- **`applyAnnotations(clazz)`:** scans declared fields for `@intrinsic.annotation.Stable` or `jdk.internal.vm.annotation.Stable` and patches the HotSpot stable field flag (supports both instance and static fields), scans declared methods for `@IntrinsicCandidate` (patches `Method::_intrinsic_id`, throws `IllegalStateException` if the named intrinsic ID is unknown), for `jdk.internal.vm.annotation.DontInline` / `jdk.internal.vm.annotation.ForceInline` / `@intrinsic.annotation.ForceInline` (patches `MethodFlags`, with `@DontInline` taking precedence when both are present), for bytecode passes when no `@NativeIntrinsic` is present, and for static `@NativeIntrinsic` (binds native and redirects entry points, logs and leaves fallback intact on bind failure). If mirror `@intrinsic.annotation.Contended` is present on the class or a field, or if `@jdk.internal.vm.annotation.Contended` is present and `RestrictContended` is not unlocked, it logs that layout padding requires load-time `ClassPatcher`/transformer (still applies other annotations). Does not alter class loader.
- **`redirectMethod(target, replacement)`:** validates both static with identical erased signature, clears `force_inline` and marks target `dont_inline`, copies replacement entry points (`_i2i_entry`, `_from_compiled_entry`, value/adapter entries when present) then publishes `_from_interpreted_entry` last with store fences.
- **`getFromCompiledEntry` / `setFromCompiledEntry`:** raw `Method::_from_compiled_entry` access.

#### `@Stable` field flag patching (JDK 25–29+)

- Uses `HotSpotVmStructs` for `InstanceKlass`/`Array`/field offsets.
- When `InstanceKlass::_fieldinfo_stream` is exported (packed `Array<u1>` FieldInfo stream, JDK 25+), Intrinsic uses the known HotSpot layout directly (no `String`/`StringBuilder` CDS ConstantPool probing):
  - JDK 25–27: stable flag bit `0x08`.
  - JDK 28+: stable flag bit `0x40` (Valhalla-era FieldFlags layout), with matching optional-field decode layout.
- Packed-stream field lookup is by `decodedField.offset == (static ? Unsafe.staticFieldOffset(field) : Unsafe.objectFieldOffset(field))` and `(accessFlags & 0x1F) == (field.getModifiers() & 0x1F)` (no ConstantPool name/symbol lookup), making read/set immune to CDS compressed/relative ConstantPool symbol encodings.
- The stream is decoded as Unsigned5 FieldInfo entries, stable bit is patched in-place only when the field-flags byte is a single-byte Unsigned5 (layout-preserving).
- Legacy `_fields` (`Array<u2>`) fallback is kept only for VMs without `_fieldinfo_stream`.
- Pointer/CP guards reject misaligned/small and 32-bit-relative values (e.g. `0xfffe1f84`) before dereference (`isReadablePtr` / tag-array checks in ConstantPool symbol reads).

#### `MethodFlags` patching

- Prefers VM struct offsets/constants (`Method::_flags` / `MethodFlags::_status`) when exported.
- If `_flags` is not exported (common on JDK 25+), derives the flags offset from neighboring VMStructs fields: `Method::_access_flags` (`+2`, 4-byte aligned) and `Method::_intrinsic_id` (`-4`).
- Force/dont-inline bit detection uses a lightweight probe (`java.util.Objects.requireNonNull` vs `java.lang.Integer.parseInt(String)`) to distinguish JDK 25–28 (`force=1<<11`, `dont=1<<12`) vs JDK 29+ (`force=1<<12`, `dont=1<<13`), with clean fallback, arbitrary full-method offset scanning is only a last resort when offset cannot be derived.
- `setForceInline` / `setDontInline` are best-effort no-ops when flags cannot be resolved.

### HotSpot C2 caveat

HotSpot C2 library intrinsics are selected by `vmIntrinsics` ID, but actual intrinsification is still subject to HotSpot's normal checks (including boot-class-loader/library method checks for many built-in intrinsics). Patching `_intrinsic_id` on a normal user class is a low-level metaspace operation, not a guarantee that C2 will treat an arbitrary user method as a JDK library intrinsic. In-place `MethodFlags` force-inline / dont-inline patching is separate from the `vmIntrinsics` library-intrinsic mechanism and operates on resolved method metadata without changing the class loader.

## 10. Bytecode Optimization & Class Transformation Pipeline (`intrinsic.opt.*` & `intrinsic.bytecode.*`)

`BytecodePatcher` owns the shared patch flow for `static` methods: load original class bytes once, run applicable `BytecodePass`es sequentially in memory, then define one privileged hidden carrier in the owner package and redirect the original method with `HotSpotMetaspace.redirectMethod(...)`. Non-static methods are rejected by `appliesTo`.

- `BytecodePass` — method-level pass contract (`appliesTo`, `transform` returning transformed bytes when changed).
- `BytecodePatcher.registerPass(...)` — registers passes (built-ins: `MonomorphizePass`, then `ScalarReplacePass`).
- `BytecodePatcher.hasApplicablePass(Method)` / `optimizeMethod(Class<?>, Method)` — used by `HotSpotMetaspace.applyAnnotations(...)` and package optimization.
- `intrinsic.bytecode.ClassPatcher.transformClassBytes(byte[])` / `ContendedPass.transform(byte[])` — class-level bytecode transform for `@intrinsic.annotation.Contended`. When `RestrictContended` is unlocked, it rewrites mirror annotations to `@jdk.internal.vm.annotation.Contended` (preserving contention-group `value`) so HotSpot applies native contended layout/padding. When unlock is unavailable, it falls back to injecting 128-byte synthetic `long` padding fields for contended types and instance fields (best-effort, HotSpot may reorder ordinary fields), and this fallback padding is skipped for Java records, interfaces, annotation types, and static fields. Use this at load/transform time, before the class is defined.

### `MonomorphizePass` (`intrinsic.opt.pass`)

Annotations (`intrinsic.annotation.*`):
- `@Monomorphize(maxBranches=6, forceInlineTargets=true)` — marks a static method for guarded monomorphization.
- `@TypeHint({ImplA.class, ...})` — parameter or method hint listing concrete receiver implementations. Array-typed parameters also map hints to the component type.
- `@Calls(owner=Iface.class, method="foo", targets={ImplA.class,...})` — explicit owner/method/target mapping (repeatable).

```java
static class Kernel {
    @Monomorphize
    static int runLoop(@TypeHint({Box.class, Sphere.class, Cylinder.class, Cone.class}) Shape[] shapes) {
        int acc = 0;
        for (int i = 0; i < shapes.length; i++) acc = shapes[i].compute(i, acc);
        return acc;
    }
}
Intrinsic.optimize(Kernel.class);
```

Behavior:
- Finds profitable `INVOKEINTERFACE` / `INVOKEVIRTUAL` call sites matching `@Calls` or `@TypeHint`. When a matching `@Calls` entry exists for an owner, it takes precedence, parameter/method `@TypeHint` entries are used only when no `@Calls` mapping applies.
- Validates targets before rewrite: concrete, non-array, assignable to owner, concrete implementation resolved (including default interface methods), within `maxBranches`, and accessible from the owner package (public, or same-package non-public).
- Deduplicates targets across `@TypeHint`, `@Calls`, and method-level `@TypeHint` (counting unique targets against `maxBranches`).
- Emits a per-site guard chain: save args/receiver to locals, hoist one `Object.getClass()` lookup per call site, compare against hinted classes, then dispatch to a target action and keep the original invoke as the fallback branch (no uncommon trap / no deopt on missed type).
- Preserves Java's open-world and null semantics: the original virtual/interface invoke remains the fallback for unhinted or dynamically loaded classes, and the receiver `getClass()` lookup happens before branching so a null receiver still throws `NullPointerException`.
- Folds trivial target bodies when safe: an empty `void` implementation becomes a direct branch to the end, and a constant-return implementation (primitive, `String`, `Class`, or `null`) pushes the constant directly. Non-trivial targets use `CHECKCAST` + concrete `INVOKEVIRTUAL`.
- Fuses consecutive planned call sites in the same basic block when they load the receiver from the same local slot, no intervening instruction stores that slot, there are no intervening `ExceptionCatch`/`LabelTarget`/monitor/non-stack-neutral instructions or `SWAP`/`DUP_X*`, setup doesn't read modified locals, `isSimpleSetup` holds, and target sets are identical.
- Marks only direct-invoke targets `@ForceInline` when enabled (folded no-op/constant targets are not force-inlined), defines the carrier as a privileged hidden class in the same package, marks the specialized method `@ForceInline`, and redirects the original method.

Note: place `@Monomorphize` on the outer loop or entry method when possible. Redirected methods are marked `@DontInline` to prevent C2 from inlining stale fallback bytecode, so tiny redirected helpers that return newly allocated objects can lose escape analysis at the helper boundary.

### `ScalarReplacePass` (`intrinsic.opt.pass`)

`@ScalarReplace(types = ..., maxIterations = ...)` requests scalar replacement of non escaping object allocations inside a method.

- `types()` optionally limits which classes may be scalarized. When empty, any provably non escaping local allocation in the method is eligible.
- `maxIterations()` controls the fixed point limit for unwrapping nested non escaping objects.
- The pass is registered after `MonomorphizePass`, so a method annotated with both can be monomorphized first and then scalar replaced.
- The rewrite is conservative. An allocation is promoted only when its references stay local and are used as the receiver of the matching constructor, as the receiver of supported field reads or writes, or in simple local/stack moves and null checks. Escaping cases such as returning the object, storing it into a field or array, passing it to any call or `<init>`, methods with exception handlers, non-`Object` superclass constructors, or multiple `<init>` descriptors per allocation site are left untouched.
- Control flow merges unify compatible non escaping allocations that meet at the same local or stack slot into one allocation group, except when any member of that group (including the same `NEW` site from a previous loop iteration) is still live at a `NEW` site.
- Promoted fields become ordinary JVM locals initialized at method entry, verified constructor field assignments are inlined into those locals, and any fields omitted by a constructor are explicitly reset to default zero/`null` at each allocation site so loop iterations never retain stale values.
- Current scope: the pass rewrites allocations inside the annotated method body. It does not rewrite callees.

```java
static final class Pair {
    final int v;
    final int w;
    Pair(int v, int w) { this.v = v; this.w = w; }
}

@ScalarReplace
static int sum(int a, int b, int c, int d, boolean pick) {
    Pair p = pick ? new Pair(a, b) : new Pair(c, d);
    return p.v + p.w;
}
```


## 11. Compatibility Notes

| JVM | Support |
| --- | --- |
| HotSpot JDK 25–27 | Full support (bootstrap `Unsafe`, module unlocks, hidden-class VM annotations, `VectorSupport` SIMD) |
| Non-HotSpot JVMs | Guarded fallbacks where possible (e.g. scalar `IntrinsicFloat8` if `VectorSupport` isn't available) |

On JDK 25 without `--sun-misc-unsafe-memory-access=allow`, reading `IMPL_LOOKUP` prints a one-time warning from `sun.misc.Unsafe::staticFieldBase`. This is expected. If `sun.misc.Unsafe` memory access is denied or removed in future JDKs, Intrinsic automatically falls back to a minimal C11 JNI bootstrap (bundled prebuilt stub, or local `clang` build cached under `~/.cache/intrinsic-bootstrap/` or `<java.io.tmpdir>/intrinsic-bootstrap-<user>`, with a temp-directory fallback) so initialization can still obtain `MethodHandles.Lookup.IMPL_LOOKUP`.

`VectorSupportAbi` probes the live `jdk.internal.vm.vector.VectorSupport` method signatures at startup, so vector kernels adapt to JDK 25/26/27/28/master internal ABI drift (for example class-vs-int lane-type arguments) without hardcoded JDK version checks. JVMCI module/exports are added by the Gradle test config only when the target JDK provides `jdk.internal.vm.ci`.

Pass `-Dintrinsic.debug=true` to log internal `Intrinsic.invoke` / `bindStatic` failures to `stderr`.
  
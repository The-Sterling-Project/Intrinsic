# Intrinsic Docs

A practical guide to every part of Intrinsic `0.2.0` and how it works under the hood.

---

## 1. Setup & Module Unlocking

### How initialization works
When `Intrinsic.initialize()` runs (safe to call more than once), it reads `MethodHandles.Lookup.IMPL_LOOKUP` via `sun.misc.Unsafe` and:

1. Loads `intrinsic.internal.misc.Unsafe` onto the bootstrap classloader (`null`) and unlocks its module.
2. Loads `intrinsic.vector.IntrinsicFloat8` onto the bootstrap classloader and unlocks its module.
3. Unlocks Intrinsic's own module and any other modules in the same module layer.

Each step is guarded so a JVM that blocks one feature won't crash startup.

- **Fabric:** `IntrinsicPreLaunch` runs `Intrinsic.initialize()` automatically during `preLaunch`.
- **NeoForge / Standalone Java:** Call `Intrinsic.initialize()` yourself before using `Unsafe` or `IntrinsicFloat8` directly. Other APIs (`Intrinsic.*`, `Stable*`, `NativeIntrinsicBinder.*`) trigger it automatically on first use.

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

It is machine-generated by `intrinsic.gen.UnsafeWrapperGenerator` (`src/generator/java/intrinsic/gen/UnsafeWrapperGenerator.java`). Don't hand-edit `Unsafe.java`  re-run the generator if you need to update it for a newer JDK. The generator intentionally skips plain `getReference`/`putReference`, `@CallerSensitive` methods, `forRemoval = true` deprecations, and methods using types other than primitives, `Object`, `Class`, `Field`, `String` (and arrays of those).

---

## 5. Lazy `@Stable` Containers (`intrinsic.stable.*`)

Public Java wrappers whose state lives inside `@Stable`-annotated hidden classes defined in `java.base`.

### Available types
- **Scalars:** `StableInt`, `StableLong`, `StableFloat`, `StableDouble`, `StableBoolean`, `StableValue<T>`
  - Support `get()`, `isSet()`, `setOnce(value)`, `orElseSet(supplier)`, and `getterHandle()` / `asMethodHandle()`.
- **Arrays & matrix:** `StableIntArray`, `StableLongArray`, `StableFloatArray`, `StableDoubleArray`, `StableObjectArray<T>`, `StableIntMatrix`
  - Support `get(...)`, `isSet(...)`, `setOnce(...)`, `orElseSet(...)`, `length()` (or `rows()`/`cols()`), and `getterHandle()` / `asMethodHandle()`.
- **Maps:**
  - `StableEnumMap<E, V>`: supports `get(key)`, `isSet(key)`, `putOnce(key, value)`, `orElseSet(key, supplier)`, and `getterHandle()` / `asMethodHandle()`.
  - `StableIntMap<V>` and `StableLongMap<V>`: immutable hash maps built via `builder().put(k, v)...freeze()`, with `get(k)`, `containsKey(k)`, and `getterHandle()` / `asMethodHandle()`. Duplicate keys throw immediately in `Builder.put(...)` (`O(1)` lookup via `HashSet`).
- **Flags:**
  - `StableFlags`: immutable snapshot (`of(int...)`, `ofBooleans(boolean...)`, `getInt`, `getBoolean`, `size`).
  - `ReloadableFlags`: `volatile` holder for swapping `StableFlags` snapshots at runtime.
  - Note: `StableFlags` and `ReloadableFlags` do not expose `getterHandle()` / `asMethodHandle()`.

### Thread-safety & edge cases
- Sentinel encoding lets you store default values (`0`, `false`, `null`, `-0.0`) without breaking `@Stable` constant folding.
- Writes happen inside `synchronized` slow paths using `jdk.internal.misc.Unsafe.put*Release`.
- Fast-path reads (`get`, `isSet`, `orElseSet`) stay plain `@Stable` reads paired with `Unsafe.loadFence()` so HotSpot can still constant-fold initialized values while keeping publication safe across threads.
- Hot methods and fast-path checks (`get`, `isSet`, `orElseSet`, `setOnce`, `putOnce`) are `@ForceInline` in the templates; cold `*Slow` / `computeSlow` methods are not.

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
- `Float8Ops` (8-wide vector loops + scalar tail for leftovers, wired via `LambdaMetafactory` to `VectorSupport.load/store/binaryOp/ternaryOp`)

`VECTOR_OP_SUB`, `VECTOR_OP_MIN`, and `VECTOR_OP_MAX` are emitted only when present on the running JDK's `VectorSupport`; missing ops automatically fall back to `@ForceInline` scalar loops (`Unsafe.getFloat`/`putFloat` and `Math.min`/`max`/`fma`).

---

## 7. Zero-Flag Native Calls (`intrinsic.nativeaccess.*`)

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
- `bind(...)` and `bindMachineCode(...)` return a `MethodHandle` backed by a generated `java.base` hidden trampoline class whose `TARGET` array is `@Stable` and whose `invoke(...)` method is `@ForceInline`. Store that handle in a `static final` field and call `invokeExact(...)` so C2 can constant-fold and inline it without an interface wrapper.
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
- Internally, targets sit in a `@Stable` array inside a `java.base` hidden invoker class with `@ForceInline static invokeN(...)` methods, forwarded from a hidden nestmate class implementing your interface. `bind(...)` and `bindMachineCode(...)` wrap targets in the same kind of trampoline.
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
- `critical = true` pauses safepoints during the native call , use it only for short, bounded kernels.
- Primitive array parameters (`int[]`, `float[]`, `byte[]`, etc.) are automatically wrapped via `MemorySegment.ofArray(...)` when the descriptor layout is `ADDRESS` and `allowHeapAccess = true`.
- Binding, fallback, and definition failures throw `NativeBindingException` (a subclass of `IllegalStateException`).

---

## 8. Compatibility Notes

| JVM | Support |
| --- | --- |
| HotSpot JDK 25–27 | Full support (bootstrap `Unsafe`, module unlocks, hidden-class VM annotations, `VectorSupport` SIMD) |
| Non-HotSpot JVMs | Guarded fallbacks where possible (e.g. scalar `IntrinsicFloat8` if `VectorSupport` isn't available) |

On JDK 25 without `--sun-misc-unsafe-memory-access=allow`, reading `IMPL_LOOKUP` prints a one-time warning from `sun.misc.Unsafe::staticFieldBase`. This is expected.

Pass `-Dintrinsic.debug=true` to log internal `Intrinsic.invoke` / `bindStatic` failures to `stderr`.

# Intrinsic Docs

Notes on how to use Intrinsic, plus the internal bits that matter.

## Initialization and module unlocking

### `Intrinsic.initialize()`

Prelaunch bootstrap entry point. Safe to call more than once.

Intrinsic grabs `MethodHandles.Lookup.IMPL_LOOKUP` via `sun.misc.Unsafe` field access, then uses it to define classes on the bootstrap class loader (`null`). On startup it:

1. Defines `intrinsic.internal.misc.Unsafe` from `/intrinsic/internal/misc/Unsafe.class` on the bootstrap loader, then unlocks that class's module.
2. Defines `intrinsic.vector.IntrinsicFloat8` from `/intrinsic/vector/IntrinsicFloat8.class` on the bootstrap loader, then unlocks that class's module.
3. Unlocks Intrinsic's own module and other modules in the same module layer.

These steps are wrapped in `try/catch` so a JVM that rejects one of them doesn't kill prelaunch.

### Fabric pre-launch

`IntrinsicPreLaunch` is the Fabric `preLaunch` entrypoint (`fabric.mod.json`). `onPreLaunch()` just calls `Intrinsic.initialize()`.

### `Intrinsic.unlock()`

Finds the caller with `StackWalker` (`RETAIN_CLASS_REFERENCE`) and calls `unlockModule(caller.getModule())`. If the caller frame might be ambiguous (reflection/generated code), use `Intrinsic.unlockModule(MyClass.class.getModule())` instead.

### `Intrinsic.unlockModule(Module target)`

Exports/opens the JDK packages Intrinsic needs to `target` (no-op for `null`).

From `java.base` (`Object.class.getModule()`):

- `jdk.internal.misc` (export + open)
- `jdk.internal.vm.annotation` (export + open)
- `jdk.internal.classfile.components` (export)

If `jdk.incubator.vector` is present, it also exports `jdk.incubator.vector` to `target` and adds a read edge. Native access is enabled for a named `target`, or for all unnamed modules when `target` is unnamed.

## Privileged hidden classes

### `Intrinsic.loadPrivileged(Class<?> templateClass)`

Reads `/<internal-name>.class` bytes for the template, passes them to `definePrivilegedHiddenClass(templateClass, bytes)`, and returns `lookup.lookupClass()`. Returns `null` on `null` input or failure.

### `Intrinsic.definePrivilegedHiddenClass(Class<?> hostClass, byte[] classBytes)`

Lower-level version when you already have bytes. Returns `null` if inputs/internal handles are missing, parses the class name from the bytecode, then defines with the host-scoped `IMPL_LOOKUP`:

```java
Object definer = IMPL_LOOKUP.in(hostClass).makeHiddenClassDefiner(internalName, classBytes, DEFAULT_DUMPER, ACCESS_VM_ANNOTATIONS);
return (MethodHandles.Lookup) definer.defineClassAsLookup(true, null);
```

`ACCESS_VM_ANNOTATIONS` is `8`. No package remapping happens here, so the template package must match the host package.

### `Intrinsic.defineInJavaBase(Class<?> templateClass)` / `defineInJavaBase(byte[] classBytes)`

Remaps a template into `java.base` (`java/lang/invoke/<SimpleName>`) and defines it with `ACCESS_VM_ANNOTATIONS`.

The class overload reads the template's `.class` bytes; the byte-array overload takes them directly. Both parse the original name, remap it with `ClassFile` + `ClassRemapper`, then define the rewritten bytes via `definePrivilegedHiddenClass(MethodHandles.class, rewrittenBytes)`. Nested/inner names with the same prefix are remapped too.

Lambdas (`->`) are fine (same class / `invokedynamic`). Separate nested/inner class files are not: hidden classes aren't discoverable by normal name lookup, so a reference like `MyTemplate$Helper` can fail at link time unless that helper is defined as a normal named class or passed explicitly (e.g. `MethodHandle` / class data).

```java
MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(MyTemplate.class);
Class<?> hidden = lookup.lookupClass();
int result = (int) lookup.findStatic(hidden, "run", MethodType.methodType(int.class)).invokeExact();
```

## Off-heap and atomic memory (`intrinsic.internal.misc.Unsafe`)

Generated bootstrap-defined wrapper around `jdk.internal.misc.Unsafe` (`public final`, static `@ForceInline` methods, mirrored constants, `U = jdk.internal.misc.Unsafe.getUnsafe()`). Because it lives on the bootstrap loader, it stays trusted without extra `--add-opens` / `--add-exports` flags.

It mirrors the usual `jdk.internal.misc.Unsafe` surface (constants, off-heap alloc/copy/set/free, fences, plain/volatile/opaque/acquire-release/unaligned access, CAS/RMW atomics, field/array/object helpers, park/unpark, etc.). For exact signatures/overloads, see `src/main/java/intrinsic/internal/misc/Unsafe.java`.

## Runtime SIMD codegen (`intrinsic.vector.IntrinsicFloat8`)

Off-heap float kernels over raw addresses, 8 floats at a time.

Public API:

- `static boolean isVectorSupportAvailable()`
- `static void addLoop(long sourceA, long sourceB, long destination, int count)`
- `static void mulLoop(long sourceA, long sourceB, long destination, int count)`
- `static void fmaLoop(long sourceA, long sourceB, long sourceC, long destination, int count)`

`IntrinsicFloat8` sets itself up in `<clinit>`: calls `Intrinsic.initialize()`, then uses the bootstrap `Unsafe` wrapper to read `IMPL_LOOKUP` and set up `VectorSupport`. Don't touch it before Fabric `preLaunch` from an earlier entrypoint/static initializer; loading it too early can leave it on the app classloader instead of the bootstrap copy.

When setup worked (`AVAILABLE` is true and the generated loop handles are in place), calls go to the generated vector loops; otherwise the public methods use the scalar `@ForceInline` fallback (`scalarAdd`/`scalarMul`/`scalarFma`, using `Unsafe.getFloat`/`putFloat` and `Math.fma`). The generated kernels do an 8-wide vector main loop, then a scalar tail for leftovers.

### What gets generated at runtime

During clinit, `IntrinsicFloat8` uses `ClassFile` to define two classes in the `jdk.internal.vm.vector` / `VectorSupport` lookup context:

- `Float8Payload` extends `jdk.internal.vm.vector.VectorSupport$Vector`
- `Float8Ops` contains the constants, `addLoop`/`mulLoop`/`fmaLoop`, load/store/op impl methods, and `LambdaMetafactory` call sites used by `VectorSupport.load/store/binaryOp/ternaryOp`

The loops are parameterized as `Float8Payload` / `float.class` / 8 lanes, with `VECTOR_OP_ADD`, `VECTOR_OP_MUL`, and `VECTOR_OP_FMA`. If codegen/lookup setup fails, `AVAILABLE` stays `false`.

## Notes

Bootstrap placement is what avoids JVM flags. The `Unsafe` wrapper needs bootstrap-loader trust for `@ForceInline` wrappers around `jdk.internal.misc.Unsafe`. `IntrinsicFloat8` needs the same so its `@ForceInline` methods and `VectorSupport`-backed generated classes can take the HotSpot path.

`unlockModule(...)` is the other half: it opens the required JDK internal packages and enables native access for the target modules.

- The SIMD path depends on HotSpot/JDK internals; on runtimes where setup isn't supported it falls back instead of crashing.
- Vector API is small on purpose (off-heap float add/mul/fma + availability check). The `Unsafe` wrapper is the opposite: it mirrors the full `jdk.internal.misc.Unsafe` surface.

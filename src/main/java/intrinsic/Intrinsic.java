package intrinsic;

import java.io.InputStream;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeInvisibleParameterAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeInvisibleTypeAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleParameterAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleTypeAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import jdk.internal.classfile.components.ClassRemapper;
import intrinsic.annotation.IntrinsicOptimize;
import intrinsic.llvm.BytecodeToLlvmIrLowerer;
import intrinsic.llvm.LlvmToBytecodeCompiler;

/**
 * Main entry point for applying Intrinsic annotations and installing runtime bindings.
 */
public final class Intrinsic {
    private static final String MODULE_VECTOR = "jdk.incubator.vector";
    private static final String MODULE_JVMCI = "jdk.internal.vm.ci";
    private static final String PACKAGE_UNSAFE = "jdk.internal.misc";
    private static final String PACKAGE_VM_ANNOTATION = "jdk.internal.vm.annotation";
    private static final String PACKAGE_VM_VECTOR = "jdk.internal.vm.vector";
    private static final String PACKAGE_CLASSFILE_COMPONENTS = "jdk.internal.classfile.components";
    private static final String PACKAGE_VECTOR = "jdk.incubator.vector";
    private static final String[] BASE_UNLOCKED_PACKAGES = {
            PACKAGE_UNSAFE, PACKAGE_VM_ANNOTATION, PACKAGE_VM_VECTOR, PACKAGE_CLASSFILE_COMPONENTS
    };
    private static final String[] JVMCI_UNLOCKED_PACKAGES = {
            "jdk.vm.ci.runtime", "jdk.vm.ci.code", "jdk.vm.ci.code.site", "jdk.vm.ci.hotspot",
            "jdk.vm.ci.meta", "jdk.vm.ci.common", "jdk.vm.ci.amd64", "jdk.vm.ci.aarch64", "jdk.vm.ci.services"
    };
    private static final String CLASS_UNSAFE_RESOURCE = "/intrinsic/internal/misc/Unsafe.class";
    private static final String CLASS_UNSAFE_NAME = "intrinsic.internal.misc.Unsafe";
    private static final String CLASS_FLOAT8_RESOURCE = "/intrinsic/vector/IntrinsicFloat8.class";
    private static final String CLASS_FLOAT8_NAME = "intrinsic.vector.IntrinsicFloat8";
    private static final String CLASS_DOUBLE4_RESOURCE = "/intrinsic/vector/IntrinsicDouble4.class";
    private static final String CLASS_DOUBLE4_NAME = "intrinsic.vector.IntrinsicDouble4";
    private static final String CLASS_LONG4_RESOURCE = "/intrinsic/vector/IntrinsicLong4.class";
    private static final String CLASS_LONG4_NAME = "intrinsic.vector.IntrinsicLong4";
    private static final String CLASS_INT16_RESOURCE = "/intrinsic/vector/IntrinsicInt16.class";
    private static final String CLASS_INT16_NAME = "intrinsic.vector.IntrinsicInt16";
    private static final String CLASS_INT8_RESOURCE = "/intrinsic/vector/IntrinsicInt8.class";
    private static final String CLASS_INT8_NAME = "intrinsic.vector.IntrinsicInt8";
    private static final String[] BOOTSTRAP_EVAL_CLASSES = {
            "intrinsic.eval.ProfitabilityModel$ElementClass",
            "intrinsic.eval.ProfitabilityModel$OpClass",
            "intrinsic.eval.ProfitabilityModel$VectorKernelSpec",
            "intrinsic.eval.ProfitabilityModel$VectorProfitEstimate",
            "intrinsic.eval.ProfitabilityModel$HardwareProfile",
            "intrinsic.eval.ProfitabilityModel$ScalarReplacementEstimate",
            "intrinsic.eval.ProfitabilityModel$MonomorphizationEstimate",
            "intrinsic.eval.ProfitabilityModel$LoopIdiomEstimate",
            "intrinsic.eval.ProfitabilityModel$ExpressionTreeEstimate",
            "intrinsic.eval.ProfitabilityModel$CacheSizes",
            "intrinsic.eval.ProfitabilityModel$CacheTier",
            "intrinsic.eval.ProfitabilityModel",
            "intrinsic.eval.AdaptiveDispatch$Bucket",
            "intrinsic.eval.AdaptiveDispatch$Winner",
            "intrinsic.eval.AdaptiveDispatch$Policy",
            "intrinsic.eval.AdaptiveDispatch$CacheKey",
            "intrinsic.eval.AdaptiveDispatch$BucketStats",
            "intrinsic.eval.AdaptiveDispatch$DispatchSite",
            "intrinsic.eval.AdaptiveDispatch"
    };
    private static final String[] BOOTSTRAP_VECTOR_CLASSES = {
            "intrinsic.vector.VectorSupportAbi",
            "intrinsic.vector.VectorSupportAbi$Lane",
            "intrinsic.vector.VectorKernelGenerator$ElementType",
            "intrinsic.vector.VectorKernelGenerator$KernelKind",
            "intrinsic.vector.VectorKernelGenerator$KernelSpec",
            "intrinsic.vector.VectorKernelGenerator$LoopLayout",
            "intrinsic.vector.VectorKernelGenerator$Requantizer",
            "intrinsic.vector.VectorKernelGenerator$IntrinsicEmitter",
            "intrinsic.vector.ExprNode",
            "intrinsic.vector.ScalarBinding",
            "intrinsic.vector.ExprKernelSpec",
            "intrinsic.vector.SlpNode",
            "intrinsic.vector.SlpStorePack",
            "intrinsic.vector.SlpKernelSpec",
            "intrinsic.vector.Elementwise2DKernelSpec",
            "intrinsic.vector.Stencil2DKernelSpec",
            "intrinsic.vector.GemmKernelSpec",
            "intrinsic.vector.VectorKernelGenerator",
            "intrinsic.vector.IntrinsicFloat8$VsFloat8Emitter",
            "intrinsic.vector.IntrinsicDouble4$VsDouble4Emitter",
            "intrinsic.vector.IntrinsicLong4$VsLong4Emitter",
            "intrinsic.vector.IntrinsicInt16$VsInt16Emitter",
            "intrinsic.vector.IntrinsicInt8$VsInt8Emitter"
    };
    private static final String[][] BOOTSTRAP_STABLE_GROUPS = {
            { "intrinsic.stable.StableBoolean" },
            { "intrinsic.stable.StableDouble" },
            { "intrinsic.stable.StableDoubleArray" },
            { "intrinsic.stable.StableEnumMap" },
            { "intrinsic.stable.StableFloat" },
            { "intrinsic.stable.StableFloatArray" },
            { "intrinsic.stable.StableInt" },
            { "intrinsic.stable.StableIntArray", "intrinsic.stable.StableFlags", "intrinsic.stable.ReloadableFlags" },
            { "intrinsic.stable.StableIntMap", "intrinsic.stable.StableIntMap$Builder" },
            { "intrinsic.stable.StableIntMatrix" },
            { "intrinsic.stable.StableLong" },
            { "intrinsic.stable.StableLongArray" },
            { "intrinsic.stable.StableLongMap", "intrinsic.stable.StableLongMap$Builder" },
            { "intrinsic.stable.StableObjectArray" },
            { "intrinsic.stable.StableValue" }
    };
    private static final MethodHandle FIND_LOADED_CLASS;
    private static final int STRONG_LOADER_LINK = 4;
    private static final int ACCESS_VM_ANNOTATIONS = 8;
    private static final MethodHandles.Lookup IMPL_LOOKUP;
    private static final MethodHandle ADD_EXPORTS;
    private static final MethodHandle ADD_OPENS;
    private static final MethodHandle ADD_READS;
    private static final MethodHandle LOAD_MODULE;
    private static final MethodHandle ADD_ENABLE_NATIVE_ACCESS;
    private static final MethodHandle ADD_ENABLE_NATIVE_ACCESS_ALL_UNNAMED;
    private static final MethodHandle DEFINE_CLASS;
    private static final MethodHandle MAKE_HIDDEN_CLASS_DEFINER;
    private static final MethodHandle DEFAULT_DUMPER;
    private static final MethodHandle DEFINE_HIDDEN_CLASS_AS_LOOKUP;
    private static final Module VECTOR_MODULE;
    private static final Object INIT_LOCK = new Object();
    private static final Set<Module> EARLY_UNLOCKED_MODULES = ConcurrentHashMap.newKeySet();
    private static volatile boolean initialized;
    private static volatile boolean initFailed;
    private static volatile Thread initializingThread;
    private static volatile Module bootstrapUnsafeModule;
    private static volatile Module bootstrapFloat8Module;
    private static final boolean DEBUG = Boolean.getBoolean("intrinsic.debug");
    private static volatile Throwable initError;
    private static final ThreadLocal<Throwable> LAST_DEFINE_ERROR = new ThreadLocal<>();
    private static final ConcurrentHashMap<String, MethodType> REGISTERED = new ConcurrentHashMap<>();
    private static final ClassValue<ConcurrentHashMap<String, MethodHandle>> OPTIMIZED_HANDLES = new ClassValue<>() {
        @Override
        protected ConcurrentHashMap<String, MethodHandle> computeValue(Class<?> type) {
            return new ConcurrentHashMap<>();
        }
    };

    private static String regKey(Class<?> targetClass, String methodName, MethodType type) {
        return targetClass.getName() + "#" + methodName + type.toMethodDescriptorString();
    }

    private static String methodCacheKey(String methodName, MethodType type) {
        return methodName + type.toMethodDescriptorString();
    }

    /**
     * Register.
     * @param targetClass the target class value
     * @param methodName the method name value
     * @param type the type value
     */
    public static void register(Class<?> targetClass, String methodName, MethodType type) {
        if (targetClass == null || methodName == null || type == null) throw new IllegalArgumentException("register arguments must not be null");
        REGISTERED.put(regKey(targetClass, methodName, type), type);
    }

    /**
     * Register all.
     * @param targetClass the target class value
     */
    public static void registerAll(Class<?> targetClass) {
        if (targetClass == null) throw new IllegalArgumentException("targetClass must not be null");
        for (Method m : targetClass.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())) {
                register(targetClass, m.getName(), MethodType.methodType(m.getReturnType(), m.getParameterTypes()));
            }
        }
    }

    /**
     * Optimize method.
     * @param lookup the lookup value
     * @param targetClass the target class value
     * @param methodName the method name value
     * @param type the type value
     * @return the result
     */
    public static MethodHandle optimizeMethod(MethodHandles.Lookup lookup, Class<?> targetClass, String methodName, MethodType type) {
        if (lookup == null) lookup = MethodHandles.lookup();
        if (targetClass == null || methodName == null || type == null) throw new IllegalArgumentException("optimizeMethod arguments must not be null");
        String cacheKey = methodCacheKey(methodName, type);
        ConcurrentHashMap<String, MethodHandle> classCache = OPTIMIZED_HANDLES.get(targetClass);
        MethodHandle cached = classCache.get(cacheKey);
        if (cached != null) return cached;
        try {
            Method m = targetClass.getDeclaredMethod(methodName, type.parameterArray());
            if (!m.getReturnType().equals(type.returnType())) {
                throw new IllegalArgumentException("Return type mismatch for " + targetClass.getName() + "." + methodName
                        + ": expected " + type.returnType().getName() + ", found " + m.getReturnType().getName());
            }
            m.setAccessible(true);
            if (!Modifier.isStatic(m.getModifiers())) return lookup.unreflect(m);
            // Try a bytecode to LLVM IR lowering pass, then compile the IR back to a MethodHandle.
            // Fall back to reflection when lowering is unsupported or the compiled handle type does not match.
            BytecodeToLlvmIrLowerer.LowerResult lr = BytecodeToLlvmIrLowerer.lower(targetClass, methodName, type);
            if (!lr.supported()) return lookup.unreflect(m);
            MethodHandle compiled = LlvmToBytecodeCompiler.compileIrModule(lr.irModule() != null ? lr.irModule() : lr.module(), methodName);
            if (compiled != null && compiled.type().equals(type)) {
                MethodHandle existing = classCache.putIfAbsent(cacheKey, compiled);
                return existing != null ? existing : compiled;
            }
            return lookup.unreflect(m);
        } catch (VirtualMachineError | IllegalArgumentException e) {
            throw e;
        } catch (Throwable t) {
            debugLog("optimizeMethod " + targetClass.getName() + "." + methodName, t);
            try {
                Method m = targetClass.getDeclaredMethod(methodName, type.parameterArray());
                if (!m.getReturnType().equals(type.returnType())) {
                    throw new IllegalArgumentException("Return type mismatch for " + targetClass.getName() + "." + methodName
                            + ": expected " + type.returnType().getName() + ", found " + m.getReturnType().getName());
                }
                m.setAccessible(true);
                return lookup.unreflect(m);
            } catch (Throwable t2) {
                t2.addSuppressed(t);
                throw new RuntimeException(t2);
            }
        }
    }

    /**
     * Explain method.
     * @param targetClass the target class value
     * @param methodName the method name value
     * @param type the type value
     * @return the result
     */
    public static String explainMethod(Class<?> targetClass, String methodName, MethodType type) {
        if (targetClass == null || methodName == null || type == null) return "invalid arguments";
        try {
            BytecodeToLlvmIrLowerer.LowerResult lr = BytecodeToLlvmIrLowerer.lower(targetClass, methodName, type);
            if (!lr.supported()) return "lowering unsupported: " + lr.reason();
            return LlvmToBytecodeCompiler.explainIrModule(lr.irModule() != null ? lr.irModule() : lr.module(), methodName);
        } catch (Throwable t) {
            return "explain error: " + t;
        }
    }

    // ClassValue caches successful java.base definitions per template class.
    // A lightweight throwable is used to signal a miss so failed definitions are not cached as null.
    private static final ClassValue<MethodHandles.Lookup> JAVA_BASE_CACHE = new ClassValue<>() {
        @Override
        protected MethodHandles.Lookup computeValue(Class<?> type) {
            MethodHandles.Lookup lookup = defineInJavaBase(type);
            if (lookup == null) {
                throw new DefineCacheMiss();
            }
            return lookup;
        }
    };

    private static final class DefineCacheMiss extends RuntimeException {
        DefineCacheMiss() {
            super(null, null, false, false);
        }
    }
    private static final Map<String, String> VM_ANNOTATION_MIRRORS = Map.of(
            "Lintrinsic/annotation/ForceInline;", "Ljdk/internal/vm/annotation/ForceInline;",
            "Lintrinsic/annotation/Stable;", "Ljdk/internal/vm/annotation/Stable;",
            "Lintrinsic/annotation/Contended;", "Ljdk/internal/vm/annotation/Contended;");

    static {
        IMPL_LOOKUP = lookupImplLookup();
        ADD_EXPORTS = findVirtual(Module.class, "implAddExports", void.class, String.class, Module.class);
        ADD_OPENS = findVirtual(Module.class, "implAddOpens", void.class, String.class, Module.class);
        ADD_READS = findVirtual(Module.class, "implAddReads", void.class, Module.class);
        LOAD_MODULE = findStatic("jdk.internal.module.Modules", "loadModule", Module.class, String.class);
        ADD_ENABLE_NATIVE_ACCESS = findInstanceNoArg(Module.class, "implAddEnableNativeAccess");
        MethodHandle allUnnamed = findStaticNoArg(Module.class, "implAddEnableNativeAccessToAllUnnamed");
        if (allUnnamed == null) {
            allUnnamed = findStaticNoArg("jdk.internal.module.Modules", "addEnableNativeAccessToAllUnnamed");
        }
        ADD_ENABLE_NATIVE_ACCESS_ALL_UNNAMED = allUnnamed;
        DEFINE_CLASS = resolveDefineClassHandle();
        MAKE_HIDDEN_CLASS_DEFINER = resolveMakeHiddenClassDefiner();
        DEFAULT_DUMPER = resolveDefaultDumper();
        DEFINE_HIDDEN_CLASS_AS_LOOKUP = resolveDefineClassAsLookup();
        FIND_LOADED_CLASS = findVirtual(ClassLoader.class, "findLoadedClass", Class.class, String.class);
        VECTOR_MODULE = resolveVectorModule();
        initialize();
    }

    private Intrinsic() {
    }

    static MethodHandles.Lookup implLookup() {
        return IMPL_LOOKUP;
    }

    /**
     * Applies Intrinsic metadata and bytecode passes to a single class and its declared nested classes.
     */
    public static void optimize(MethodHandles.Lookup lookup, Class<?> clazz) {
        optimize(clazz);
        java.util.Set<Class<?>> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        optimizeAnnotatedMethodsRecursive(lookup, clazz, visited);
    }

    /**
     * Optimize.
     * @param clazz the clazz value
     */
    public static void optimize(Class<?> clazz) {
        initialize();
        java.util.Set<Class<?>> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        optimizeRecursive(clazz, visited);
    }

    /**
     * Applies Intrinsic metadata and bytecode passes to each provided class and their declared nested classes.
     */
    public static void optimize(Class<?>... classes) {
        initialize();
        if (classes == null) return;
        java.util.Set<Class<?>> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (Class<?> clazz : classes) {
            optimizeRecursive(clazz, visited);
        }
    }

    private static void optimizeRecursive(Class<?> clazz, java.util.Set<Class<?>> visited) {
        if (clazz == null || !visited.add(clazz)) {
            return;
        }
        intrinsic.vm.HotSpotMetaspace.applyAnnotations(clazz);
        Class<?>[] nested;
        try {
            nested = clazz.getDeclaredClasses();
        } catch (LinkageError e) {
            return;
        }
        for (Class<?> inner : nested) {
            optimizeRecursive(inner, visited);
        }
    }

    /**
     * Scans the current context class loader and optimizes classes in the given package.
     */
    public static int optimizePackage(String packagePrefix) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) loader = Intrinsic.class.getClassLoader();
        return optimizePackage(loader, packagePrefix);
    }

    /**
     * Scans a class loader and optimizes classes in the given package.
     */
    public static int optimizePackage(ClassLoader loader, String packagePrefix) {
        initialize();
        if (loader == null) loader = Intrinsic.class.getClassLoader();
        if (packagePrefix == null) throw new NullPointerException("packagePrefix");
        if (packagePrefix.isBlank()) throw new IllegalArgumentException("packagePrefix must not be blank");
        String prefix = packagePrefix.endsWith(".") ? packagePrefix : (packagePrefix + ".");
        java.util.LinkedHashSet<Class<?>> candidates = new java.util.LinkedHashSet<>();
        collectPackageClasses(loader, prefix, candidates);
        java.util.Set<Class<?>> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        java.util.Set<Class<?>> visitedMethods = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        int count = 0;
        for (Class<?> clazz : candidates) {
            if (clazz == null) {
                continue;
            }
            try {
                if (hasIntrinsicAnnotations(clazz) && !visited.contains(clazz)) {
                    optimizeRecursive(clazz, visited);
                    MethodHandles.Lookup lookup = MethodHandles.lookup();
                    try {
                        lookup = MethodHandles.privateLookupIn(clazz, MethodHandles.lookup());
                    } catch (Throwable ignored) {
                    }
                    optimizeAnnotatedMethodsRecursive(lookup, clazz, visitedMethods);
                    count++;
                }
            } catch (LinkageError | SecurityException ignored) {
            }
        }
        return count;
    }

    /**
     * Explain.
     * @param classes the classes value
     * @return the result
     */
    public static String explain(Class<?>... classes) {
        if (classes == null || classes.length == 0) {
            return "No classes provided to explain";
        }
        StringBuilder sb = new StringBuilder();
        java.util.Set<Class<?>> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        boolean sawClass = false;
        for (Class<?> clazz : classes) {
            if (clazz != null) {
                sawClass = true;
            }
            explainRecursive(clazz, visited, sb);
        }
        if (!sawClass || sb.length() == 0) {
            return "No classes provided to explain";
        }
        return sb.toString();
    }

    private static void optimizeAnnotatedMethodsRecursive(MethodHandles.Lookup lookup, Class<?> clazz, java.util.Set<Class<?>> visited) {
        if (clazz == null || !visited.add(clazz)) return;
        optimizeAnnotatedMethods(lookup, clazz);
        Class<?>[] nested;
        try {
            nested = clazz.getDeclaredClasses();
        } catch (LinkageError e) {
            return;
        }
        for (Class<?> inner : nested) {
            optimizeAnnotatedMethodsRecursive(lookup, inner, visited);
        }
    }

    private static void optimizeAnnotatedMethods(MethodHandles.Lookup lookup, Class<?> clazz) {
        if (clazz == null) return;
        boolean typeAnnotated = clazz.getAnnotation(IntrinsicOptimize.class) != null;
        for (Method m : clazz.getDeclaredMethods()) {
            boolean annotated = typeAnnotated || m.getAnnotation(IntrinsicOptimize.class) != null;
            boolean registered = REGISTERED.containsKey(regKey(clazz, m.getName(), MethodType.methodType(m.getReturnType(), m.getParameterTypes())));
            if (!annotated && !registered) continue;
            if (!Modifier.isStatic(m.getModifiers())) continue;
            try {
                MethodType mt = MethodType.methodType(m.getReturnType(), m.getParameterTypes());
                MethodHandle mh = optimizeMethod(lookup != null ? lookup : MethodHandles.lookup(), clazz, m.getName(), mt);
                // optimizeMethod caches compiled handles per class/signature for subsequent callers.
                if (mh == null && DEBUG) System.err.println("[Intrinsic] optimizeMethod returned null for " + m);
            } catch (Throwable t) {
                if (DEBUG) {
                    System.err.println("[Intrinsic] optimizeAnnotatedMethods failed for " + m + ": " + t);
                }
            }
        }
    }

    private static void explainRecursive(Class<?> clazz, java.util.Set<Class<?>> visited, StringBuilder sb) {
        if (clazz == null || !visited.add(clazz)) {
            return;
        }
        explainClass(clazz, sb);
        Class<?>[] nested;
        try {
            nested = clazz.getDeclaredClasses();
        } catch (LinkageError e) {
            sb.append("  [SKIPPED] nested classes for ").append(clazz.getName()).append(": ").append(e.getClass().getName()).append('\n');
            return;
        }
        for (Class<?> inner : nested) {
            explainRecursive(inner, visited, sb);
        }
    }

    private static void explainClass(Class<?> clazz, StringBuilder sb) {
        sb.append("Class ").append(clazz.getName()).append('\n');

        boolean hasJdkContendedType = hasAnnotationNamed(clazz, "jdk.internal.vm.annotation.Contended");
        boolean hasMirrorContendedType = hasAnnotationNamed(clazz, "intrinsic.annotation.Contended");
        if (hasJdkContendedType || hasMirrorContendedType) {
            boolean active = false;
            try {
                active = hasJdkContendedType && intrinsic.vm.HotSpotMetaspace.isContendedUnlocked();
            } catch (Throwable ignored) {
                active = false;
            }
            sb.append("  [").append(active ? "ACTIVE" : "INACTIVE: requires load-time ClassPatcher.transformClassBytes before class definition")
                    .append("] @Contended type ").append(clazz.getName()).append('\n');
        }
        if (clazz.getAnnotation(IntrinsicOptimize.class) != null) {
            sb.append("  [ACTIVE] @IntrinsicOptimize type ").append(clazz.getName()).append('\n');
        }

        for (java.lang.reflect.Field f : clazz.getDeclaredFields()) {
            boolean hasStable = hasAnnotationNamed(f, "intrinsic.annotation.Stable") || hasAnnotationNamed(f, "jdk.internal.vm.annotation.Stable");
            if (hasStable) {
                boolean active = false;
                try {
                    active = intrinsic.vm.HotSpotMetaspace.isStableAnnotated(f);
                } catch (Throwable ignored) {
                    active = false;
                }
                sb.append("  [").append(active ? "ACTIVE" : "INACTIVE: call Intrinsic.optimize(...) or HotSpotMetaspace unavailable")
                        .append("] @Stable field ").append(f.getDeclaringClass().getName()).append('.').append(f.getName()).append('\n');
            }
            boolean hasContended = hasAnnotationNamed(f, "intrinsic.annotation.Contended") || hasAnnotationNamed(f, "jdk.internal.vm.annotation.Contended");
            if (hasContended) {
                boolean active = false;
                try {
                    active = intrinsic.vm.HotSpotMetaspace.isContendedAnnotated(f);
                } catch (Throwable ignored) {
                    active = false;
                }
                sb.append("  [").append(active ? "ACTIVE" : "INACTIVE: requires load-time ClassPatcher.transformClassBytes before class definition")
                        .append("] @Contended field ").append(f.getDeclaringClass().getName()).append('.').append(f.getName()).append('\n');
            }
        }

        try {
            for (java.lang.reflect.Constructor<?> c : clazz.getDeclaredConstructors()) {
                boolean hasForceInline = hasAnnotationNamed(c, "intrinsic.annotation.ForceInline") || hasAnnotationNamed(c, "jdk.internal.vm.annotation.ForceInline");
                boolean hasDontInline = hasAnnotationNamed(c, "jdk.internal.vm.annotation.DontInline");
                boolean hasIntrinsicCandidate = hasAnnotationNamed(c, "intrinsic.annotation.IntrinsicCandidate");
                if (hasForceInline) {
                    sb.append("  [INACTIVE] @ForceInline constructor ").append(c.getDeclaringClass().getName()).append('\n');
                }
                if (hasDontInline) {
                    sb.append("  [INACTIVE] @DontInline constructor ").append(c.getDeclaringClass().getName()).append('\n');
                }
                if (hasIntrinsicCandidate) {
                    sb.append("  [INACTIVE] @IntrinsicCandidate constructor ").append(c.getDeclaringClass().getName()).append('\n');
                }
            }
        } catch (LinkageError | SecurityException ignored) {
        }

        for (java.lang.reflect.Method m : clazz.getDeclaredMethods()) {
            boolean hasForceInline = hasAnnotationNamed(m, "intrinsic.annotation.ForceInline") || hasAnnotationNamed(m, "jdk.internal.vm.annotation.ForceInline");
            boolean hasDontInline = hasAnnotationNamed(m, "jdk.internal.vm.annotation.DontInline");
            boolean hasIntrinsicCandidate = hasAnnotationNamed(m, "intrinsic.annotation.IntrinsicCandidate");
            boolean hasMonomorphize = hasAnnotationNamed(m, "intrinsic.annotation.Monomorphize");
            boolean hasScalarReplace = hasAnnotationNamed(m, "intrinsic.annotation.ScalarReplace");
            boolean hasNativeIntrinsic = hasAnnotationNamed(m, "intrinsic.nativeaccess.NativeIntrinsic");
            boolean hasIntrinsicOptimize = m.getAnnotation(IntrinsicOptimize.class) != null || clazz.getAnnotation(IntrinsicOptimize.class) != null;
            boolean registered = REGISTERED.containsKey(regKey(clazz, m.getName(), MethodType.methodType(m.getReturnType(), m.getParameterTypes())));

            if (hasForceInline) {
                boolean active = intrinsic.vm.HotSpotMetaspace.isForceInline(m);
                sb.append("  [").append(active ? "ACTIVE" : "INACTIVE")
                        .append("] @ForceInline method ").append(methodLabel(m)).append('\n');
            }
            if (hasDontInline) {
                boolean active = intrinsic.vm.HotSpotMetaspace.isDontInline(m);
                sb.append("  [").append(active ? "ACTIVE" : "INACTIVE")
                        .append("] @DontInline method ").append(methodLabel(m)).append('\n');
            }
            if (hasIntrinsicCandidate) {
                boolean active = false;
                try {
                    active = intrinsic.vm.HotSpotMetaspace.isAvailable() && intrinsic.vm.HotSpotMetaspace.getIntrinsicId(m) != 0;
                } catch (Throwable ignored) {
                    active = false;
                }
                sb.append("  [").append(active ? "ACTIVE" : "INACTIVE")
                        .append("] @IntrinsicCandidate method ").append(methodLabel(m)).append('\n');
            }
            if (hasMonomorphize) {
                boolean eligible = java.lang.reflect.Modifier.isStatic(m.getModifiers());
                boolean active = eligible && intrinsic.vm.HotSpotMetaspace.isRedirected(m);
                String status = !eligible ? "SKIPPED: method must be static"
                        : (active ? "ACTIVE" : "PENDING: call Intrinsic.optimize(...)");
                sb.append("  [").append(status)
                        .append("] @Monomorphize method ").append(methodLabel(m)).append('\n');
            }
            if (hasScalarReplace) {
                boolean eligible = java.lang.reflect.Modifier.isStatic(m.getModifiers());
                boolean active = eligible && intrinsic.vm.HotSpotMetaspace.isRedirected(m);
                String status = !eligible ? "SKIPPED: method must be static"
                        : (active ? "ACTIVE" : "PENDING: call Intrinsic.optimize(...)");
                sb.append("  [").append(status)
                        .append("] @ScalarReplace method ").append(methodLabel(m)).append('\n');
            }
            if (hasNativeIntrinsic) {
                boolean eligible = java.lang.reflect.Modifier.isStatic(m.getModifiers());
                boolean active = eligible && intrinsic.vm.HotSpotMetaspace.isRedirected(m);
                String status = !eligible ? "SKIPPED: method must be static"
                        : (active ? "ACTIVE" : "PENDING: call Intrinsic.optimize(...)");
                sb.append("  [").append(status)
                        .append("] @NativeIntrinsic method ").append(methodLabel(m)).append('\n');
            }
            if ((hasIntrinsicOptimize || registered) && Modifier.isStatic(m.getModifiers())) {
                String report = explainMethod(clazz, m.getName(), MethodType.methodType(m.getReturnType(), m.getParameterTypes()));
                sb.append("  [BYTECODE->LLVM] ").append(methodLabel(m)).append('\n');
                for (String line : report.split("\\R")) {
                    sb.append("    ").append(line).append('\n');
                }
            }
        }
    }

    private static String methodLabel(java.lang.reflect.Method m) {
        return m.getDeclaringClass().getName() + "." + m.getName();
    }

    private static boolean hasAnnotationNamed(java.lang.reflect.AnnotatedElement element, String name) {
        for (java.lang.annotation.Annotation ann : element.getDeclaredAnnotations()) {
            if (ann.annotationType().getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasIntrinsicAnnotations(Class<?> clazz) {
        if (clazz == null) {
            return false;
        }
        try {
            if (clazz.getAnnotation(intrinsic.annotation.Contended.class) != null) return true;
            if (clazz.getAnnotation(jdk.internal.vm.annotation.Contended.class) != null) return true;
            if (clazz.getAnnotation(IntrinsicOptimize.class) != null) return true;
        } catch (Throwable ignored) {
        }
        try {
            for (java.lang.reflect.Field f : clazz.getDeclaredFields()) {
                try {
                    if (f.getAnnotation(intrinsic.annotation.Stable.class) != null) return true;
                    if (f.getAnnotation(intrinsic.annotation.Contended.class) != null) return true;
                    if (f.getAnnotation(jdk.internal.vm.annotation.Stable.class) != null) return true;
                    if (f.getAnnotation(jdk.internal.vm.annotation.Contended.class) != null) return true;
                } catch (Throwable ignored) {
                }
            }
        } catch (LinkageError | SecurityException ignored) {
        }
        try {
            for (java.lang.reflect.Constructor<?> c : clazz.getDeclaredConstructors()) {
                try {
                    if (c.getAnnotation(intrinsic.annotation.IntrinsicCandidate.class) != null) return true;
                    if (c.getAnnotation(intrinsic.annotation.ForceInline.class) != null) return true;
                    if (c.getAnnotation(jdk.internal.vm.annotation.ForceInline.class) != null) return true;
                    if (c.getAnnotation(jdk.internal.vm.annotation.DontInline.class) != null) return true;
                } catch (Throwable ignored) {
                }
            }
        } catch (LinkageError | SecurityException ignored) {
        }
        try {
            for (java.lang.reflect.Method m : clazz.getDeclaredMethods()) {
                try {
                    if (m.getAnnotation(IntrinsicOptimize.class) != null) return true;
                    if (m.getAnnotation(intrinsic.nativeaccess.NativeIntrinsic.class) != null) return true;
                    if (m.getAnnotation(intrinsic.annotation.IntrinsicCandidate.class) != null) return true;
                    if (intrinsic.opt.BytecodePatcher.hasApplicablePass(m)) return true;
                    if (m.getAnnotation(intrinsic.annotation.ForceInline.class) != null) return true;
                    if (m.getAnnotation(jdk.internal.vm.annotation.ForceInline.class) != null) return true;
                    if (m.getAnnotation(jdk.internal.vm.annotation.DontInline.class) != null) return true;
                    if (REGISTERED.containsKey(regKey(clazz, m.getName(), MethodType.methodType(m.getReturnType(), m.getParameterTypes())))) return true;
                } catch (Throwable ignored) {
                }
            }
        } catch (LinkageError | SecurityException ignored) {
        }
        return false;
    }

    private static void collectPackageClasses(ClassLoader loader, String prefix, java.util.Set<Class<?>> out) {
        if (loader == null) return;
        String path = prefix.replace('.', '/');
        try {
            java.util.Enumeration<java.net.URL> resources = loader.getResources(path);
            while (resources.hasMoreElements()) {
                java.net.URL url = resources.nextElement();
                try {
                    if ("file".equals(url.getProtocol())) {
                        java.nio.file.Path root = java.nio.file.Path.of(url.toURI());
                        try (java.util.stream.Stream<java.nio.file.Path> stream = java.nio.file.Files.walk(root)) {
                            stream.filter(p -> p.getFileName().toString().endsWith(".class"))
                                    .forEach(p -> {
                                        String rel = root.relativize(p).toString().replace('/', '.').replace('\\', '.');
                                        if (rel.endsWith(".class")) rel = rel.substring(0, rel.length() - 6);
                                        String className = prefix + rel;
                                        tryLoadClass(loader, className, out);
                                    });
                        }
                    } else if ("jar".equals(url.getProtocol())) {
                        java.net.URLConnection conn = url.openConnection();
                        if (conn instanceof java.net.JarURLConnection jarConn) {
                            // Disable caching so closing this JarFile never closes a shared JVM entry
                            jarConn.setUseCaches(false);
                            try (java.util.jar.JarFile jar = jarConn.getJarFile()) {
                                java.util.Enumeration<java.util.jar.JarEntry> entries = jar.entries();
                                while (entries.hasMoreElements()) {
                                    java.util.jar.JarEntry e = entries.nextElement();
                                    String name = e.getName();
                                    if (name.startsWith(path) && name.endsWith(".class") && !e.isDirectory()) {
                                        String className = name.replace('/', '.').substring(0, name.length() - 6);
                                        if (className.startsWith(prefix)) tryLoadClass(loader, className, out);
                                    }
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void tryLoadClass(ClassLoader loader, String className, java.util.Set<Class<?>> out) {
        try {
            Class<?> c = Class.forName(className, false, loader);
            out.add(c);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Performs one time runtime setup. Safe to call more than once.
     */
    public static void initialize() {
        // Export before any initialization short-circuit so repeat calls from a new caller or context
        // ClassLoader unnamed module also unlock their packages in O(1) without redundant work
        unlockEarlyModules(callerModule());
        Thread current = Thread.currentThread();
        if (initialized || initFailed || initializingThread == current) {
            return;
        }
        synchronized (INIT_LOCK) {
            if (initialized || initFailed || initializingThread == current) {
                return;
            }
            if (IMPL_LOOKUP == null) {
                initFailed = true;
                return;
            }
            initializingThread = current;
            initError = null;
            try {
                // Export before bootstrapUnsafe or any HotSpotVmStructs/HotSpotMetaspace reference so custom
                // ClassLoader unnamed modules (KnotClassLoader, TransformingClassLoader, URLClassLoader) can
                // resolve jdk.internal.misc.Unsafe regardless of initialization order
                bootstrapUnsafe();
                intrinsic.vm.HotSpotMetaspace.unlockContended();
                ClassLoader selfLoader = Intrinsic.class.getClassLoader();
                String[] allVectorClasses = java.util.Arrays.copyOf(BOOTSTRAP_VECTOR_CLASSES, BOOTSTRAP_VECTOR_CLASSES.length + 5);
                allVectorClasses[BOOTSTRAP_VECTOR_CLASSES.length] = CLASS_FLOAT8_NAME;
                allVectorClasses[BOOTSTRAP_VECTOR_CLASSES.length + 1] = CLASS_DOUBLE4_NAME;
                allVectorClasses[BOOTSTRAP_VECTOR_CLASSES.length + 2] = CLASS_LONG4_NAME;
                allVectorClasses[BOOTSTRAP_VECTOR_CLASSES.length + 3] = CLASS_INT16_NAME;
                allVectorClasses[BOOTSTRAP_VECTOR_CLASSES.length + 4] = CLASS_INT8_NAME;
                if (!allLoaded(selfLoader, BOOTSTRAP_EVAL_CLASSES)) {
                    for (String evalClassName : BOOTSTRAP_EVAL_CLASSES) {
                        if (isLoaded(selfLoader, evalClassName)) {
                            continue;
                        }
                        String evalResource = "/" + evalClassName.replace('.', '/') + ".class";
                        Class<?> bootstrapEval = defineOrResolveBootstrapClass(selfLoader, evalClassName, evalResource);
                        if (bootstrapEval.getModule() != bootstrapUnsafeModule) {
                            unlockModule(bootstrapEval.getModule());
                        }
                    }
                }
                if (!allLoaded(selfLoader, allVectorClasses)) {
                    for (String vecClassName : BOOTSTRAP_VECTOR_CLASSES) {
                        if (isLoaded(selfLoader, vecClassName)) {
                            continue;
                        }
                        String vecResource = "/" + vecClassName.replace('.', '/') + ".class";
                        Class<?> bootstrapVec = defineOrResolveBootstrapClass(selfLoader, vecClassName, vecResource);
                        if (bootstrapVec.getModule() != bootstrapUnsafeModule) {
                            unlockModule(bootstrapVec.getModule());
                        }
                    }
                    Class<?> bootstrapFloat8 = defineOrResolveBootstrapClass(selfLoader, CLASS_FLOAT8_NAME, CLASS_FLOAT8_RESOURCE);
                    bootstrapFloat8Module = bootstrapFloat8.getModule();
                    unlockModule(bootstrapFloat8Module);
                    Class<?> bootstrapDouble4 = defineOrResolveBootstrapClass(selfLoader, CLASS_DOUBLE4_NAME, CLASS_DOUBLE4_RESOURCE);
                    if (bootstrapDouble4.getModule() != bootstrapFloat8Module) {
                        unlockModule(bootstrapDouble4.getModule());
                    }
                    Class<?> bootstrapLong4 = defineOrResolveBootstrapClass(selfLoader, CLASS_LONG4_NAME, CLASS_LONG4_RESOURCE);
                    if (bootstrapLong4.getModule() != bootstrapFloat8Module) {
                        unlockModule(bootstrapLong4.getModule());
                    }
                    Class<?> bootstrapInt16 = defineOrResolveBootstrapClass(selfLoader, CLASS_INT16_NAME, CLASS_INT16_RESOURCE);
                    if (bootstrapInt16.getModule() != bootstrapFloat8Module) {
                        unlockModule(bootstrapInt16.getModule());
                    }
                    Class<?> bootstrapInt8 = defineOrResolveBootstrapClass(selfLoader, CLASS_INT8_NAME, CLASS_INT8_RESOURCE);
                    if (bootstrapInt8.getModule() != bootstrapFloat8Module) {
                        unlockModule(bootstrapInt8.getModule());
                    }
                }
                java.util.HashSet<Module> unlocked = new java.util.HashSet<>();
                for (String[] group : BOOTSTRAP_STABLE_GROUPS) {
                    if (DEFINE_CLASS == null) {
                        throw new IllegalStateException("Cannot define bootstrap stable classes because DEFINE_CLASS is unavailable");
                    }
                    if (allLoaded(selfLoader, group)) {
                        continue;
                    }
                    java.util.ArrayList<String> missingNames = new java.util.ArrayList<>(group.length);
                    java.util.ArrayList<byte[]> prepared = new java.util.ArrayList<>(group.length);
                    for (String stableClassName : group) {
                        if (isLoaded(selfLoader, stableClassName)) {
                            continue;
                        }
                        String resource = "/" + stableClassName.replace('.', '/') + ".class";
                        try (InputStream in = Intrinsic.class.getResourceAsStream(resource)) {
                            if (in == null) {
                                throw new IllegalStateException("Missing bootstrap resource: " + resource);
                            }
                            byte[] bytes = in.readAllBytes();
                            bytes = rewriteVmAnnotationMirrors(bytes);
                            missingNames.add(stableClassName);
                            prepared.add(bytes);
                        } catch (RuntimeException e) {
                            throw e;
                        } catch (Throwable t) {
                            throw new IllegalStateException("Failed to prepare bootstrap stable class: " + stableClassName, t);
                        }
                    }
                    for (int gi = 0; gi < missingNames.size(); gi++) {
                        String stableClassName = missingNames.get(gi);
                        byte[] bytes = prepared.get(gi);
                        try {
                            Object defined = DEFINE_CLASS.invokeWithArguments(
                                    stableClassName, bytes, 0, bytes.length, selfLoader, null);
                            if (defined instanceof Class<?> stableClass) {
                                Module m = stableClass.getModule();
                                if (unlocked.add(m)) {
                                    unlockModule(m);
                                }
                            } else {
                                throw new IllegalStateException("DEFINE_CLASS returned non-Class for " + stableClassName);
                            }
                        } catch (RuntimeException e) {
                            if (isLoaded(selfLoader, stableClassName)) {
                                continue;
                            }
                            throw e;
                        } catch (Throwable t) {
                            if (isLoaded(selfLoader, stableClassName)) {
                                continue;
                            }
                            throw new IllegalStateException("Failed to define bootstrap stable class: " + stableClassName, t);
                        }
                    }
                }
                Module self = Intrinsic.class.getModule();
                unlockModule(self);
                ModuleLayer layer = self.getLayer();
                if (layer != null) {
                    for (Module module : layer.modules()) {
                        if (module != self) {
                            unlockModule(module);
                        }
                    }
                }
            } catch (Throwable t) {
                if (initError == null) {
                    initError = t;
                }
            } finally {
                initializingThread = null;
            }
            if (initError == null) {
                initialized = true;
            } else {
                initFailed = true;
            }
        }
    }

    static Throwable initializationError() {
        return initError;
    }

    /**
     * Returns the last class definition error captured by this thread, if any.
     */
    public static Throwable lastDefineError() {
        return LAST_DEFINE_ERROR.get();
    }

    /**
     * Defines a template class into java.base and caches the resulting lookup.
     */
    public static MethodHandles.Lookup defineInJavaBaseCached(Class<?> templateClass) {
        initialize();
        LAST_DEFINE_ERROR.remove();
        if (templateClass == null) {
            return null;
        }
        try {
            return JAVA_BASE_CACHE.get(templateClass);
        } catch (DefineCacheMiss ignored) {
            return null;
        }
    }


    /**
     * Loads a privileged implementation class that matches the template when one is available.
     */
    public static Class<?> loadPrivileged(Class<?> templateClass) {
        initialize();
        LAST_DEFINE_ERROR.remove();
        if (templateClass == null) {
            return null;
        }
        String resource = "/" + templateClass.getName().replace('.', '/') + ".class";
        try (InputStream in = templateClass.getResourceAsStream(resource)) {
            if (in == null) {
                LAST_DEFINE_ERROR.remove();
                return null;
            }
            MethodHandles.Lookup lookup = definePrivilegedHiddenClass(templateClass, in.readAllBytes());
            return lookup == null ? null : lookup.lookupClass();
        } catch (Throwable t) {
            LAST_DEFINE_ERROR.set(t);
            return null;
        }
    }


    /**
     * Defines hidden class bytes next to a host class using the best available privileged path.
     */
    public static MethodHandles.Lookup definePrivilegedHiddenClass(Class<?> hostClass, byte[] classBytes) {
        return definePrivilegedHiddenClass(hostClass, classBytes, true);
    }

    public static MethodHandles.Lookup definePrivilegedHiddenClass(Class<?> hostClass, byte[] classBytes, boolean strongLink) {
        initialize();
        LAST_DEFINE_ERROR.remove();
        if (hostClass == null || classBytes == null) {
            return null;
        }
        try {
            byte[] rewritten = rewriteVmAnnotationMirrors(classBytes);
            return definePrivilegedHiddenClassRaw(hostClass, rewritten, strongLink);
        } catch (Throwable t) {
            LAST_DEFINE_ERROR.set(t);
            return null;
        }
    }

    private static MethodHandles.Lookup definePrivilegedHiddenClassRaw(Class<?> hostClass, byte[] classBytes, boolean strongLink) {
        if (hostClass == null || classBytes == null
                || MAKE_HIDDEN_CLASS_DEFINER == null
                || DEFAULT_DUMPER == null
                || DEFINE_HIDDEN_CLASS_AS_LOOKUP == null) {
            return null;
        }
        try {
            // Define as a hidden class next to hostClass using internal JDK hooks.
            // ACCESS_VM_ANNOTATIONS preserves VM annotation semantics, STRONG_LOADER_LINK keeps loader linkage when requested.
            MethodHandles.Lookup hostLookup = IMPL_LOOKUP.in(hostClass);
            Object dumper = DEFAULT_DUMPER.invokeWithArguments();
            String internalName = classInternalName(classBytes);
            int flags = (strongLink ? STRONG_LOADER_LINK : 0) | ACCESS_VM_ANNOTATIONS;
            Object definer = MAKE_HIDDEN_CLASS_DEFINER.invokeWithArguments(
                    hostLookup, internalName, classBytes, dumper, flags);
            return (MethodHandles.Lookup) DEFINE_HIDDEN_CLASS_AS_LOOKUP.invokeWithArguments(
                    definer, true, null);
        } catch (Throwable t) {
            LAST_DEFINE_ERROR.set(t);
            return null;
        }
    }

    /**
     * Defines a template class into java.base.
     */
    public static MethodHandles.Lookup defineInJavaBase(Class<?> templateClass) {
        initialize();
        LAST_DEFINE_ERROR.remove();
        if (templateClass == null) {
            return null;
        }
        String resource = "/" + templateClass.getName().replace('.', '/') + ".class";
        try (InputStream in = templateClass.getResourceAsStream(resource)) {
            if (in == null) {
                LAST_DEFINE_ERROR.remove();
                return null;
            }
            return defineInJavaBase(in.readAllBytes());
        } catch (Throwable t) {
            LAST_DEFINE_ERROR.set(t);
            return null;
        }
    }

    /**
     * Defines raw class bytes into java.base.
     */
    public static MethodHandles.Lookup defineInJavaBase(byte[] classBytes) {
        initialize();
        LAST_DEFINE_ERROR.remove();
        if (classBytes == null) {
            return null;
        }
        try {
            // Remap the template class into java/lang/invoke so it can be defined in java.base with a trusted package host.
            String oldName = classInternalName(classBytes);
            if (oldName == null) {
                LAST_DEFINE_ERROR.set(new IllegalArgumentException("Could not parse class internal name"));
                return null;
            }
            int slash = oldName.lastIndexOf('/');
            String simpleName = slash < 0 ? oldName : oldName.substring(slash + 1);
            String newName = "java/lang/invoke/" + simpleName;
            ClassDesc oldDesc = ClassDesc.ofInternalName(oldName);
            ClassDesc newDesc = ClassDesc.ofInternalName(newName);
            ClassFile classFile = ClassFile.of();
            ClassModel classModel = classFile.parse(classBytes);
            ClassRemapper remapper = ClassRemapper.of(desc -> {
                if (desc.equals(oldDesc)) {
                    return newDesc;
                }
                if (desc.isClassOrInterface()) {
                    String name = desc.descriptorString();
                    if (name.startsWith("L") && name.endsWith(";")) {
                        String internal = name.substring(1, name.length() - 1);
                        if (internal.startsWith(oldName + "$")) {
                            return ClassDesc.ofInternalName(newName + internal.substring(oldName.length()));
                        }
                    }
                }
                return desc;
            });
            byte[] rewritten = remapper.remapClass(classFile, classModel);
            rewritten = rewriteVmAnnotationMirrors(rewritten);
            return definePrivilegedHiddenClassRaw(MethodHandles.class, rewritten, true);
        } catch (Throwable t) {
            LAST_DEFINE_ERROR.set(t);
            return null;
        }
    }


    /**
     * Binds a static method from a template class after loading its privileged implementation.
     */
    public static MethodHandle bindStatic(Class<?> templateClass, String methodName) {
        return bindStatic(templateClass, methodName, null);
    }

    /**
     * Binds a static method with an explicit method type.
     */
    public static MethodHandle bindStatic(Class<?> templateClass, String methodName, MethodType type) {
        return bindStatic(templateClass, methodName, type, new Object[0]);
    }

    /**
     * Binds a static method and optionally inserts leading arguments.
     */
    public static MethodHandle bindStatic(Class<?> templateClass, String methodName, MethodType type, Object... leadingArgs) {
        initialize();
        if (templateClass == null) {
            throw new IllegalArgumentException("templateClass is null");
        }
        if (methodName == null || methodName.isBlank()) {
            throw new IllegalArgumentException("methodName is null/blank for " + templateClass.getName());
        }
        if (leadingArgs == null) {
            throw new IllegalArgumentException("leadingArgs is null for " + templateClass.getName() + "#" + methodName);
        }
        LAST_DEFINE_ERROR.remove();
        MethodHandles.Lookup lookup = defineInJavaBaseCached(templateClass);
        if (lookup == null) {
            Throwable err = LAST_DEFINE_ERROR.get();
            throw new IntrinsicDefineException("Failed to define template in java.base: " + templateClass.getName()
                    + (err == null ? " (class resource missing)" : ""), err);
        }
        Class<?> hidden = lookup.lookupClass();
        Method method = resolveStaticMethod(hidden, methodName, type);
        try {
            MethodHandle handle = lookup.unreflect(method);
            if (leadingArgs.length > 0) {
                if (leadingArgs.length > handle.type().parameterCount()) {
                    throw new IllegalArgumentException("Too many leading args (" + leadingArgs.length + ") for "
                            + hidden.getName() + "#" + methodName + " " + handle.type());
                }
                handle = MethodHandles.insertArguments(handle, 0, leadingArgs);
            }
            return handle;
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            debugLog("Intrinsic.bindStatic " + hidden.getName() + "#" + methodName, t);
            throw new IntrinsicDefineException("Failed to bind " + hidden.getName() + "#" + methodName, t);
        }
    }

    /**
     * Opens internal JDK modules used by Intrinsic.
     */
    public static void unlock() {
        Class<?> caller = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).getCallerClass();
        unlockModule(caller.getModule());
    }


    private static Module callerModule() {
        try {
            return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                    .walk(frames -> frames
                            .map(StackWalker.StackFrame::getDeclaringClass)
                            .filter(clazz -> clazz != Intrinsic.class)
                            .map(Class::getModule)
                            .findFirst()
                            .orElse(null));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void unlockEarlyModules(Module callerModule) {
        unlockEarlyModule(Intrinsic.class.getModule());
        ClassLoader selfLoader = Intrinsic.class.getClassLoader();
        Module unsafeModule = bootstrapUnsafeModule;
        if (unsafeModule == null && isLoaded(selfLoader, CLASS_UNSAFE_NAME)) {
            try {
                unsafeModule = Class.forName(CLASS_UNSAFE_NAME, false, selfLoader).getModule();
            } catch (Throwable ignored) {
            }
        }
        unlockEarlyModule(unsafeModule);
        unlockEarlyModule(callerModule);
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        if (contextLoader != null) {
            unlockEarlyModule(contextLoader.getUnnamedModule());
        }
    }

    private static void unlockEarlyModule(Module target) {
        if (target != null && EARLY_UNLOCKED_MODULES.add(target)) {
            exportUnlockedPackages(target);
        }
    }

    private static void exportUnlockedPackages(Module target) {
        if (target == null) {
            return;
        }
        Module base = Object.class.getModule();
        for (String pkg : BASE_UNLOCKED_PACKAGES) {
            invoke(ADD_EXPORTS, base, pkg, target);
            invoke(ADD_OPENS, base, pkg, target);
        }
        Optional<Module> jvmci = ModuleLayer.boot().findModule(MODULE_JVMCI);
        if (jvmci.isPresent()) {
            Module jvmciModule = jvmci.get();
            for (String pkg : JVMCI_UNLOCKED_PACKAGES) {
                if (jvmciModule.getPackages().contains(pkg)) {
                    invoke(ADD_EXPORTS, jvmciModule, pkg, target);
                    invoke(ADD_OPENS, jvmciModule, pkg, target);
                }
            }
            if (target.isNamed()) {
                invoke(ADD_READS, target, jvmciModule);
            }
        }
    }

    /**
     * Exports and opens required {@code java.base}, {@code jdk.internal.vm.ci} and {@code jdk.incubator.vector} packages to {@code target}, adds read edges, and enables native access.
     */
    public static void unlockModule(Module target) {
        if (target == null) {
            return;
        }
        exportUnlockedPackages(target);
        Module vector = VECTOR_MODULE;
        if (vector != null) {
            invoke(ADD_EXPORTS, vector, PACKAGE_VECTOR, target);
            invoke(ADD_READS, target, vector);
        }
        if (target.isNamed()) {
            Module unsafeMod = bootstrapUnsafeModule;
            if (unsafeMod != null && unsafeMod != target) {
                invoke(ADD_READS, target, unsafeMod);
            }
            Module float8Mod = bootstrapFloat8Module;
            if (float8Mod != null && float8Mod != target && float8Mod != unsafeMod) {
                invoke(ADD_READS, target, float8Mod);
            }
            invoke(ADD_ENABLE_NATIVE_ACCESS, target);
        } else {
            invoke(ADD_ENABLE_NATIVE_ACCESS_ALL_UNNAMED);
        }
    }

    private static MethodHandles.Lookup lookupImplLookup() {
        Throwable unsafeError = null;
        if (!Boolean.getBoolean("intrinsic.forceNativeBootstrap")) {
            try {
                Class<?> sunUnsafeClass = Class.forName("sun.misc.Unsafe");
                Field theUnsafe = sunUnsafeClass.getDeclaredField("theUnsafe");
                theUnsafe.setAccessible(true);
                Object sunUnsafe = theUnsafe.get(null);
                Field implField = MethodHandles.Lookup.class.getDeclaredField("IMPL_LOOKUP");
                Object base = sunUnsafeClass.getMethod("staticFieldBase", Field.class).invoke(sunUnsafe, implField);
                long offset = (long) sunUnsafeClass.getMethod("staticFieldOffset", Field.class).invoke(sunUnsafe, implField);
                return (MethodHandles.Lookup) sunUnsafeClass.getMethod("getObject", Object.class, long.class)
                        .invoke(sunUnsafe, base, offset);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError vme) {
                    throw vme;
                }
                unsafeError = t;
                debugLog("lookupImplLookup sun.misc.Unsafe", t);
            }
        }
        try {
            MethodHandles.Lookup lookup = NativeBootstrap.loadImplLookup();
            if (lookup != null) {
                return lookup;
            }
            Throwable nbCause = NativeBootstrap.lastFailureCause();
            if (nbCause != null) {
                if (unsafeError != null && unsafeError != nbCause) {
                    nbCause.addSuppressed(unsafeError);
                }
                if (initError == null) {
                    initError = nbCause;
                } else if (initError != nbCause) {
                    initError.addSuppressed(nbCause);
                }
                debugLog("lookupImplLookup native bootstrap", nbCause);
                return null;
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError vme) {
                throw vme;
            }
            if (unsafeError != null && unsafeError != t) {
                t.addSuppressed(unsafeError);
            }
            if (initError == null) {
                initError = t;
            }
            debugLog("lookupImplLookup native bootstrap", t);
            return null;
        }
        if (initError == null) {
            initError = unsafeError;
        }
        return null;
    }

    private static MethodHandle findVirtual(Class<?> owner, String name, Class<?> returnType, Class<?>... parameters) {
        if (IMPL_LOOKUP == null) {
            return null;
        }
        try {
            return IMPL_LOOKUP.findVirtual(owner, name, MethodType.methodType(returnType, parameters));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static MethodHandle findStatic(String ownerName, String name, Class<?> returnType, Class<?>... parameters) {
        if (IMPL_LOOKUP == null) {
            return null;
        }
        try {
            Class<?> owner = Class.forName(ownerName, false, null);
            return IMPL_LOOKUP.findStatic(owner, name, MethodType.methodType(returnType, parameters));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static MethodHandle findInstanceNoArg(Class<?> owner, String name) {
        if (IMPL_LOOKUP == null) {
            return null;
        }
        try {
            for (Method method : owner.getDeclaredMethods()) {
                if (method.getName().equals(name)
                        && !Modifier.isStatic(method.getModifiers())
                        && method.getParameterCount() == 0) {
                    return IMPL_LOOKUP.findVirtual(owner, name, MethodType.methodType(method.getReturnType()));
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static MethodHandle findStaticNoArg(Class<?> owner, String name) {
        if (IMPL_LOOKUP == null) {
            return null;
        }
        try {
            for (Method method : owner.getDeclaredMethods()) {
                if (method.getName().equals(name)
                        && Modifier.isStatic(method.getModifiers())
                        && method.getParameterCount() == 0) {
                    return IMPL_LOOKUP.findStatic(owner, name, MethodType.methodType(method.getReturnType()));
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static MethodHandle findStaticNoArg(String ownerName, String name) {
        if (IMPL_LOOKUP == null) {
            return null;
        }
        try {
            return findStaticNoArg(Class.forName(ownerName, false, null), name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static MethodHandle resolveDefineClassHandle() {
        if (IMPL_LOOKUP == null) {
            return null;
        }
        Class<?> unsafeClass;
        try {
            unsafeClass = Class.forName(PACKAGE_UNSAFE + ".Unsafe", false, null);
        } catch (Throwable ignored) {
            return null;
        }
        Object unsafeInstance = null;
        try {
            MethodHandle getter = IMPL_LOOKUP.findStaticGetter(unsafeClass, "theUnsafe", unsafeClass);
            unsafeInstance = getter.invokeWithArguments();
        } catch (Throwable ignored) {
            try {
                MethodHandle getUnsafe = IMPL_LOOKUP.findStatic(unsafeClass, "getUnsafe",
                        MethodType.methodType(unsafeClass));
                unsafeInstance = getUnsafe.invokeWithArguments();
            } catch (Throwable ignoredAgain) {
            }
        }
        if (unsafeInstance == null) {
            return null;
        }
        try {
            MethodHandle defineClass = IMPL_LOOKUP.findVirtual(unsafeClass, "defineClass",
                    MethodType.methodType(Class.class, String.class, byte[].class, int.class, int.class,
                            ClassLoader.class, ProtectionDomain.class));
            return defineClass.bindTo(unsafeInstance);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Module resolveVectorModule() {
        Optional<Module> bootModule = ModuleLayer.boot().findModule(MODULE_VECTOR);
        if (bootModule.isPresent()) {
            return bootModule.get();
        }
        if (LOAD_MODULE == null) {
            return null;
        }
        try {
            Object loaded = LOAD_MODULE.invokeWithArguments(MODULE_VECTOR);
            return loaded instanceof Module module ? module : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static MethodHandle resolveMakeHiddenClassDefiner() {
        if (IMPL_LOOKUP == null) {
            return null;
        }
        try {
            Class<?> dumperClass = Class.forName("jdk.internal.util.ClassFileDumper", false, null);
            Class<?> definerClass = Class.forName("java.lang.invoke.MethodHandles$Lookup$ClassDefiner", false, null);
            return findVirtual(MethodHandles.Lookup.class, "makeHiddenClassDefiner", definerClass,
                    String.class, byte[].class, dumperClass, int.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static MethodHandle resolveDefaultDumper() {
        if (IMPL_LOOKUP == null) {
            return null;
        }
        try {
            Class<?> dumperClass = Class.forName("jdk.internal.util.ClassFileDumper", false, null);
            return IMPL_LOOKUP.findStaticGetter(MethodHandles.Lookup.class, "DEFAULT_DUMPER", dumperClass);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static MethodHandle resolveDefineClassAsLookup() {
        if (IMPL_LOOKUP == null) {
            return null;
        }
        try {
            Class<?> definerClass = Class.forName("java.lang.invoke.MethodHandles$Lookup$ClassDefiner", false, null);
            return findVirtual(definerClass, "defineClassAsLookup", MethodHandles.Lookup.class,
                    boolean.class, Object.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String classInternalName(byte[] bytes) {
        try {
            int count = readUnsignedShort(bytes, 8);
            Object[] strings = new Object[count];
            int[] classNames = new int[count];
            int index = 10;
            for (int i = 1; i < count; i++) {
                int tag = bytes[index++] & 0xff;
                if (tag == 1) {
                    int length = readUnsignedShort(bytes, index);
                    index += 2;
                    try (java.io.DataInputStream dis = new java.io.DataInputStream(
                            new java.io.ByteArrayInputStream(bytes, index - 2, length + 2))) {
                        strings[i] = dis.readUTF();
                    }
                    index += length;
                } else if (tag == 7) {
                    classNames[i] = readUnsignedShort(bytes, index);
                    index += 2;
                } else if (tag == 3 || tag == 4) {
                    index += 4;
                } else if (tag == 5 || tag == 6) {
                    index += 8;
                    i++;
                } else if (tag == 8 || tag == 16 || tag == 19 || tag == 20) {
                    index += 2;
                } else if (tag == 9 || tag == 10 || tag == 11 || tag == 12 || tag == 17 || tag == 18) {
                    index += 4;
                } else if (tag == 15) {
                    index += 3;
                } else {
                    return null;
                }
            }
            index += 2;
            int thisClass = readUnsignedShort(bytes, index);
            int nameIndex = classNames[thisClass];
            return strings[nameIndex] instanceof String name ? name : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int readUnsignedShort(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xff) << 8) | (bytes[offset + 1] & 0xff);
    }

    private static boolean isLoaded(ClassLoader loader, String className) {
        if (loader == null) {
            try {
                Class.forName(className, false, null);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
        if (FIND_LOADED_CLASS == null) {
            return false;
        }
        try {
            return FIND_LOADED_CLASS.invokeWithArguments(loader, className) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean allLoaded(ClassLoader loader, String[] classNames) {
        for (String name : classNames) {
            if (!isLoaded(loader, name)) {
                return false;
            }
        }
        return true;
    }

    private static boolean anyLoaded(ClassLoader loader, String[] classNames) {
        for (String name : classNames) {
            if (isLoaded(loader, name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Bootstrap unsafe.
     */
    public static void bootstrapUnsafe() {
        if (bootstrapUnsafeModule != null) {
            return;
        }
        synchronized (INIT_LOCK) {
            if (bootstrapUnsafeModule != null) {
                return;
            }
            ClassLoader selfLoader = Intrinsic.class.getClassLoader();
            if (!anyLoaded(selfLoader, new String[]{CLASS_UNSAFE_NAME})) {
                Class<?> bootstrapUnsafe = defineBootstrapUnsafe();
                if (bootstrapUnsafe != null) {
                    bootstrapUnsafeModule = bootstrapUnsafe.getModule();
                    unlockModule(bootstrapUnsafeModule);
                }
            } else {
                try {
                    Class<?> existing = Class.forName(CLASS_UNSAFE_NAME, false, selfLoader);
                    bootstrapUnsafeModule = existing.getModule();
                    unlockModule(bootstrapUnsafeModule);
                } catch (Throwable t) {
                    debugLog("bootstrapUnsafe resolve existing", t);
                }
            }
        }
    }

    private static Class<?> defineBootstrapUnsafe() {
        return defineBootstrapClass(CLASS_UNSAFE_NAME, CLASS_UNSAFE_RESOURCE, null);
    }

    private static Class<?> defineBootstrapClass(String className, String resource, ClassLoader loader) {
        if (DEFINE_CLASS == null) {
            return null;
        }
        try (InputStream in = Intrinsic.class.getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            byte[] bytes = in.readAllBytes();
            bytes = rewriteVmAnnotationMirrors(bytes);
            Object defined = DEFINE_CLASS.invokeWithArguments(
                    className, bytes, 0, bytes.length, loader, null);
            return defined instanceof Class<?> type ? type : null;
        } catch (Throwable t) {
            debugLog("defineBootstrapClass " + className, t);
            return null;
        }
    }

    private static Class<?> defineOrResolveBootstrapClass(ClassLoader selfLoader, String className, String resource) throws Exception {
        if (isLoaded(selfLoader, className)) {
            return Class.forName(className, false, selfLoader);
        }
        Class<?> defined = defineBootstrapClass(className, resource, selfLoader);
        if (defined == null) {
            try {
                return Class.forName(className, false, selfLoader);
            } catch (Throwable ignored) {
            }
            try {
                return Class.forName(className, false, null);
            } catch (Throwable ignored) {
            }
            throw new IllegalStateException("Failed to define bootstrap class: " + className);
        }
        return defined;
    }

    private static Method resolveStaticMethod(Class<?> owner, String name, MethodType type) {
        List<Method> matches = new ArrayList<>();
        for (Method method : owner.getDeclaredMethods()) {
            if (method.getName().equals(name) && Modifier.isStatic(method.getModifiers())) {
                matches.add(method);
            }
        }
        if (matches.isEmpty()) {
            throw new IllegalArgumentException("No static method '" + name + "' found on " + owner.getName());
        }
        if (type != null) {
            for (Method method : matches) {
                if (MethodType.methodType(method.getReturnType(), method.getParameterTypes()).equals(type)) {
                    return method;
                }
            }
            throw new IllegalArgumentException("No static method '" + name + "' with type " + type + " on "
                    + owner.getName() + "; candidates: " + methodSignatures(matches));
        }
        if (matches.size() > 1) {
            throw new IllegalArgumentException("Ambiguous static method '" + name + "' on " + owner.getName()
                    + "; candidates: " + methodSignatures(matches) + " (pass MethodType)");
        }
        return matches.get(0);
    }

    private static String methodSignatures(List<Method> methods) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < methods.size(); i++) {
            if (i > 0) sb.append(", ");
            Method m = methods.get(i);
            sb.append(m.getReturnType().getSimpleName()).append('(');
            Class<?>[] params = m.getParameterTypes();
            for (int j = 0; j < params.length; j++) {
                if (j > 0) sb.append(',');
                sb.append(params[j].getSimpleName());
            }
            sb.append(')');
        }
        return sb.toString();
    }

    private static byte[] rewriteVmAnnotationMirrors(byte[] classBytes) {
        ClassFile classFile = ClassFile.of();
        ClassModel model = classFile.parse(classBytes);
        return classFile.transformClass(model, (cb, ce) -> {
            switch (ce) {
                case RuntimeVisibleAnnotationsAttribute attr -> {
                    List<Annotation> visible = new ArrayList<>(rewriteAnnotations(attr.annotations()));
                    model.findAttribute(java.lang.classfile.Attributes.runtimeInvisibleAnnotations()).ifPresent(invis ->
                            visible.addAll(promotedMirrorAnnotations(invis.annotations())));
                    cb.with(RuntimeVisibleAnnotationsAttribute.of(visible));
                }
                case RuntimeInvisibleAnnotationsAttribute attr -> {
                    List<Annotation> invisible = remainingInvisibleAnnotations(attr.annotations());
                    if (!invisible.isEmpty()) cb.with(RuntimeInvisibleAnnotationsAttribute.of(invisible));
                    if (model.findAttribute(java.lang.classfile.Attributes.runtimeVisibleAnnotations()).isEmpty()) {
                        List<Annotation> promoted = promotedMirrorAnnotations(attr.annotations());
                        if (!promoted.isEmpty()) cb.with(RuntimeVisibleAnnotationsAttribute.of(promoted));
                    }
                }
                case RuntimeVisibleTypeAnnotationsAttribute attr -> {
                    List<java.lang.classfile.TypeAnnotation> visible = new ArrayList<>(rewriteTypeAnnotations(attr.annotations()));
                    model.findAttribute(java.lang.classfile.Attributes.runtimeInvisibleTypeAnnotations()).ifPresent(invis ->
                            visible.addAll(promotedMirrorTypeAnnotations(invis.annotations())));
                    cb.with(RuntimeVisibleTypeAnnotationsAttribute.of(visible));
                }
                case RuntimeInvisibleTypeAnnotationsAttribute attr -> {
                    List<java.lang.classfile.TypeAnnotation> invisible = remainingInvisibleTypeAnnotations(attr.annotations());
                    if (!invisible.isEmpty()) cb.with(RuntimeInvisibleTypeAnnotationsAttribute.of(invisible));
                    if (model.findAttribute(java.lang.classfile.Attributes.runtimeVisibleTypeAnnotations()).isEmpty()) {
                        List<java.lang.classfile.TypeAnnotation> promoted = promotedMirrorTypeAnnotations(attr.annotations());
                        if (!promoted.isEmpty()) cb.with(RuntimeVisibleTypeAnnotationsAttribute.of(promoted));
                    }
                }
                case MethodModel method -> cb.transformMethod(method, (mb, me) -> {
                    switch (me) {
                        case RuntimeVisibleAnnotationsAttribute attr -> {
                            List<Annotation> visible = new ArrayList<>(rewriteAnnotations(attr.annotations()));
                            method.findAttribute(java.lang.classfile.Attributes.runtimeInvisibleAnnotations()).ifPresent(invis ->
                                    visible.addAll(promotedMirrorAnnotations(invis.annotations())));
                            mb.with(RuntimeVisibleAnnotationsAttribute.of(visible));
                        }
                        case RuntimeInvisibleAnnotationsAttribute attr -> {
                            List<Annotation> invisible = remainingInvisibleAnnotations(attr.annotations());
                            if (!invisible.isEmpty()) mb.with(RuntimeInvisibleAnnotationsAttribute.of(invisible));
                            if (method.findAttribute(java.lang.classfile.Attributes.runtimeVisibleAnnotations()).isEmpty()) {
                                List<Annotation> promoted = promotedMirrorAnnotations(attr.annotations());
                                if (!promoted.isEmpty()) mb.with(RuntimeVisibleAnnotationsAttribute.of(promoted));
                            }
                        }
                        case RuntimeVisibleParameterAnnotationsAttribute attr -> {
                            List<List<Annotation>> visible = new ArrayList<>(rewriteParameterAnnotations(attr.parameterAnnotations()));
                            method.findAttribute(java.lang.classfile.Attributes.runtimeInvisibleParameterAnnotations()).ifPresent(invis ->
                                    mergePromotedParameterAnnotations(visible, invis.parameterAnnotations()));
                            mb.with(RuntimeVisibleParameterAnnotationsAttribute.of(visible));
                        }
                        case RuntimeInvisibleParameterAnnotationsAttribute attr -> {
                            List<List<Annotation>> invisible = remainingInvisibleParameterAnnotations(attr.parameterAnnotations());
                            if (hasAnyAnnotations(invisible)) mb.with(RuntimeInvisibleParameterAnnotationsAttribute.of(invisible));
                            if (method.findAttribute(java.lang.classfile.Attributes.runtimeVisibleParameterAnnotations()).isEmpty()) {
                                List<List<Annotation>> promoted = promotedMirrorParameterAnnotations(attr.parameterAnnotations());
                                if (hasAnyAnnotations(promoted)) mb.with(RuntimeVisibleParameterAnnotationsAttribute.of(promoted));
                            }
                        }
                        case RuntimeVisibleTypeAnnotationsAttribute attr -> {
                            List<java.lang.classfile.TypeAnnotation> visible = new ArrayList<>(rewriteTypeAnnotations(attr.annotations()));
                            method.findAttribute(java.lang.classfile.Attributes.runtimeInvisibleTypeAnnotations()).ifPresent(invis ->
                                    visible.addAll(promotedMirrorTypeAnnotations(invis.annotations())));
                            mb.with(RuntimeVisibleTypeAnnotationsAttribute.of(visible));
                        }
                        case RuntimeInvisibleTypeAnnotationsAttribute attr -> {
                            List<java.lang.classfile.TypeAnnotation> invisible = remainingInvisibleTypeAnnotations(attr.annotations());
                            if (!invisible.isEmpty()) mb.with(RuntimeInvisibleTypeAnnotationsAttribute.of(invisible));
                            if (method.findAttribute(java.lang.classfile.Attributes.runtimeVisibleTypeAnnotations()).isEmpty()) {
                                List<java.lang.classfile.TypeAnnotation> promoted = promotedMirrorTypeAnnotations(attr.annotations());
                                if (!promoted.isEmpty()) mb.with(RuntimeVisibleTypeAnnotationsAttribute.of(promoted));
                            }
                        }
                        default -> mb.with(me);
                    }
                });
                case FieldModel field -> cb.transformField(field, (fb, fe) -> {
                    switch (fe) {
                        case RuntimeVisibleAnnotationsAttribute attr -> {
                            List<Annotation> visible = new ArrayList<>(rewriteAnnotations(attr.annotations()));
                            field.findAttribute(java.lang.classfile.Attributes.runtimeInvisibleAnnotations()).ifPresent(invis ->
                                    visible.addAll(promotedMirrorAnnotations(invis.annotations())));
                            fb.with(RuntimeVisibleAnnotationsAttribute.of(visible));
                        }
                        case RuntimeInvisibleAnnotationsAttribute attr -> {
                            List<Annotation> invisible = remainingInvisibleAnnotations(attr.annotations());
                            if (!invisible.isEmpty()) fb.with(RuntimeInvisibleAnnotationsAttribute.of(invisible));
                            if (field.findAttribute(java.lang.classfile.Attributes.runtimeVisibleAnnotations()).isEmpty()) {
                                List<Annotation> promoted = promotedMirrorAnnotations(attr.annotations());
                                if (!promoted.isEmpty()) fb.with(RuntimeVisibleAnnotationsAttribute.of(promoted));
                            }
                        }
                        case RuntimeVisibleTypeAnnotationsAttribute attr -> {
                            List<java.lang.classfile.TypeAnnotation> visible = new ArrayList<>(rewriteTypeAnnotations(attr.annotations()));
                            field.findAttribute(java.lang.classfile.Attributes.runtimeInvisibleTypeAnnotations()).ifPresent(invis ->
                                    visible.addAll(promotedMirrorTypeAnnotations(invis.annotations())));
                            fb.with(RuntimeVisibleTypeAnnotationsAttribute.of(visible));
                        }
                        case RuntimeInvisibleTypeAnnotationsAttribute attr -> {
                            List<java.lang.classfile.TypeAnnotation> invisible = remainingInvisibleTypeAnnotations(attr.annotations());
                            if (!invisible.isEmpty()) fb.with(RuntimeInvisibleTypeAnnotationsAttribute.of(invisible));
                            if (field.findAttribute(java.lang.classfile.Attributes.runtimeVisibleTypeAnnotations()).isEmpty()) {
                                List<java.lang.classfile.TypeAnnotation> promoted = promotedMirrorTypeAnnotations(attr.annotations());
                                if (!promoted.isEmpty()) fb.with(RuntimeVisibleTypeAnnotationsAttribute.of(promoted));
                            }
                        }
                        default -> fb.with(fe);
                    }
                });
                default -> cb.with(ce);
            }
        });
    }

    private static List<Annotation> promotedMirrorAnnotations(List<Annotation> original) {
        List<Annotation> out = new ArrayList<>();
        for (Annotation ann : original) {
            ClassDesc mapped = mapMirrorDesc(ann.classSymbol());
            if (mapped != ann.classSymbol()) {
                out.add(rewriteAnnotation(ann));
            }
        }
        return out;
    }

    private static List<Annotation> remainingInvisibleAnnotations(List<Annotation> original) {
        List<Annotation> out = new ArrayList<>();
        for (Annotation ann : original) {
            if (mapMirrorDesc(ann.classSymbol()) == ann.classSymbol()) {
                out.add(rewriteAnnotation(ann));
            }
        }
        return out;
    }

    private static List<java.lang.classfile.TypeAnnotation> promotedMirrorTypeAnnotations(List<java.lang.classfile.TypeAnnotation> original) {
        List<java.lang.classfile.TypeAnnotation> out = new ArrayList<>();
        for (java.lang.classfile.TypeAnnotation ta : original) {
            Annotation ann = ta.annotation();
            if (mapMirrorDesc(ann.classSymbol()) != ann.classSymbol()) {
                out.add(java.lang.classfile.TypeAnnotation.of(ta.targetInfo(), ta.targetPath(), rewriteAnnotation(ann)));
            }
        }
        return out;
    }

    private static List<java.lang.classfile.TypeAnnotation> remainingInvisibleTypeAnnotations(List<java.lang.classfile.TypeAnnotation> original) {
        List<java.lang.classfile.TypeAnnotation> out = new ArrayList<>();
        for (java.lang.classfile.TypeAnnotation ta : original) {
            Annotation ann = ta.annotation();
            if (mapMirrorDesc(ann.classSymbol()) == ann.classSymbol()) {
                out.add(java.lang.classfile.TypeAnnotation.of(ta.targetInfo(), ta.targetPath(), rewriteAnnotation(ann)));
            }
        }
        return out;
    }

    private static List<List<Annotation>> promotedMirrorParameterAnnotations(List<List<Annotation>> original) {
        List<List<Annotation>> out = new ArrayList<>(original.size());
        for (List<Annotation> params : original) {
            out.add(promotedMirrorAnnotations(params));
        }
        return out;
    }

    private static List<List<Annotation>> remainingInvisibleParameterAnnotations(List<List<Annotation>> original) {
        List<List<Annotation>> out = new ArrayList<>(original.size());
        for (List<Annotation> params : original) {
            out.add(remainingInvisibleAnnotations(params));
        }
        return out;
    }

    private static void mergePromotedParameterAnnotations(List<List<Annotation>> visible, List<List<Annotation>> invisible) {
        while (visible.size() < invisible.size()) {
            visible.add(List.of());
        }
        for (int i = 0; i < invisible.size(); i++) {
            List<Annotation> promoted = promotedMirrorAnnotations(invisible.get(i));
            if (promoted.isEmpty()) continue;
            List<Annotation> merged = new ArrayList<>(visible.get(i));
            merged.addAll(promoted);
            visible.set(i, merged);
        }
    }

    private static boolean hasAnyAnnotations(List<List<Annotation>> paramAnns) {
        for (List<Annotation> list : paramAnns) {
            if (!list.isEmpty()) return true;
        }
        return false;
    }

    private static List<Annotation> rewriteAnnotations(List<Annotation> annotations) {
        boolean changed = false;
        List<Annotation> out = new ArrayList<>(annotations.size());
        for (Annotation annotation : annotations) {
            Annotation rewritten = rewriteAnnotation(annotation);
            changed |= rewritten != annotation;
            out.add(rewritten);
        }
        return changed ? out : annotations;
    }

    private static Annotation rewriteAnnotation(Annotation annotation) {
        ClassDesc mapped = mapMirrorDesc(annotation.classSymbol());
        boolean changed = mapped != annotation.classSymbol();
        List<AnnotationElement> elements = new ArrayList<>(annotation.elements().size());
        for (AnnotationElement element : annotation.elements()) {
            AnnotationValue rewrittenValue = rewriteAnnotationValue(element.value());
            changed |= rewrittenValue != element.value();
            elements.add(rewrittenValue == element.value() ? element : AnnotationElement.of(element.name(), rewrittenValue));
        }
        if (!changed) {
            return annotation;
        }
        return Annotation.of(mapped, elements);
    }

    private static AnnotationValue rewriteAnnotationValue(AnnotationValue value) {
        return switch (value) {
            case AnnotationValue.OfAnnotation ann -> {
                Annotation rewritten = rewriteAnnotation(ann.annotation());
                yield rewritten == ann.annotation() ? value : AnnotationValue.ofAnnotation(rewritten);
            }
            case AnnotationValue.OfArray arr -> {
                boolean changed = false;
                List<AnnotationValue> values = new ArrayList<>(arr.values().size());
                for (AnnotationValue item : arr.values()) {
                    AnnotationValue rewritten = rewriteAnnotationValue(item);
                    changed |= rewritten != item;
                    values.add(rewritten);
                }
                yield changed ? AnnotationValue.ofArray(values) : value;
            }
            default -> value;
        };
    }

    private static List<java.lang.classfile.TypeAnnotation> rewriteTypeAnnotations(List<java.lang.classfile.TypeAnnotation> annotations) {
        boolean changed = false;
        List<java.lang.classfile.TypeAnnotation> out = new ArrayList<>(annotations.size());
        for (java.lang.classfile.TypeAnnotation annotation : annotations) {
            Annotation rewritten = rewriteAnnotation(annotation.annotation());
            if (rewritten != annotation.annotation()) {
                changed = true;
                out.add(java.lang.classfile.TypeAnnotation.of(annotation.targetInfo(), annotation.targetPath(), rewritten));
            } else {
                out.add(annotation);
            }
        }
        return changed ? out : annotations;
    }

    private static List<List<Annotation>> rewriteParameterAnnotations(List<List<Annotation>> parameterAnnotations) {
        boolean changed = false;
        List<List<Annotation>> out = new ArrayList<>(parameterAnnotations.size());
        for (List<Annotation> annotations : parameterAnnotations) {
            List<Annotation> rewritten = rewriteAnnotations(annotations);
            changed |= rewritten != annotations;
            out.add(rewritten);
        }
        return changed ? out : parameterAnnotations;
    }

    private static ClassDesc mapMirrorDesc(ClassDesc desc) {
        String replacement = VM_ANNOTATION_MIRRORS.get(desc.descriptorString());
        return replacement == null ? desc : ClassDesc.ofDescriptor(replacement);
    }

    private static void debugLog(String context, Throwable t) {
        if (DEBUG) {
            System.err.println("[Intrinsic] " + context + ": " + t);
        }
    }

    private static void invoke(MethodHandle handle, Object... arguments) {
        if (handle == null) {
            return;
        }
        try {
            handle.invokeWithArguments(arguments);
        } catch (Throwable t) {
            debugLog("Intrinsic.invoke", t);
        }
    }
}

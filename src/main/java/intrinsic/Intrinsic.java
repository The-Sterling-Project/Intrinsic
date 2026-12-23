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
import jdk.internal.classfile.components.ClassRemapper;

public final class Intrinsic {
    private static final String MODULE_VECTOR = "jdk.incubator.vector";
    private static final String PACKAGE_UNSAFE = "jdk.internal.misc";
    private static final String PACKAGE_VM_ANNOTATION = "jdk.internal.vm.annotation";
    private static final String PACKAGE_CLASSFILE_COMPONENTS = "jdk.internal.classfile.components";
    private static final String PACKAGE_VECTOR = "jdk.incubator.vector";
    private static final String CLASS_UNSAFE_RESOURCE = "/intrinsic/internal/misc/Unsafe.class";
    private static final String CLASS_UNSAFE_NAME = "intrinsic.internal.misc.Unsafe";
    private static final String CLASS_FLOAT8_RESOURCE = "/intrinsic/vector/IntrinsicFloat8.class";
    private static final String CLASS_FLOAT8_NAME = "intrinsic.vector.IntrinsicFloat8";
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
    private static volatile boolean initialized;
    private static volatile Module bootstrapUnsafeModule;
    private static volatile Module bootstrapFloat8Module;
    private static final boolean DEBUG = Boolean.getBoolean("intrinsic.debug");
    private static volatile Throwable initError;
    private static final ThreadLocal<Throwable> LAST_DEFINE_ERROR = new ThreadLocal<>();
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

    public static void initialize() {
        if (initialized) {
            return;
        }
        synchronized (INIT_LOCK) {
            if (initialized) {
                return;
            }
            try {
                Class<?> bootstrapUnsafe = defineBootstrapUnsafe();
                if (bootstrapUnsafe != null) {
                    bootstrapUnsafeModule = bootstrapUnsafe.getModule();
                    unlockModule(bootstrapUnsafeModule);
                }
                Class<?> bootstrapFloat8 = defineBootstrapClass(CLASS_FLOAT8_NAME, CLASS_FLOAT8_RESOURCE);
                if (bootstrapFloat8 != null) {
                    bootstrapFloat8Module = bootstrapFloat8.getModule();
                    unlockModule(bootstrapFloat8Module);
                }
                ClassLoader selfLoader = Intrinsic.class.getClassLoader();
                java.util.HashSet<Module> unlocked = new java.util.HashSet<>();
                for (String[] group : BOOTSTRAP_STABLE_GROUPS) {
                    if (anyLoaded(selfLoader, group)) {
                        continue;
                    }
                    java.util.ArrayList<byte[]> prepared = new java.util.ArrayList<>(group.length);
                    boolean ok = true;
                    for (String stableClassName : group) {
                        String resource = "/" + stableClassName.replace('.', '/') + ".class";
                        try (InputStream in = Intrinsic.class.getResourceAsStream(resource)) {
                            if (in == null) {
                                debugLog("bootstrapGroup missing " + stableClassName, new IllegalStateException("Missing bootstrap resource: " + resource));
                                ok = false;
                                break;
                            }
                            byte[] bytes = in.readAllBytes();
                            bytes = rewriteVmAnnotationMirrors(bytes);
                            prepared.add(bytes);
                        } catch (Throwable t) {
                            debugLog("bootstrapGroup prepare " + stableClassName, t);
                            ok = false;
                            break;
                        }
                    }
                    if (!ok || prepared.size() != group.length) {
                        continue;
                    }
                    for (int gi = 0; gi < group.length; gi++) {
                        String stableClassName = group[gi];
                        byte[] bytes = prepared.get(gi);
                        try {
                            if (DEFINE_CLASS == null) {
                                break;
                            }
                            Object defined = DEFINE_CLASS.invokeWithArguments(
                                    stableClassName, bytes, 0, bytes.length, null, null);
                            if (defined instanceof Class<?> stableClass) {
                                Module m = stableClass.getModule();
                                if (unlocked.add(m)) {
                                    unlockModule(m);
                                }
                            } else {
                                debugLog("bootstrapGroup define " + stableClassName,
                                        new IllegalStateException("DEFINE_CLASS returned non-Class for " + stableClassName));
                                break;
                            }
                        } catch (Throwable t) {
                            debugLog("bootstrapGroup define " + stableClassName, t);
                            break;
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
            }
            initialized = true;
        }
    }

    static Throwable initializationError() {
        return initError;
    }

    public static Throwable lastDefineError() {
        return LAST_DEFINE_ERROR.get();
    }

    public static MethodHandles.Lookup defineInJavaBaseCached(Class<?> templateClass) {
        initialize();
        if (templateClass == null) {
            return null;
        }
        try {
            return JAVA_BASE_CACHE.get(templateClass);
        } catch (DefineCacheMiss ignored) {
            return null;
        }
    }


    public static Class<?> loadPrivileged(Class<?> templateClass) {
        initialize();
        LAST_DEFINE_ERROR.remove();
        if (templateClass == null) {
            return null;
        }
        String resource = "/" + templateClass.getName().replace('.', '/') + ".class";
        try (InputStream in = templateClass.getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            MethodHandles.Lookup lookup = definePrivilegedHiddenClass(templateClass, in.readAllBytes());
            return lookup == null ? null : lookup.lookupClass();
        } catch (Throwable t) {
            LAST_DEFINE_ERROR.set(t);
            return null;
        }
    }


    public static MethodHandles.Lookup definePrivilegedHiddenClass(Class<?> hostClass, byte[] classBytes) {
        initialize();
        LAST_DEFINE_ERROR.remove();
        if (hostClass == null || classBytes == null) {
            return null;
        }
        try {
            byte[] rewritten = rewriteVmAnnotationMirrors(classBytes);
            return definePrivilegedHiddenClassRaw(hostClass, rewritten);
        } catch (Throwable t) {
            LAST_DEFINE_ERROR.set(t);
            return null;
        }
    }

    private static MethodHandles.Lookup definePrivilegedHiddenClassRaw(Class<?> hostClass, byte[] classBytes) {
        if (hostClass == null || classBytes == null
                || MAKE_HIDDEN_CLASS_DEFINER == null
                || DEFAULT_DUMPER == null
                || DEFINE_HIDDEN_CLASS_AS_LOOKUP == null) {
            return null;
        }
        try {
            MethodHandles.Lookup hostLookup = IMPL_LOOKUP.in(hostClass);
            Object dumper = DEFAULT_DUMPER.invokeWithArguments();
            String internalName = classInternalName(classBytes);
            Object definer = MAKE_HIDDEN_CLASS_DEFINER.invokeWithArguments(
                    hostLookup, internalName, classBytes, dumper, ACCESS_VM_ANNOTATIONS);
            return (MethodHandles.Lookup) DEFINE_HIDDEN_CLASS_AS_LOOKUP.invokeWithArguments(
                    definer, true, null);
        } catch (Throwable t) {
            LAST_DEFINE_ERROR.set(t);
            return null;
        }
    }

    public static MethodHandles.Lookup defineInJavaBase(Class<?> templateClass) {
        initialize();
        if (templateClass == null) {
            return null;
        }
        String resource = "/" + templateClass.getName().replace('.', '/') + ".class";
        try (InputStream in = templateClass.getResourceAsStream(resource)) {
            if (in == null) {
                return null;
            }
            return defineInJavaBase(in.readAllBytes());
        } catch (Throwable t) {
            LAST_DEFINE_ERROR.set(t);
            return null;
        }
    }

    public static MethodHandles.Lookup defineInJavaBase(byte[] classBytes) {
        initialize();
        LAST_DEFINE_ERROR.remove();
        if (classBytes == null) {
            return null;
        }
        try {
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
            return definePrivilegedHiddenClassRaw(MethodHandles.class, rewritten);
        } catch (Throwable t) {
            LAST_DEFINE_ERROR.set(t);
            return null;
        }
    }


    public static MethodHandle bindStatic(Class<?> templateClass, String methodName) {
        return bindStatic(templateClass, methodName, null);
    }

    public static MethodHandle bindStatic(Class<?> templateClass, String methodName, MethodType type) {
        return bindStatic(templateClass, methodName, type, new Object[0]);
    }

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
        MethodHandles.Lookup lookup = defineInJavaBaseCached(templateClass);
        if (lookup == null) {
            throw new IntrinsicDefineException("Failed to define template in java.base: " + templateClass.getName(), LAST_DEFINE_ERROR.get());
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

    public static void unlock() {
        Class<?> caller = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).getCallerClass();
        unlockModule(caller.getModule());
    }


    public static void unlockModule(Module target) {
        if (target == null) {
            return;
        }
        Module base = Object.class.getModule();
        invoke(ADD_EXPORTS, base, PACKAGE_UNSAFE, target);
        invoke(ADD_OPENS, base, PACKAGE_UNSAFE, target);
        invoke(ADD_EXPORTS, base, PACKAGE_VM_ANNOTATION, target);
        invoke(ADD_OPENS, base, PACKAGE_VM_ANNOTATION, target);
        invoke(ADD_EXPORTS, base, PACKAGE_CLASSFILE_COMPONENTS, target);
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
            if (initError == null) {
                initError = t;
            }
            debugLog("lookupImplLookup", t);
            return null;
        }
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
                    strings[i] = new String(bytes, index, length, java.nio.charset.StandardCharsets.UTF_8);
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

    private static boolean anyLoaded(ClassLoader loader, String[] classNames) {
        if (loader == null || FIND_LOADED_CLASS == null) {
            return false;
        }
        for (String name : classNames) {
            try {
                if (FIND_LOADED_CLASS.invokeWithArguments(loader, name) != null) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static Class<?> defineBootstrapUnsafe() {
        return defineBootstrapClass(CLASS_UNSAFE_NAME, CLASS_UNSAFE_RESOURCE);
    }

    private static Class<?> defineBootstrapClass(String className, String resource) {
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
                    className, bytes, 0, bytes.length, null, null);
            return defined instanceof Class<?> type ? type : null;
        } catch (Throwable t) {
            debugLog("defineBootstrapClass " + className, t);
            return null;
        }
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
                case RuntimeVisibleTypeAnnotationsAttribute attr ->
                        cb.with(RuntimeVisibleTypeAnnotationsAttribute.of(rewriteTypeAnnotations(attr.annotations())));
                case RuntimeInvisibleTypeAnnotationsAttribute attr ->
                        cb.with(RuntimeInvisibleTypeAnnotationsAttribute.of(rewriteTypeAnnotations(attr.annotations())));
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
                        case RuntimeVisibleParameterAnnotationsAttribute attr ->
                                mb.with(RuntimeVisibleParameterAnnotationsAttribute.of(rewriteParameterAnnotations(attr.parameterAnnotations())));
                        case RuntimeInvisibleParameterAnnotationsAttribute attr ->
                                mb.with(RuntimeInvisibleParameterAnnotationsAttribute.of(rewriteParameterAnnotations(attr.parameterAnnotations())));
                        case RuntimeVisibleTypeAnnotationsAttribute attr ->
                                mb.with(RuntimeVisibleTypeAnnotationsAttribute.of(rewriteTypeAnnotations(attr.annotations())));
                        case RuntimeInvisibleTypeAnnotationsAttribute attr ->
                                mb.with(RuntimeInvisibleTypeAnnotationsAttribute.of(rewriteTypeAnnotations(attr.annotations())));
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
                        case RuntimeVisibleTypeAnnotationsAttribute attr ->
                                fb.with(RuntimeVisibleTypeAnnotationsAttribute.of(rewriteTypeAnnotations(attr.annotations())));
                        case RuntimeInvisibleTypeAnnotationsAttribute attr ->
                                fb.with(RuntimeInvisibleTypeAnnotationsAttribute.of(rewriteTypeAnnotations(attr.annotations())));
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

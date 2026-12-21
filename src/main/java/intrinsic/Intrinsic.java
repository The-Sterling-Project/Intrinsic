package intrinsic;

import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.constant.ClassDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.security.ProtectionDomain;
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
            } catch (Throwable ignored) {
            }
            initialized = true;
        }
    }


    public static Class<?> loadPrivileged(Class<?> templateClass) {
        initialize();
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
        } catch (Throwable ignored) {
            return null;
        }
    }


    public static MethodHandles.Lookup definePrivilegedHiddenClass(Class<?> hostClass, byte[] classBytes) {
        initialize();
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
        } catch (Throwable ignored) {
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
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static MethodHandles.Lookup defineInJavaBase(byte[] classBytes) {
        initialize();
        if (classBytes == null) {
            return null;
        }
        try {
            String oldName = classInternalName(classBytes);
            if (oldName == null) {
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
            return definePrivilegedHiddenClass(MethodHandles.class, rewritten);
        } catch (Throwable ignored) {
            return null;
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
        } catch (Throwable ignored) {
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
            Object defined = DEFINE_CLASS.invokeWithArguments(
                    className, bytes, 0, bytes.length, null, null);
            return defined instanceof Class<?> type ? type : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void invoke(MethodHandle handle, Object... arguments) {
        if (handle == null) {
            return;
        }
        try {
            handle.invokeWithArguments(arguments);
        } catch (Throwable ignored) {
        }
    }
}

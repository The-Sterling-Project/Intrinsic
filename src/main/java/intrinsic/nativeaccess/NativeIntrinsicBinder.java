package intrinsic.nativeaccess;

import intrinsic.Intrinsic;
import java.lang.classfile.Annotation;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.foreign.Arena;
import java.lang.foreign.AddressLayout;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.Cleaner;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class NativeIntrinsicBinder {
    private static final Cleaner CLEANER = Cleaner.create();
    private static volatile MethodHandle CLEAR_CACHE;
    private static final Object CLEAR_CACHE_LOCK = new Object();
    private NativeIntrinsicBinder() {
    }

    public static void enableNativeAccess(Module module) {
        if (module == null) {
            throw new IllegalArgumentException("module is null");
        }
        Intrinsic.initialize();
        Intrinsic.unlockModule(module);
        try {
            if (!module.isNativeAccessEnabled()) {
                String name = module.isNamed() ? module.getName() : "unnamed module " + module;
                throw new IllegalStateException("Native access was not enabled for module: " + name);
            }
        } catch (Throwable t) {
            if (t instanceof RuntimeException re) throw re;
            throw new IllegalStateException("Failed to verify native access for module: " + module, t);
        }
    }

    public static MethodHandle bind(Class<?> owner, String methodName, FunctionDescriptor descriptor) {
        return bind(owner, methodName, null, descriptor);
    }

    public static MethodHandle bind(Class<?> owner, String methodName, MethodType methodType, FunctionDescriptor descriptor) {
        if (owner == null) throw new IllegalArgumentException("owner is null");
        if (methodName == null || methodName.isBlank()) throw new IllegalArgumentException("methodName is null/blank");
        if (descriptor == null) throw new IllegalArgumentException("descriptor is null for " + owner.getName() + "#" + methodName);

        Method method = findAnnotatedMethod(owner, methodName, methodType);
        NativeIntrinsic ann = method.getAnnotation(NativeIntrinsic.class);
        if (ann == null) {
            throw new IllegalArgumentException("Method is not annotated with @NativeIntrinsic: " + signature(method));
        }
        validateSupportedTypes(method);
        validateCriticalOptions(ann, descriptor);
        enableNativeAccess(owner.getModule());

        Throwable failure;
        try {
            Optional<MemorySegment> symbol = lookupSymbol(owner, ann);
            if (symbol.isPresent()) {
                Linker.Option[] options = ann.critical() ? new Linker.Option[]{Linker.Option.critical(ann.allowHeapAccess())} : new Linker.Option[0];
                MethodHandle downcall = Linker.nativeLinker().downcallHandle(symbol.get(), descriptor, options);
                downcall = adaptForJavaSignature(downcall, method, descriptor, ann.allowHeapAccess());
                return wrapTrampoline(downcall);
            }
            failure = new IllegalStateException("Native symbol not found: " + ann.symbol()
                    + (ann.library().isBlank() ? "" : " in library '" + ann.library() + "'"));
        } catch (Throwable t) {
            failure = t;
        }

        String fallback = ann.fallback();
        if (fallback != null && !fallback.isBlank()) {
            try {
                MethodType mt = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
                Method fallbackMethod = resolveFallbackMethod(owner, fallback, mt);
                MethodHandle mh = unreflectFallback(owner, fallbackMethod);
                return wrapTrampoline(mh.asType(mt));
            } catch (Throwable t) {
                NativeBindingException ex = new NativeBindingException("Failed to bind native symbol '" + ann.symbol()
                        + "' and fallback '" + fallback + "' for " + signature(method), failure);
                ex.addSuppressed(t);
                throw ex;
            }
        }

        if (failure instanceof RuntimeException re) throw re;
        throw new NativeBindingException("Failed to bind native symbol '" + ann.symbol() + "' for " + signature(method), failure);
    }

    public static MethodHandle bindMachineCode(byte[] machineCode, FunctionDescriptor descriptor, boolean critical, boolean allowHeapAccess) {
        if (machineCode == null || machineCode.length == 0) throw new IllegalArgumentException("machineCode is empty");
        if (descriptor == null) throw new IllegalArgumentException("descriptor is null");
        if (allowHeapAccess && !critical) throw new IllegalArgumentException("allowHeapAccess requires critical=true");
        Intrinsic.initialize();
        enableNativeAccess(NativeIntrinsicBinder.class.getModule());

        MemorySegment code = allocateExecutable(machineCode);
        try {
            Linker.Option[] options = critical ? new Linker.Option[]{Linker.Option.critical(allowHeapAccess)} : new Linker.Option[0];
            MethodHandle downcall = Linker.nativeLinker().downcallHandle(code, descriptor, options);
            MethodHandle wrapped = wrapTrampoline(downcall);
            // Register downcall (not wrapped) so a derived handle (e.g. insertArguments) keeps code alive.
            CLEANER.register(downcall, new ExecutableReleaser(code));
            return wrapped;
        } catch (Throwable t) {
            freeExecutableQuietly(code);
            if (t instanceof RuntimeException re) throw re;
            throw new NativeBindingException("Failed to bind machine code downcall", t);
        }
    }

    private static final class ExecutableReleaser implements Runnable {
        private final MemorySegment page;
        private ExecutableReleaser(MemorySegment page) { this.page = page; }
        @Override public void run() { freeExecutableQuietly(page); }
    }

    public static <T> T create(Class<T> specInterface) {
        if (specInterface == null) throw new IllegalArgumentException("specInterface is null");
        if (!specInterface.isInterface()) throw new IllegalArgumentException("specInterface must be an interface: " + specInterface.getName());
        Intrinsic.initialize();
        enableNativeAccess(specInterface.getModule());

        Method[] abstracts = Arrays.stream(specInterface.getMethods())
                .filter(m -> Modifier.isAbstract(m.getModifiers()))
                .sorted(Comparator.comparing(Method::getName)
                        .thenComparing(m -> MethodType.methodType(m.getReturnType(), m.getParameterTypes()).toMethodDescriptorString()))
                .toArray(Method[]::new);
        if (abstracts.length == 0) {
            throw new IllegalArgumentException("No abstract methods found on " + specInterface.getName());
        }

        MethodHandle[] targets = new MethodHandle[abstracts.length];
        for (int i = 0; i < abstracts.length; i++) {
            Method method = abstracts[i];
            NativeIntrinsic ann = method.getAnnotation(NativeIntrinsic.class);
            if (ann == null) {
                throw new IllegalArgumentException("Missing @NativeIntrinsic on " + signature(method));
            }
            validateSupportedTypes(method);
            FunctionDescriptor descriptor = descriptorFor(method, ann);
            validateCriticalOptions(ann, descriptor);
            Throwable failure;
            try {
                Optional<MemorySegment> symbol = lookupSymbol(specInterface, ann);
                if (symbol.isPresent()) {
                    Linker.Option[] options = ann.critical() ? new Linker.Option[]{Linker.Option.critical(ann.allowHeapAccess())} : new Linker.Option[0];
                    MethodHandle downcall = Linker.nativeLinker().downcallHandle(symbol.get(), descriptor, options);
                    targets[i] = adaptForJavaSignature(downcall, method, descriptor, ann.allowHeapAccess());
                    continue;
                }
                failure = new IllegalStateException("Native symbol not found: " + ann.symbol()
                        + (ann.library().isBlank() ? "" : " in library '" + ann.library() + "'"));
            } catch (Throwable t) {
                failure = t;
            }
            String fallback = ann.fallback();
            if (fallback != null && !fallback.isBlank()) {
                try {
                    MethodType mt = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
                    Method fallbackMethod = resolveFallbackMethod(specInterface, fallback, mt);
                    MethodHandle mh = unreflectFallback(specInterface, fallbackMethod);
                    targets[i] = mh.asType(mt);
                    continue;
                } catch (Throwable t) {
                    NativeBindingException ex = new NativeBindingException("Failed to bind native symbol '" + ann.symbol()
                            + "' and fallback '" + fallback + "' for " + signature(method), failure);
                    ex.addSuppressed(t);
                    throw ex;
                }
            }
            if (failure instanceof RuntimeException re) throw re;
            throw new NativeBindingException("Failed to bind native symbol '" + ann.symbol() + "' for " + signature(method), failure);
        }

        try {
            Class<?> impl = generateInterfaceImpl(specInterface, abstracts, targets);
            Object instance = impl.getDeclaredConstructor().newInstance();
            return specInterface.cast(instance);
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new NativeBindingException("Failed to create native intrinsic implementation for " + specInterface.getName(), t);
        }
    }

    private static void validateSupportedTypes(Method method) {
        if (method.getReturnType().isArray()) {
            throw new IllegalArgumentException("Array return types are unsupported for " + signature(method));
        }
        for (Class<?> p : method.getParameterTypes()) {
            if (p == boolean[].class) {
                throw new IllegalArgumentException("boolean[] parameter is not supported by MemorySegment.ofArray for " + signature(method));
            }
        }
    }

    private static void validateCriticalOptions(NativeIntrinsic ann, FunctionDescriptor descriptor) {
        if (ann.allowHeapAccess() && !ann.critical()) {
            throw new IllegalArgumentException("allowHeapAccess=true requires critical=true for symbol " + ann.symbol());
        }
        if (descriptor == null) throw new IllegalArgumentException("descriptor is null");
    }

    private static final Map<Class<?>, WeakReference<Class<?>>> BASE_INVOKERS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final AtomicLong TRAMPOLINE_ID = new AtomicLong();

    static Class<?> baseInvokerFor(Object impl) {
        if (impl == null) return null;
        WeakReference<Class<?>> ref = BASE_INVOKERS.get(impl.getClass());
        return ref == null ? null : ref.get();
    }

    private static MethodHandle wrapTrampoline(MethodHandle target) {
        if (target == null) throw new IllegalArgumentException("target is null");
        MethodType type = target.type();
        try {
            String name = "NativeTrampoline$$" + TRAMPOLINE_ID.incrementAndGet();
            ClassDesc owner = ClassDesc.ofInternalName("java/lang/invoke/" + name);
            ClassDesc mhDesc = ClassDesc.ofDescriptor("Ljava/lang/invoke/MethodHandle;");
            MethodTypeDesc mtd = methodTypeDesc(type);
            byte[] bytes = ClassFile.of().build(owner, clb -> {
                clb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
                clb.withField("TARGET", mhDesc, fb -> fb.withFlags(ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC)
                        .with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(ClassDesc.ofDescriptor("Ljdk/internal/vm/annotation/Stable;")))));
                clb.withMethod("invoke", mtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL, mb -> {
                    mb.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(ClassDesc.ofDescriptor("Ljdk/internal/vm/annotation/ForceInline;"))));
                    mb.withCode(cb -> {
                        cb.getstatic(owner, "TARGET", mhDesc);
                        int slot = 0;
                        for (Class<?> p : type.parameterList()) {
                            loadArg(cb, p, slot);
                            slot += (p == long.class || p == double.class) ? 2 : 1;
                        }
                        cb.invokevirtual(mhDesc, "invokeExact", mtd);
                        returnResult(cb, type.returnType());
                    });
                });
            });
            MethodHandles.Lookup lookup = Intrinsic.definePrivilegedHiddenClass(MethodHandles.class, bytes);
            if (lookup == null) throw new IllegalStateException("Failed to define trampoline in java.base");
            Class<?> impl = lookup.lookupClass();
            lookup.findStaticSetter(impl, "TARGET", MethodHandle.class).invokeExact(target);
            // invoker is already looked up with 'type'; no asType adapter needed.
            return lookup.findStatic(impl, "invoke", type);
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to wrap native target in stable trampoline", t);
        }
    }

    private static FunctionDescriptor descriptorFor(Method method, NativeIntrinsic ann) {
        Class<?>[] params = method.getParameterTypes();
        MemoryLayout[] argLayouts = new MemoryLayout[params.length];
        for (int i = 0; i < params.length; i++) {
            argLayouts[i] = layoutFor(method, params[i], ann.allowHeapAccess(), i);
        }
        Class<?> ret = method.getReturnType();
        if (ret == void.class) return FunctionDescriptor.ofVoid(argLayouts);
        return FunctionDescriptor.of(layoutFor(method, ret, false, -1), argLayouts);
    }

    private static MemoryLayout layoutFor(Method method, Class<?> type, boolean allowHeapArrays, int argIndex) {
        if (type == void.class) throw new IllegalArgumentException("void is not a layout type for " + signature(method));
        if (type == byte.class) return ValueLayout.JAVA_BYTE;
        if (type == short.class) return ValueLayout.JAVA_SHORT;
        if (type == char.class) return ValueLayout.JAVA_CHAR;
        if (type == int.class) return ValueLayout.JAVA_INT;
        if (type == long.class) return ValueLayout.JAVA_LONG;
        if (type == float.class) return ValueLayout.JAVA_FLOAT;
        if (type == double.class) return ValueLayout.JAVA_DOUBLE;
        if (type == boolean.class) return ValueLayout.JAVA_BOOLEAN;
        if (type == MemorySegment.class) return ValueLayout.ADDRESS;
        if (type.isArray() && type.getComponentType().isPrimitive()) {
            if (argIndex < 0) {
                throw new IllegalArgumentException("Array return types are unsupported for " + signature(method));
            }
            if (type.getComponentType() == boolean.class) {
                throw new IllegalArgumentException("boolean[] parameter is not supported by MemorySegment.ofArray for " + signature(method));
            }
            if (!allowHeapArrays) {
                throw new IllegalArgumentException("Primitive array parameter requires allowHeapAccess=true for " + signature(method));
            }
            return ValueLayout.ADDRESS;
        }
        String where = argIndex < 0 ? "return type" : "parameter " + argIndex;
        throw new IllegalArgumentException("Unsupported " + where + " " + type.getName() + " for " + signature(method));
    }

    private static Method resolveFallbackMethod(Class<?> owner, String name, MethodType type) throws NoSuchMethodException {
        for (Method m : owner.getMethods()) {
            if (m.getName().equals(name) && Modifier.isStatic(m.getModifiers())) {
                MethodType mt = MethodType.methodType(m.getReturnType(), m.getParameterTypes());
                if (mt.equals(type)) return m;
            }
        }
        for (Method m : owner.getDeclaredMethods()) {
            if (m.getName().equals(name) && Modifier.isStatic(m.getModifiers())) {
                MethodType mt = MethodType.methodType(m.getReturnType(), m.getParameterTypes());
                if (mt.equals(type)) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        throw new NoSuchMethodException("No static fallback " + owner.getName() + "#" + name + " with type " + type);
    }

    private static Class<?> generateInterfaceImpl(Class<?> specInterface, Method[] methods, MethodHandle[] targets) throws Throwable {
        String base = "NativeIntrinsicImpl$$" + sanitize(specInterface.getSimpleName()) + "$$" + TRAMPOLINE_ID.incrementAndGet();
        ClassDesc owner = ClassDesc.ofInternalName("java/lang/invoke/" + base);
        ClassDesc mhDesc = ClassDesc.ofDescriptor("Ljava/lang/invoke/MethodHandle;");
        ClassDesc mhArrayDesc = ClassDesc.ofDescriptor("[Ljava/lang/invoke/MethodHandle;");

        byte[] baseBytes = ClassFile.of().build(owner, clb -> {
            clb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            clb.withField("TARGETS", mhArrayDesc, fb -> fb.withFlags(ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL)
                    .with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(ClassDesc.ofDescriptor("Ljdk/internal/vm/annotation/Stable;")))));
            clb.withMethod(ConstantDescs.CLASS_INIT_NAME, MethodTypeDesc.of(ConstantDescs.CD_void), ClassFile.ACC_STATIC, mb -> mb.withCode(cb -> {
                cb.loadConstant(methods.length);
                cb.anewarray(mhDesc);
                cb.putstatic(owner, "TARGETS", mhArrayDesc);
                cb.return_();
            }));
            for (int i = 0; i < methods.length; i++) {
                final int idx = i;
                Method method = methods[i];
                MethodType type = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
                MethodTypeDesc mtd = methodTypeDesc(type);
                clb.withMethod("invoke" + idx, mtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL, mb -> {
                    mb.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(ClassDesc.ofDescriptor("Ljdk/internal/vm/annotation/ForceInline;"))));
                    mb.withCode(cb -> {
                        cb.getstatic(owner, "TARGETS", mhArrayDesc);
                        cb.loadConstant(idx);
                        cb.aaload();
                        cb.checkcast(mhDesc);
                        int slot = 0;
                        for (Class<?> p : type.parameterList()) {
                            loadArg(cb, p, slot);
                            slot += (p == long.class || p == double.class) ? 2 : 1;
                        }
                        cb.invokevirtual(mhDesc, "invokeExact", mtd);
                        returnResult(cb, type.returnType());
                    });
                });
            }
        });

        MethodHandles.Lookup baseLookup = Intrinsic.definePrivilegedHiddenClass(MethodHandles.class, baseBytes);
        if (baseLookup == null) throw new NativeBindingException("Failed to define generated intrinsic invoker in java.base");
        Class<?> baseClass = baseLookup.lookupClass();
        MethodHandle[] slot = (MethodHandle[]) baseLookup.findStaticGetter(baseClass, "TARGETS", MethodHandle[].class).invoke();
        System.arraycopy(targets, 0, slot, 0, targets.length);

        MethodHandle[] invokers = new MethodHandle[methods.length];
        for (int i = 0; i < methods.length; i++) {
            MethodType type = MethodType.methodType(methods[i].getReturnType(), methods[i].getParameterTypes());
            invokers[i] = baseLookup.findStatic(baseClass, "invoke" + i, type);
        }

        ClassDesc iface = ClassDesc.ofDescriptor(specInterface.descriptorString());
        String implName = base + "$$AppImpl";
        MethodHandles.Lookup ifaceLookup;
        try {
            ifaceLookup = MethodHandles.privateLookupIn(specInterface, MethodHandles.lookup());
        } catch (Throwable t) {
            Module selfMod = NativeIntrinsicBinder.class.getModule();
            Module specMod = specInterface.getModule();
            if (Modifier.isPublic(specInterface.getModifiers())
                    && specMod.isExported(specInterface.getPackageName(), selfMod)
                    && selfMod.canRead(specMod)) {
                ifaceLookup = MethodHandles.lookup();
            } else {
                throw new NativeBindingException("Cannot define implementation for inaccessible interface " + specInterface.getName(), t);
            }
        }
        String pkg = ifaceLookup.lookupClass().getPackageName();
        String pkgPrefix = (pkg == null || pkg.isEmpty()) ? "" : (pkg.replace('.', '/') + "/");
        ClassDesc implOwner = ClassDesc.ofInternalName(pkgPrefix + implName);
        byte[] implBytes = ClassFile.of().build(implOwner, clb -> {
            clb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            clb.withInterfaceSymbols(iface);
            clb.withMethod(ConstantDescs.INIT_NAME, MethodTypeDesc.of(ConstantDescs.CD_void), ClassFile.ACC_PUBLIC, mb -> mb.withCode(cb -> {
                cb.aload(0);
                cb.invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, MethodTypeDesc.of(ConstantDescs.CD_void));
                cb.return_();
            }));
            for (int i = 0; i < methods.length; i++) {
                final int idx = i;
                Method method = methods[i];
                MethodType type = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
                MethodTypeDesc mtd = methodTypeDesc(type);
                clb.withMethod(method.getName(), mtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL, mb -> mb.withCode(cb -> {
                    cb.loadConstant(java.lang.constant.DynamicConstantDesc.ofNamed(
                            java.lang.constant.ConstantDescs.BSM_CLASS_DATA_AT,
                            java.lang.constant.ConstantDescs.DEFAULT_NAME,
                            mhDesc,
                            idx));
                    int s = 1;
                    for (Class<?> p : type.parameterList()) {
                        loadArg(cb, p, s);
                        s += (p == long.class || p == double.class) ? 2 : 1;
                    }
                    cb.invokevirtual(mhDesc, "invokeExact", mtd);
                    returnResult(cb, type.returnType());
                }));
            }
        });
        MethodHandles.Lookup implLookup = ifaceLookup.defineHiddenClassWithClassData(implBytes, List.of(invokers), true, MethodHandles.Lookup.ClassOption.NESTMATE);
        Class<?> impl = implLookup.lookupClass();
        BASE_INVOKERS.put(impl, new WeakReference<>(baseClass));
        return impl;
    }

    private static MethodTypeDesc methodTypeDesc(MethodType type) {
        ClassDesc ret = classDesc(type.returnType());
        ClassDesc[] args = new ClassDesc[type.parameterCount()];
        for (int i = 0; i < args.length; i++) args[i] = classDesc(type.parameterType(i));
        return MethodTypeDesc.of(ret, args);
    }

    private static ClassDesc classDesc(Class<?> type) {
        if (type == void.class) return ConstantDescs.CD_void;
        if (type == boolean.class) return ConstantDescs.CD_boolean;
        if (type == byte.class) return ConstantDescs.CD_byte;
        if (type == short.class) return ConstantDescs.CD_short;
        if (type == char.class) return ConstantDescs.CD_char;
        if (type == int.class) return ConstantDescs.CD_int;
        if (type == long.class) return ConstantDescs.CD_long;
        if (type == float.class) return ConstantDescs.CD_float;
        if (type == double.class) return ConstantDescs.CD_double;
        return ClassDesc.ofDescriptor(type.descriptorString());
    }

    private static void loadArg(CodeBuilder cb, Class<?> type, int slot) {
        if (!type.isPrimitive()) { cb.aload(slot); return; }
        if (type == int.class || type == boolean.class || type == byte.class || type == short.class || type == char.class) cb.iload(slot);
        else if (type == long.class) cb.lload(slot);
        else if (type == float.class) cb.fload(slot);
        else if (type == double.class) cb.dload(slot);
        else throw new IllegalArgumentException("Unsupported primitive: " + type);
    }

    private static void returnResult(CodeBuilder cb, Class<?> type) {
        if (type == void.class) { cb.return_(); return; }
        if (!type.isPrimitive()) { cb.areturn(); return; }
        if (type == int.class || type == boolean.class || type == byte.class || type == short.class || type == char.class) cb.ireturn();
        else if (type == long.class) cb.lreturn();
        else if (type == float.class) cb.freturn();
        else if (type == double.class) cb.dreturn();
        else throw new IllegalArgumentException("Unsupported primitive: " + type);
    }

    private static String sanitize(String s) {
        if (s == null || s.isEmpty()) return "Spec";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(Character.isJavaIdentifierPart(c) ? c : '_');
        }
        return sb.length() == 0 ? "Spec" : sb.toString();
    }

    private static MethodHandle adaptForJavaSignature(MethodHandle downcall, Method method, FunctionDescriptor descriptor, boolean allowHeapAccess) throws IllegalAccessException, NoSuchMethodException {
        if (method.getReturnType().isArray()) {
            throw new IllegalArgumentException("Array return types are unsupported for " + signature(method));
        }
        for (Class<?> p : method.getParameterTypes()) {
            if (p == boolean[].class) {
                throw new IllegalArgumentException("boolean[] parameter is not supported by MemorySegment.ofArray for " + signature(method));
            }
        }
        List<MemoryLayout> argLayouts = descriptor.argumentLayouts();
        Class<?>[] params = method.getParameterTypes();
        if (argLayouts.size() != params.length) {
            throw new IllegalArgumentException("Descriptor arity " + argLayouts.size() + " does not match method arity " + params.length + " for " + signature(method));
        }
        MethodHandle adapted = downcall;
        MethodHandle[] filters = new MethodHandle[params.length];
        boolean needsFilter = false;
        for (int i = 0; i < params.length; i++) {
            Class<?> param = params[i];
            MemoryLayout layout = argLayouts.get(i);
            if (isPrimitiveArray(param)) {
                if (!(layout instanceof AddressLayout)) {
                    throw new IllegalArgumentException("Primitive array parameter " + param.getName() + " requires ADDRESS layout for " + signature(method));
                }
                if (!allowHeapAccess) {
                    throw new IllegalArgumentException("Primitive array parameter " + param.getName() + " requires allowHeapAccess=true for " + signature(method));
                }
                filters[i] = MethodHandles.publicLookup().findStatic(MemorySegment.class, "ofArray", MethodType.methodType(MemorySegment.class, param));
                needsFilter = true;
            }
        }
        if (needsFilter) {
            adapted = MethodHandles.filterArguments(adapted, 0, filters);
        }
        return adapted.asType(MethodType.methodType(method.getReturnType(), method.getParameterTypes()));
    }

    private static boolean isPrimitiveArray(Class<?> type) {
        return type.isArray() && type.getComponentType().isPrimitive() && type.getComponentType() != boolean.class;
    }

    private static Optional<MemorySegment> lookupSymbol(Class<?> owner, NativeIntrinsic ann) {
        String symbol = ann.symbol();
        if (symbol == null || symbol.isBlank()) throw new IllegalArgumentException("symbol is blank on " + owner.getName());
        String lib = ann.library();
        if (lib == null || lib.isBlank()) {
            SymbolLookup lookup = Linker.nativeLinker().defaultLookup();
            Optional<MemorySegment> s = lookup.find(symbol);
            if (s.isPresent()) return s;
            return SymbolLookup.loaderLookup().find(symbol);
        }
        try {
            Arena arena = Arena.global();
            SymbolLookup lookup;
            Path path = Path.of(lib);
            if (path.isAbsolute() || lib.contains("/") || lib.contains("\\")) {
                lookup = SymbolLookup.libraryLookup(path, arena);
            } else {
                lookup = SymbolLookup.libraryLookup(lib, arena);
            }
            return lookup.find(symbol);
        } catch (IllegalArgumentException | SecurityException | LinkageError ignored) {
            return Optional.empty();
        }
    }

    private static MethodHandle unreflectFallback(Class<?> owner, Method fallbackMethod) throws IllegalAccessException {
        try {
            return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).unreflect(fallbackMethod);
        } catch (IllegalAccessException | SecurityException ignored) {
            fallbackMethod.setAccessible(true);
            return MethodHandles.lookup().unreflect(fallbackMethod);
        }
    }

    private static Method findAnnotatedMethod(Class<?> owner, String methodName, MethodType methodType) {
        Method found = null;
        for (Method m : owner.getDeclaredMethods()) {
            if (!m.getName().equals(methodName) || !m.isAnnotationPresent(NativeIntrinsic.class)) {
                continue;
            }
            if (methodType != null) {
                MethodType mt = MethodType.methodType(m.getReturnType(), m.getParameterTypes());
                if (!mt.equals(methodType)) {
                    continue;
                }
            } else if (found != null) {
                throw new IllegalArgumentException("Multiple @NativeIntrinsic methods named '" + methodName + "' on "
                        + owner.getName() + "; pass MethodType overload");
            }
            found = m;
        }
        if (found == null) {
            throw new IllegalArgumentException("No @NativeIntrinsic method named '" + methodName + "'"
                    + (methodType == null ? "" : " with type " + methodType) + " on " + owner.getName());
        }
        if (!Modifier.isStatic(found.getModifiers())) {
            throw new IllegalArgumentException("@NativeIntrinsic method must be static: " + signature(found));
        }
        return found;
    }

    private static String signature(Method m) {
        return m.getDeclaringClass().getName() + "#" + m.getName() + MethodType.methodType(m.getReturnType(), m.getParameterTypes());
    }

    private static MemorySegment allocateExecutable(byte[] machineCode) {
        String os = System.getProperty("os.name", "").toLowerCase();
        boolean windows = os.contains("win");
        boolean linux = os.contains("linux");
        boolean mac = os.contains("mac") || os.contains("darwin");
        try {
            if (windows) {
                return allocateExecutableWindows(machineCode);
            }
            if (linux || mac) {
                return allocateExecutablePosix(machineCode, mac);
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new UnsupportedOperationException("bindMachineCode is not supported on this platform: " + os, t);
        }
        throw new UnsupportedOperationException("bindMachineCode is not supported on this platform: " + os);
    }

    private static MemorySegment allocateExecutablePosix(byte[] machineCode, boolean mac) throws Throwable {
        Linker linker = Linker.nativeLinker();
        SymbolLookup libc = linker.defaultLookup();
        MethodHandle mmap = linker.downcallHandle(libc.find("mmap").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG));
        MethodHandle mprotect = linker.downcallHandle(libc.find("mprotect").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT));
        String arch = System.getProperty("os.arch", "").toLowerCase();
        boolean arm64 = arch.contains("aarch64") || arch.contains("arm64");
        int PROT_READ = 0x1;
        int PROT_WRITE = 0x2;
        int PROT_EXEC = 0x4;
        int MAP_PRIVATE = 0x02;
        int MAP_ANON = mac ? 0x1000 : 0x20;
        int MAP_JIT = 0x0800;
        int ps = intrinsic.internal.misc.Unsafe.pageSize();
        long pageSize = (ps > 0 && (ps & (ps - 1)) == 0) ? (long) ps : (mac ? 16384L : 4096L);
        long size = (machineCode.length + pageSize - 1L) & -pageSize;

        if (mac && arm64) {
            MethodHandle pthreadJitWriteProtectNp = linker.downcallHandle(libc.find("pthread_jit_write_protect_np").orElseThrow(),
                    FunctionDescriptor.ofVoid(ValueLayout.JAVA_INT));
            MethodHandle sysIcacheInvalidate = linker.downcallHandle(libc.find("sys_icache_invalidate").orElseThrow(),
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));
            MemorySegment page = (MemorySegment) mmap.invokeExact(MemorySegment.NULL, size, PROT_READ | PROT_WRITE | PROT_EXEC, MAP_PRIVATE | MAP_ANON | MAP_JIT, -1, 0L);
            if (page.address() == -1L || page.address() == 0L) {
                throw new IllegalStateException("mmap failed");
            }
            page = page.reinterpret(size);
            try {
                pthreadJitWriteProtectNp.invokeExact(0);
                try {
                    MemorySegment.copy(MemorySegment.ofArray(machineCode), 0, page, 0, machineCode.length);
                } finally {
                    pthreadJitWriteProtectNp.invokeExact(1);
                }
                sysIcacheInvalidate.invokeExact(page, (long) machineCode.length);
                return page;
            } catch (Throwable t) {
                freeExecutablePosixQuietly(page);
                throw t;
            }
        }

        MemorySegment page = (MemorySegment) mmap.invokeExact(MemorySegment.NULL, size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANON, -1, 0L);
        if (page.address() == -1L || page.address() == 0L) {
            throw new IllegalStateException("mmap failed");
        }
        page = page.reinterpret(size);
        try {
            MemorySegment.copy(MemorySegment.ofArray(machineCode), 0, page, 0, machineCode.length);
            int rc = (int) mprotect.invokeExact(page, size, PROT_READ | PROT_EXEC);
            if (rc != 0) {
                throw new IllegalStateException("mprotect failed: " + rc);
            }
            if (arm64) {
                MethodHandle clearCache = resolveClearCache(linker, libc);
                if (clearCache != null) {
                    clearCache.invokeExact(page, page.asSlice(machineCode.length));
                } else if (!System.getProperty("os.name", "").toLowerCase().contains("mac")) {
                    if (Boolean.getBoolean("intrinsic.debug")) {
                        System.err.println("[Intrinsic][NativeIntrinsicBinder] __clear_cache unresolved on Linux ARM64; instruction cache may be stale");
                    }
                }
            }
            return page;
        } catch (Throwable t) {
            freeExecutablePosixQuietly(page);
            throw t;
        }
    }

    private static MethodHandle resolveClearCache(Linker linker, SymbolLookup libc) {
        MethodHandle cached = CLEAR_CACHE;
        if (cached != null) return cached;
        synchronized (CLEAR_CACHE_LOCK) {
            cached = CLEAR_CACHE;
            if (cached != null) return cached;
            try {
                FunctionDescriptor desc = FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS);
                Optional<MemorySegment> sym = linker.defaultLookup().find("__clear_cache");
                if (sym.isEmpty()) sym = libc.find("__clear_cache");
                if (sym.isEmpty()) sym = SymbolLookup.loaderLookup().find("__clear_cache");
                if (sym.isEmpty()) {
                    try {
                        sym = SymbolLookup.libraryLookup("libgcc_s.so.1", Arena.global()).find("__clear_cache");
                    } catch (IllegalArgumentException ignored) {
                        sym = Optional.empty();
                    }
                }
                if (sym.isPresent()) {
                    cached = linker.downcallHandle(sym.get(), desc);
                    CLEAR_CACHE = cached;
                    return cached;
                }
            } catch (Throwable ignored) {
            }
            return null;
        }
    }

    private static MemorySegment allocateExecutableWindows(byte[] machineCode) throws Throwable {
        SymbolLookup kernel32 = SymbolLookup.libraryLookup("Kernel32", Arena.global());
        Linker linker = Linker.nativeLinker();
        MethodHandle virtualAlloc = linker.downcallHandle(kernel32.find("VirtualAlloc").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        MethodHandle virtualProtect = linker.downcallHandle(kernel32.find("VirtualProtect").orElseThrow(),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        int MEM_COMMIT = 0x1000;
        int MEM_RESERVE = 0x2000;
        int PAGE_READWRITE = 0x04;
        int PAGE_EXECUTE_READ = 0x20;
        long size = machineCode.length;
        MemorySegment page = (MemorySegment) virtualAlloc.invokeExact(MemorySegment.NULL, size, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
        if (page.address() == 0L) throw new IllegalStateException("VirtualAlloc failed");
        page = page.reinterpret(size);
        try {
            MemorySegment.copy(MemorySegment.ofArray(machineCode), 0, page, 0, machineCode.length);
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment old = arena.allocate(ValueLayout.JAVA_INT);
                int ok = (int) virtualProtect.invokeExact(page, size, PAGE_EXECUTE_READ, old);
                if (ok == 0) {
                    throw new IllegalStateException("VirtualProtect failed");
                }
            }
            return page;
        } catch (Throwable t) {
            freeExecutableWindowsQuietly(page);
            throw t;
        }
    }

    private static void freeExecutableQuietly(MemorySegment page) {
        if (page == null || page.address() == 0L || page.address() == -1L) return;
        String os = System.getProperty("os.name", "").toLowerCase();
        if (os.contains("win")) {
            freeExecutableWindowsQuietly(page);
        } else {
            freeExecutablePosixQuietly(page);
        }
    }

    private static void freeExecutablePosixQuietly(MemorySegment page) {
        try {
            Linker linker = Linker.nativeLinker();
            SymbolLookup libc = linker.defaultLookup();
            MethodHandle munmap = linker.downcallHandle(libc.find("munmap").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));
            int ignored = (int) munmap.invokeExact(page, page.byteSize());
        } catch (Throwable ignored) {
        }
    }

    private static void freeExecutableWindowsQuietly(MemorySegment page) {
        try {
            SymbolLookup kernel32 = SymbolLookup.libraryLookup("Kernel32", Arena.global());
            Linker linker = Linker.nativeLinker();
            MethodHandle virtualFree = linker.downcallHandle(kernel32.find("VirtualFree").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT));
            int MEM_RELEASE = 0x8000;
            int ignored = (int) virtualFree.invokeExact(page, 0L, MEM_RELEASE);
        } catch (Throwable ignored) {
        }
    }
}

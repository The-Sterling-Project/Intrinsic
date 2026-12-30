package intrinsic.jvmci;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import intrinsic.vm.HotSpotVmStructs;

import java.io.IOException;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.OptionalLong;

public final class JvmciNativeInstaller {

    public record InstallResult(long installedAddress, int codeSize, String symbol, Path objectFile) {
    }

    public record BindResult(MethodHandle handle, Path libraryFile, String symbol) {
    }

    private static final boolean AVAILABLE;
    private static final Throwable INIT_ERROR;
    private static final MethodHandles.Lookup IMPL_LOOKUP;

    private static final Object CODE_CACHE;
    private static final MethodHandle LOOKUP_JAVA_METHOD;
    private static final MethodHandle INSTALL_CODE;
    private static final java.lang.reflect.Constructor<?> HOTSPOT_COMPILED_CODE_CTOR;
    private static final java.lang.reflect.Constructor<?> HOTSPOT_COMPILED_NMETHOD_CTOR;
    // Keep InstalledCode references strongly reachable so GC cannot unload code blobs called via raw address.
    private static final List<Object> RETAINED_INSTALLED_CODES = java.util.Collections.synchronizedList(new ArrayList<>());

    static {
        boolean available = false;
        Throwable error = null;
        MethodHandles.Lookup implLookup = null;
        Object codeCache = null;
        MethodHandle lookupJavaMethod = null;
        MethodHandle installCode = null;
        java.lang.reflect.Constructor<?> compiledCodeCtor = null;
        java.lang.reflect.Constructor<?> nmethodCtor = null;
        try {
            implLookup = resolveImplLookup();
            Intrinsic.initialize();
            if (!HotSpotVmStructs.isAvailable()) {
                throw new IllegalStateException("HotSpotVmStructs not available", HotSpotVmStructs.initializationError());
            }
            if (ModuleLayer.boot().findModule("jdk.internal.vm.ci").isEmpty()) {
                throw new UnsupportedOperationException("JVMCI module is not present");
            }

            flipEnableJvmciFlag();
            if (!isEnableJvmciFlagTrue()) {
                throw new IllegalStateException("EnableJVMCI flag is not enabled");
            }

            Module jvmciModule = ModuleLayer.boot().findModule("jdk.internal.vm.ci").orElseThrow();
            Module self = Intrinsic.class.getModule();
            Intrinsic.unlockModule(jvmciModule);
            exportPackages(implLookup, jvmciModule, self, List.of(
                    "jdk.vm.ci.runtime",
                    "jdk.vm.ci.code",
                    "jdk.vm.ci.code.site",
                    "jdk.vm.ci.hotspot",
                    "jdk.vm.ci.meta",
                    "jdk.vm.ci.common",
                    "jdk.vm.ci.amd64",
                    "jdk.vm.ci.aarch64",
                    "jdk.vm.ci.services"));
            ensureReadable(implLookup, self, jvmciModule);

            Class<?> jvmciClass = Class.forName("jdk.vm.ci.runtime.JVMCI");
            MethodHandle getRuntime = implLookup.findStatic(jvmciClass, "getRuntime",
                    MethodType.methodType(Class.forName("jdk.vm.ci.runtime.JVMCIRuntime")));
            Object runtime = getRuntime.invoke();
            if (runtime == null) {
                throw new IllegalStateException("JVMCI runtime is null");
            }

            Class<?> jvmciRuntimeClass = Class.forName("jdk.vm.ci.runtime.JVMCIRuntime");
            MethodHandle getHostBackend = implLookup.findVirtual(jvmciRuntimeClass, "getHostJVMCIBackend",
                    MethodType.methodType(Class.forName("jdk.vm.ci.runtime.JVMCIBackend")));
            Object backend = getHostBackend.invoke(runtime);
            Class<?> backendClass = Class.forName("jdk.vm.ci.runtime.JVMCIBackend");
            MethodHandle getCodeCache = implLookup.findVirtual(backendClass, "getCodeCache",
                    MethodType.methodType(Class.forName("jdk.vm.ci.code.CodeCacheProvider")));
            codeCache = getCodeCache.invoke(backend);

            Class<?> metaAccessProvider = Class.forName("jdk.vm.ci.meta.MetaAccessProvider");
            MethodHandle lookup = implLookup.findVirtual(metaAccessProvider, "lookupJavaMethod",
                    MethodType.methodType(Class.forName("jdk.vm.ci.meta.ResolvedJavaMethod"), java.lang.reflect.Executable.class));
            MethodHandle getMetaAccess = implLookup.findVirtual(backendClass, "getMetaAccess",
                    MethodType.methodType(Class.forName("jdk.vm.ci.meta.MetaAccessProvider")));
            Object metaAccess = getMetaAccess.invoke(backend);
            lookupJavaMethod = lookup.bindTo(metaAccess);

            Class<?> codeCacheProvider = Class.forName("jdk.vm.ci.code.CodeCacheProvider");
            installCode = implLookup.findVirtual(codeCacheProvider, "installCode",
                    MethodType.methodType(Class.forName("jdk.vm.ci.code.InstalledCode"),
                            Class.forName("jdk.vm.ci.meta.ResolvedJavaMethod"),
                            Class.forName("jdk.vm.ci.code.CompiledCode"),
                            Class.forName("jdk.vm.ci.code.InstalledCode"),
                            Class.forName("jdk.vm.ci.meta.SpeculationLog"),
                            boolean.class));

            Class<?> compiledCodeClass = Class.forName("jdk.vm.ci.hotspot.HotSpotCompiledCode");
            java.lang.reflect.Constructor<?> selected = null;
            for (java.lang.reflect.Constructor<?> ctor : compiledCodeClass.getDeclaredConstructors()) {
                if (ctor.getParameterCount() == 13) {
                    selected = ctor;
                    break;
                }
            }
            if (selected == null) {
                selected = compiledCodeClass.getDeclaredConstructors()[0];
            }
            selected.setAccessible(true);
            compiledCodeCtor = selected;

            try {
                Class<?> nmethodClass = Class.forName("jdk.vm.ci.hotspot.HotSpotCompiledNmethod");
                java.lang.reflect.Constructor<?> selectedNmethod = null;
                for (java.lang.reflect.Constructor<?> ctor : nmethodClass.getDeclaredConstructors()) {
                    if (ctor.getParameterCount() == 18) {
                        selectedNmethod = ctor;
                        break;
                    }
                }
                if (selectedNmethod == null && nmethodClass.getDeclaredConstructors().length > 0) {
                    selectedNmethod = nmethodClass.getDeclaredConstructors()[0];
                }
                if (selectedNmethod != null) {
                    selectedNmethod.setAccessible(true);
                    nmethodCtor = selectedNmethod;
                }
            } catch (Throwable ignored) {
                nmethodCtor = null;
            }

            available = true;
        } catch (Throwable t) {
            error = t;
        }
        AVAILABLE = available;
        INIT_ERROR = error;
        IMPL_LOOKUP = implLookup;
        CODE_CACHE = codeCache;
        LOOKUP_JAVA_METHOD = lookupJavaMethod;
        INSTALL_CODE = installCode;
        HOTSPOT_COMPILED_CODE_CTOR = compiledCodeCtor;
        HOTSPOT_COMPILED_NMETHOD_CTOR = nmethodCtor;
    }

    private JvmciNativeInstaller() {
    }

    public static boolean isAvailable() {
        return AVAILABLE;
    }

    public static Throwable initializationError() {
        return INIT_ERROR;
    }

    private static void ensureAvailable() {
        if (!AVAILABLE) {
            IllegalStateException e = new IllegalStateException("JVMCI native installer not available");
            if (INIT_ERROR != null) {
                e.initCause(INIT_ERROR);
            }
            throw e;
        }
    }

    private static MethodHandles.Lookup resolveImplLookup() throws ReflectiveOperationException {
        Method m = Intrinsic.class.getDeclaredMethod("implLookup");
        m.setAccessible(true);
        return (MethodHandles.Lookup) m.invoke(null);
    }

    private static void exportPackages(MethodHandles.Lookup lookup, Module from, Module to, List<String> packages) throws Throwable {
        MethodHandle addExports = lookup.findVirtual(Module.class, "implAddExports",
                MethodType.methodType(void.class, String.class, Module.class));
        MethodHandle addOpens = lookup.findVirtual(Module.class, "implAddOpens",
                MethodType.methodType(void.class, String.class, Module.class));
        for (String pkg : packages) {
            if (from.getPackages().contains(pkg)) {
                addExports.invoke(from, pkg, to);
                addOpens.invoke(from, pkg, to);
            }
        }
    }

    private static void flipEnableJvmciFlag() {
        OptionalLong addr = HotSpotVmStructs.flagAddress("EnableJVMCI");
        if (addr.isEmpty()) {
            addr = HotSpotVmStructs.flagAddress("EnableJVMCIProduct");
        }
        if (addr.isPresent() && addr.getAsLong() != 0L) {
            Unsafe.putByte(addr.getAsLong(), (byte) 1);
            Unsafe.storeFence();
        }
    }

    private static boolean isEnableJvmciFlagTrue() {
        OptionalLong addr = HotSpotVmStructs.flagAddress("EnableJVMCI");
        if (addr.isEmpty()) {
            addr = HotSpotVmStructs.flagAddress("EnableJVMCIProduct");
        }
        if (addr.isPresent() && addr.getAsLong() != 0L) {
            return Unsafe.getByte(addr.getAsLong()) != 0;
        }
        // Fail closed when neither EnableJVMCI nor EnableJVMCIProduct is exposed via VM structs.
        return false;
    }

    private static void ensureReadable(MethodHandles.Lookup lookup, Module from, Module to) throws Throwable {
        MethodHandle addReads = lookup.findVirtual(Module.class, "implAddReads",
                MethodType.methodType(void.class, Module.class));
        if (!from.canRead(to)) {
            addReads.invoke(from, to);
        }
    }

    public static InstallResult installCodeBytes(Method javaMethod, byte[] machineCode, String name) {
        ensureAvailable();
        Objects.requireNonNull(machineCode, "machineCode");
        if (machineCode.length == 0) {
            throw new IllegalArgumentException("machineCode is empty");
        }
        try {
            String resolvedName = name != null ? name : (javaMethod != null ? javaMethod.getName() : "stub");
            Object resolvedMethod = (javaMethod != null && LOOKUP_JAVA_METHOD != null)
                    ? LOOKUP_JAVA_METHOD.invoke(javaMethod)
                    : null;
            Object compiledCode = newCompiledCode(resolvedName, machineCode, resolvedMethod, computeTotalFrameSize(javaMethod));
            Object installed = INSTALL_CODE.invoke(CODE_CACHE, resolvedMethod, compiledCode, null, null, false);
            if (installed == null) {
                throw new IllegalStateException("JVMCI installCode returned null for " + resolvedName);
            }
            RETAINED_INSTALLED_CODES.add(installed);
            long address = 0L;
            try {
                MethodHandle getEntryPoint = IMPL_LOOKUP.findVirtual(installed.getClass(), "getEntryPoint",
                        MethodType.methodType(long.class));
                address = (long) getEntryPoint.invoke(installed);
            } catch (Throwable ignored) {
            }
            if (address == 0L) {
                try {
                    MethodHandle getStart = IMPL_LOOKUP.findVirtual(installed.getClass(), "getStart",
                            MethodType.methodType(long.class));
                    address = (long) getStart.invoke(installed);
                } catch (Throwable ignored) {
                }
            }
            return new InstallResult(address, machineCode.length, resolvedName, null);
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to install JVMCI code blob", t);
        }
    }

    private static int computeTotalFrameSize(Method javaMethod) {
        if (javaMethod == null) {
            return 16;
        }
        int slots = java.lang.reflect.Modifier.isStatic(javaMethod.getModifiers()) ? 0 : 1;
        for (Class<?> param : javaMethod.getParameterTypes()) {
            slots += (param == long.class || param == double.class) ? 2 : 1;
        }
        int aligned = (slots * 8 + 15) & ~15;
        return Math.max(16, aligned);
    }

    private static Object newCompiledCode(String name, byte[] code, Object resolvedMethod, int totalFrameSize) throws Throwable {
        Class<?> siteArrayClass = Class.forName("[Ljdk.vm.ci.code.site.Site;");
        Class<?> assumptionArrayClass = Class.forName("[Ljdk.vm.ci.meta.Assumptions$Assumption;");
        Class<?> resolvedMethodArrayClass = Class.forName("[Ljdk.vm.ci.meta.ResolvedJavaMethod;");
        Class<?> commentArrayClass = Class.forName("[Ljdk.vm.ci.hotspot.HotSpotCompiledCode$Comment;");
        Class<?> dataPatchArrayClass = Class.forName("[Ljdk.vm.ci.code.site.DataPatch;");

        Object sites = java.lang.reflect.Array.newInstance(siteArrayClass.getComponentType(), 0);
        Object assumptions = java.lang.reflect.Array.newInstance(assumptionArrayClass.getComponentType(), 0);
        Object methods = java.lang.reflect.Array.newInstance(resolvedMethodArrayClass.getComponentType(), 0);
        Object comments = java.lang.reflect.Array.newInstance(commentArrayClass.getComponentType(), 0);
        Object dataSection = new byte[0];
        Object dataPatches = java.lang.reflect.Array.newInstance(dataPatchArrayClass.getComponentType(), 0);

        if (resolvedMethod != null && HOTSPOT_COMPILED_NMETHOD_CTOR != null) {
            java.lang.reflect.Constructor<?> nmethodCtor = HOTSPOT_COMPILED_NMETHOD_CTOR;
            if (nmethodCtor.getParameterCount() == 18) {
                return nmethodCtor.newInstance(
                        name,
                        code,
                        code.length,
                        sites,
                        assumptions,
                        methods,
                        comments,
                        dataSection,
                        16,
                        dataPatches,
                        false,
                        totalFrameSize,
                        null,
                        resolvedMethod,
                        -1, // JVMCICompiler.INVOCATION_ENTRY_BCI
                        0,
                        0L,
                        false);
            }
        }

        java.lang.reflect.Constructor<?> ctor = HOTSPOT_COMPILED_CODE_CTOR;
        if (ctor.getParameterCount() == 13) {
            return ctor.newInstance(
                    name,
                    code,
                    code.length,
                    sites,
                    assumptions,
                    methods,
                    comments,
                    dataSection,
                    16,
                    dataPatches,
                    false,
                    totalFrameSize,
                    null);
        }
        // Fallback for unexpected constructor shapes
        Object[] args = new Object[ctor.getParameterCount()];
        Class<?>[] types = ctor.getParameterTypes();
        for (int i = 0; i < types.length; i++) {
            Class<?> t = types[i];
            if (t == String.class) args[i] = name;
            else if (t == byte[].class) args[i] = (i == 1 ? code : new byte[0]);
            else if (t == int.class) {
                if (i == 2) args[i] = code.length;
                else if (i > 0 && types[i - 1].getName().equals("jdk.vm.ci.meta.ResolvedJavaMethod")) args[i] = -1;
                else if (i == 8) args[i] = 16;
                else args[i] = totalFrameSize;
            }
            else if (t == boolean.class) args[i] = false;
            else if (t == long.class) args[i] = 0L;
            else if (t.getName().equals("jdk.vm.ci.meta.ResolvedJavaMethod")) args[i] = resolvedMethod;
            else if (t.isArray()) args[i] = java.lang.reflect.Array.newInstance(t.getComponentType(), 0);
            else args[i] = null;
        }
        return ctor.newInstance(args);
    }

    public static InstallResult installC(String cSource, String functionName, Method javaMethod) {
        return installWithClang(cSource, functionName, javaMethod, false);
    }

    public static InstallResult installCpp(String cppSource, String functionName, Method javaMethod) {
        return installWithClang(cppSource, functionName, javaMethod, true);
    }

    public static BindResult installOrBindC(String cSource, String functionName, Method javaMethod, FunctionDescriptor descriptor) {
        return installOrBindC(cSource, functionName, javaMethod, descriptor, new String[0]);
    }

    public static BindResult installOrBindC(String cSource, String functionName, Method javaMethod, FunctionDescriptor descriptor, String[] flags) {
        return installOrBindC(cSource, functionName, javaMethod, descriptor, flags, true, true);
    }

    /**
     * Compiles and binds a C function via FFM. {@code javaMethod} is retained for
     * API signature compatibility with {@link #installC} and may be {@code null}.
     */
    public static BindResult installOrBindC(String cSource, String functionName, Method javaMethod, FunctionDescriptor descriptor, String[] flags, boolean critical, boolean allowHeapAccess) {
        Objects.requireNonNull(cSource, "cSource");
        Objects.requireNonNull(functionName, "functionName");
        Objects.requireNonNull(descriptor, "descriptor");
        return bindSharedLibrarySource(cSource, functionName, descriptor, false, flags, critical, allowHeapAccess);
    }

    public static BindResult installOrBindCpp(String cppSource, String functionName, Method javaMethod, FunctionDescriptor descriptor) {
        return installOrBindCpp(cppSource, functionName, javaMethod, descriptor, new String[0]);
    }

    public static BindResult installOrBindCpp(String cppSource, String functionName, Method javaMethod, FunctionDescriptor descriptor, String[] flags) {
        return installOrBindCpp(cppSource, functionName, javaMethod, descriptor, flags, true, true);
    }

    /**
     * Compiles and binds a C++ function via FFM. {@code javaMethod} is retained for
     * API signature compatibility with {@link #installCpp} and may be {@code null}.
     */
    public static BindResult installOrBindCpp(String cppSource, String functionName, Method javaMethod, FunctionDescriptor descriptor, String[] flags, boolean critical, boolean allowHeapAccess) {
        Objects.requireNonNull(cppSource, "cppSource");
        Objects.requireNonNull(functionName, "functionName");
        Objects.requireNonNull(descriptor, "descriptor");
        return bindSharedLibrarySource(cppSource, functionName, descriptor, true, flags, critical, allowHeapAccess);
    }

    private static MethodHandle bindLibrarySymbol(Path library, String symbolName, FunctionDescriptor descriptor, boolean critical, boolean allowHeapAccess) {
        SymbolLookup lookup = SymbolLookup.libraryLookup(library, Arena.global());
        MemorySegment sym = lookup.find(symbolName)
                .orElseThrow(() -> new IllegalArgumentException("Symbol not found: " + symbolName));
        Linker.Option[] options = critical ? new Linker.Option[]{Linker.Option.critical(allowHeapAccess)} : new Linker.Option[0];
        return Linker.nativeLinker().downcallHandle(sym, descriptor, options);
    }

    private static InstallResult installWithClang(String source, String functionName, Method javaMethod, boolean cpp) {
        return installWithClang(source, functionName, javaMethod, cpp, new String[0]);
    }

    private static InstallResult installWithClang(String source, String functionName, Method javaMethod, boolean cpp, String[] extraFlags) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(functionName, "functionName");
        validateCIdentifier(functionName);
        ensureLinuxX64();
        Path dir = null;
        try {
            dir = Files.createTempDirectory("intrinsic-jvmci-");
            String ext = cpp ? ".cpp" : ".c";
            Path srcFile = dir.resolve("native" + ext);
            Path objFile = dir.resolve("native.o");
            String bridgeSymbol = "__intrinsic_bridge__" + functionName;
            String bridgeSource = (javaMethod != null)
                    ? buildBridgeSource(source, functionName, bridgeSymbol, javaMethod, cpp)
                    : source;
            Files.writeString(srcFile, bridgeSource);

            List<String> cmd = new ArrayList<>();
            cmd.add("clang");
            if (cpp) {
                cmd.add("-std=c++17");
            } else {
                cmd.add("-std=c11");
            }
            cmd.addAll(List.of("-O3", "-fPIC", "-fno-stack-protector",
                    "-fno-asynchronous-unwind-tables", "-fno-unwind-tables", "-fomit-frame-pointer"));
            if (isLinux()) cmd.add("-fno-plt");
            if (extraFlags != null) {
                for (String flag : extraFlags) {
                    if (flag != null && !flag.isBlank()) cmd.add(flag);
                }
            }
            cmd.addAll(List.of(
                    "-c",
                    srcFile.toAbsolutePath().toString(),
                    "-o",
                    objFile.toAbsolutePath().toString()));
            runCommand(cmd, dir);

            byte[] text = extractElfTextSection(objFile, bridgeSymbol);
            ensureAvailable();
            InstallResult result = installCodeBytes(javaMethod, text, bridgeSymbol);
            return new InstallResult(result.installedAddress(), result.codeSize(), bridgeSymbol, null);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to compile/install native source for " + functionName, e);
        } finally {
            deleteRecursivelyQuietly(dir);
        }
    }

    private static void ensureLinuxX64() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        boolean linux = os.contains("linux");
        boolean x64 = arch.equals("amd64") || arch.equals("x86_64");
        if (!linux || !x64) {
            throw new UnsupportedOperationException("Direct .text install currently supports Linux x86-64 only (os=" + os + ", arch=" + arch + ")");
        }
    }

    private static String buildBridgeSource(String userSource, String functionName, String bridgeSymbol, Method javaMethod, boolean cpp) {
        if (!java.lang.reflect.Modifier.isStatic(javaMethod.getModifiers())) {
            throw new IllegalArgumentException("JVMCI native bridge requires a static method: " + javaMethod);
        }
        Class<?>[] params = javaMethod.getParameterTypes();
        Class<?> ret = javaMethod.getReturnType();

        List<Integer> intArgIndexes = new ArrayList<>();
        List<Integer> fpArgIndexes = new ArrayList<>();
        for (int i = 0; i < params.length; i++) {
            if (isFloatParam(params[i])) {
                fpArgIndexes.add(i);
            } else {
                intArgIndexes.add(i);
            }
        }
        if (intArgIndexes.size() > 6) {
            throw new IllegalArgumentException("More than 6 integer/pointer arguments are not supported for the direct bridge");
        }
        if (fpArgIndexes.size() > 8) {
            throw new IllegalArgumentException("More than 8 floating point arguments are not supported for the direct bridge");
        }

        StringBuilder sb = new StringBuilder();
        sb.append(userSource);
        if (!userSource.endsWith("\n")) {
            sb.append('\n');
        }



        String linkage = cpp ? "extern \"C\" " : "";
        sb.append(linkage).append("__attribute__((used, noinline)) ");
        sb.append(cType(ret)).append(' ').append(bridgeSymbol).append('(');

        // Build C ABI integer parameter slots in C order (rdi, rsi, rdx, rcx, r8, r9)
        // and map Java integer args (rsi, rdx, rcx, r8, r9, rdi) into them.
        String[] cIntSlotNames = new String[6];
        String[] cIntSlotTypes = new String[6];
        for (int slot = 0; slot < 6; slot++) {
            cIntSlotTypes[slot] = "long long";
            cIntSlotNames[slot] = "__unused_i" + slot;
        }
        int[] javaIntToCSlot = new int[]{1, 2, 3, 4, 5, 0};
        for (int j = 0; j < intArgIndexes.size(); j++) {
            int javaParamIndex = intArgIndexes.get(j);
            int cSlot = javaIntToCSlot[j];
            cIntSlotTypes[cSlot] = cType(params[javaParamIndex]);
            cIntSlotNames[cSlot] = "p" + javaParamIndex;
        }

        List<String> sigParts = new ArrayList<>();
        // Emit all 6 slots when there are integer args to preserve register mapping, otherwise emit none.
        int emitSlots = intArgIndexes.isEmpty() ? 0 : 6;
        for (int slot = 0; slot < emitSlots; slot++) {
            sigParts.add(cIntSlotTypes[slot] + " " + cIntSlotNames[slot]);
        }
        for (int j = 0; j < fpArgIndexes.size(); j++) {
            int javaParamIndex = fpArgIndexes.get(j);
            sigParts.add(cType(params[javaParamIndex]) + " p" + javaParamIndex);
        }
        if (sigParts.isEmpty()) {
            sb.append("void");
        } else {
            for (int i = 0; i < sigParts.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(sigParts.get(i));
            }
        }
        sb.append(") {\n");
        sb.append("    ");
        if (ret != void.class) {
            sb.append("return ");
        }
        sb.append(functionName).append('(');
        for (int i = 0; i < params.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append("p").append(i);
        }
        sb.append(");\n");
        if (ret == void.class) {
            sb.append("    return;\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static boolean isFloatParam(Class<?> type) {
        return type == float.class || type == double.class;
    }

    private static String cType(Class<?> type) {
        if (type == void.class) return "void";
        if (type == boolean.class) return "unsigned char";
        if (type == byte.class) return "signed char";
        if (type == short.class) return "short";
        if (type == char.class) return "unsigned short";
        if (type == int.class) return "int";
        if (type == long.class) return "long long";
        if (type == float.class) return "float";
        if (type == double.class) return "double";
        throw new IllegalArgumentException("Unsupported Java type for C bridge: " + type.getName());
    }

    private static byte[] extractElfTextSection(Path objectFile, String symbolName) throws IOException {
        byte[] elf = Files.readAllBytes(objectFile);
        ByteBuffer bb = ByteBuffer.wrap(elf).order(ByteOrder.LITTLE_ENDIAN);
        if (elf.length < 64 || elf[0] != 0x7f || elf[1] != 'E' || elf[2] != 'L' || elf[3] != 'F') {
            throw new IllegalArgumentException("Not an ELF file: " + objectFile);
        }
        int elfClass = elf[4] & 0xff;
        int elfData = elf[5] & 0xff;
        if (elfClass != 2 || elfData != 1) {
            throw new IllegalArgumentException("Unsupported ELF format (need ELF64 LE): " + objectFile);
        }

        long eShoff = bb.getLong(0x28);
        int eShentsize = bb.getShort(0x3A) & 0xffff;
        int eShnum = bb.getShort(0x3C) & 0xffff;
        int eShstrndx = bb.getShort(0x3E) & 0xffff;
        if (eShoff <= 0 || eShnum <= 0 || eShentsize < 64) {
            throw new IllegalArgumentException("ELF has no valid section headers: " + objectFile);
        }
        if (eShoff > elf.length || (long) eShnum * eShentsize > elf.length - eShoff) {
            throw new IllegalArgumentException("ELF section header table out of bounds: " + objectFile);
        }
        if (eShstrndx >= eShnum) {
            throw new IllegalArgumentException("ELF section header string table index out of bounds: " + eShstrndx);
        }

        long shstrOff = sectionOffset(bb, eShoff, eShentsize, eShstrndx);
        long shstrSize = sectionSize(bb, eShoff, eShentsize, eShstrndx);

        int symtabIndex = -1;
        int strtabIndex = -1;
        for (int i = 0; i < eShnum; i++) {
            String name = sectionName(bb, eShoff, eShentsize, i, shstrOff, shstrSize);
            long type = sectionType(bb, eShoff, eShentsize, i);
            if (".symtab".equals(name) && type == 2) {
                symtabIndex = i;
            } else if (".strtab".equals(name) && type == 3) {
                strtabIndex = i;
            }
        }
        if (symtabIndex < 0 || strtabIndex < 0) {
            throw new IllegalArgumentException("Missing .symtab/.strtab in " + objectFile);
        }

        long symOff = sectionOffset(bb, eShoff, eShentsize, symtabIndex);
        long symSize = sectionSize(bb, eShoff, eShentsize, symtabIndex);
        long symEntSize = sectionEntSize(bb, eShoff, eShentsize, symtabIndex);
        if (symEntSize <= 0) symEntSize = 24;
        if (symOff < 0 || symSize < 0 || symEntSize < 24 || symOff > elf.length || symSize > elf.length - symOff) {
            throw new IllegalArgumentException("ELF .symtab out of bounds: " + objectFile);
        }

        long strOff = sectionOffset(bb, eShoff, eShentsize, strtabIndex);
        long strSize = sectionSize(bb, eShoff, eShentsize, strtabIndex);
        if (strOff < 0 || strSize < 0 || strOff > elf.length || strSize > elf.length - strOff) {
            throw new IllegalArgumentException("ELF .strtab out of bounds: " + objectFile);
        }

        for (long off = symOff; off + symEntSize <= symOff + symSize; off += symEntSize) {
            int stName = bb.getInt((int) off);
            int stInfo = bb.get((int) off + 4) & 0xff;
            int stShndx = bb.getShort((int) off + 6) & 0xffff;
            long stValue = bb.getLong((int) off + 8);
            long stSize = bb.getLong((int) off + 16);
            String name = readString(bb, strOff, strSize, stName);
            if (!symbolName.equals(name)) {
                continue;
            }
            int type = stInfo & 0xf;
            if (type != 2 && type != 0) continue;
            if (stShndx == 0 || stShndx == 0xfff1 || stShndx == 0xfff2 || stShndx == 0xffff || stShndx >= eShnum) {
                throw new IllegalArgumentException("Symbol has unsupported or undefined section index (" + stShndx + "): " + symbolName);
            }
            long secOff = sectionOffset(bb, eShoff, eShentsize, stShndx);
            long secSize = sectionSize(bb, eShoff, eShentsize, stShndx);
            if (secOff < 0 || secSize < 0 || stValue < 0
                    || secOff > elf.length || secSize > elf.length - secOff || stValue > secSize) {
                throw new IllegalArgumentException("Invalid symbol bounds for " + symbolName + " in " + objectFile);
            }
            long size = stSize > 0 ? stSize : (secSize - stValue);
            if (size <= 0 || size > secSize - stValue) {
                throw new IllegalArgumentException("Invalid symbol size for " + symbolName + " in " + objectFile);
            }
            if (hasRelocationsInRange(bb, eShoff, eShentsize, eShnum, stShndx, stValue, stValue + size)) {
                throw new IllegalArgumentException("Symbol contains unrelocated references: " + symbolName);
            }
            byte[] out = new byte[(int) size];
            System.arraycopy(elf, (int) (secOff + stValue), out, 0, out.length);
            return out;
        }

        throw new IllegalArgumentException("Symbol not found in object file: " + symbolName);
    }

    private static boolean hasRelocationsInRange(ByteBuffer bb, long eShoff, int eShentsize, int eShnum,
                                                 int targetSectionIndex, long rangeStart, long rangeEnd) {
        for (int i = 0; i < eShnum; i++) {
            long type = sectionType(bb, eShoff, eShentsize, i);
            if (type != 4 && type != 9) continue;
            int shInfo = bb.getInt((int) (eShoff + (long) i * eShentsize + 44));
            if (shInfo != targetSectionIndex) continue;
            long off = sectionOffset(bb, eShoff, eShentsize, i);
            long size = sectionSize(bb, eShoff, eShentsize, i);
            long entSize = sectionEntSize(bb, eShoff, eShentsize, i);
            long minEnt = (type == 4) ? 24 : 16;
            if (entSize <= 0) entSize = minEnt;
            if (off < 0 || size < 0 || entSize < minEnt || off > bb.limit() || size > bb.limit() - off) {
                throw new IllegalArgumentException("ELF relocation section out of bounds");
            }
            for (long pos = off; pos + entSize <= off + size; pos += entSize) {
                long rOffset = bb.getLong((int) pos);
                if (rOffset >= rangeStart && rOffset < rangeEnd) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void deleteRecursivelyQuietly(Path root) {
        if (root == null) return;
        try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private static long sectionOffset(ByteBuffer bb, long eShoff, int eShentsize, int index) {
        return bb.getLong((int) (eShoff + (long) index * eShentsize + 24));
    }

    private static long sectionSize(ByteBuffer bb, long eShoff, int eShentsize, int index) {
        return bb.getLong((int) (eShoff + (long) index * eShentsize + 32));
    }

    private static long sectionType(ByteBuffer bb, long eShoff, int eShentsize, int index) {
        return Integer.toUnsignedLong(bb.getInt((int) (eShoff + (long) index * eShentsize + 4)));
    }

    private static long sectionEntSize(ByteBuffer bb, long eShoff, int eShentsize, int index) {
        return bb.getLong((int) (eShoff + (long) index * eShentsize + 56));
    }

    private static String sectionName(ByteBuffer bb, long eShoff, int eShentsize, int index, long shstrOff, long shstrSize) {
        int nameOff = bb.getInt((int) (eShoff + (long) index * eShentsize));
        return readString(bb, shstrOff, shstrSize, nameOff);
    }

    private static String readString(ByteBuffer bb, long tableOff, long tableSize, int index) {
        if (tableOff < 0 || tableSize < 0 || tableOff > bb.limit() || tableSize > bb.limit() - tableOff) {
            return "";
        }
        if (index < 0 || index >= tableSize) {
            return "";
        }
        int pos = (int) (tableOff + index);
        int end = pos;
        int limit = (int) (tableOff + tableSize);
        while (end < limit && bb.get(end) != 0) {
            end++;
        }
        byte[] bytes = new byte[end - pos];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = bb.get(pos + i);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public static JvmciNativeInstaller.InstallResult installSymbolAddress(long symbolAddress, Method javaMethod) {
        return installSymbolAddress(symbolAddress, javaMethod, javaMethod != null ? javaMethod.getName() : "native");
    }

    public static JvmciNativeInstaller.InstallResult installSymbolAddress(long symbolAddress, Method javaMethod, String name) {
        ensureAvailable();
        if (symbolAddress == 0L) {
            throw new IllegalArgumentException("symbolAddress is null");
        }
        Objects.requireNonNull(javaMethod, "javaMethod");
        if (!java.lang.reflect.Modifier.isStatic(javaMethod.getModifiers())) {
            throw new IllegalArgumentException("JVMCI native trampoline requires a static method: " + javaMethod);
        }
        Class<?> returnType = javaMethod.getReturnType();
        if (!returnType.isPrimitive()) {
            throw new IllegalArgumentException("Unsupported non-primitive return type for JVMCI native trampoline: "
                    + returnType.getName() + " in " + javaMethod);
        }
        int intArgs = 0;
        int fpArgs = 0;
        for (Class<?> param : javaMethod.getParameterTypes()) {
            if (!param.isPrimitive()) {
                throw new IllegalArgumentException("Unsupported non-primitive parameter for JVMCI native trampoline: "
                        + param.getName() + " in " + javaMethod);
            }
            if (isFloatParam(param)) fpArgs++;
            else intArgs++;
        }
        if (intArgs > 6 || fpArgs > 8) {
            throw new IllegalArgumentException("Unsupported JVMCI native trampoline signature (intArgs=" + intArgs
                    + ", fpArgs=" + fpArgs + "): " + javaMethod);
        }
        JvmciNativeInstaller.ensureLinuxX64();
        byte[] trampoline = buildX64JavaToCTrampoline(symbolAddress);
        return JvmciNativeInstaller.installCodeBytes(javaMethod, trampoline, name);
    }

    public static JvmciNativeInstaller.InstallResult installSharedLibrary(Path library, String symbolName, Method javaMethod) {
        Objects.requireNonNull(library, "library");
        Objects.requireNonNull(symbolName, "symbolName");
        Objects.requireNonNull(javaMethod, "javaMethod");
        if (!Files.exists(library)) {
            throw new IllegalArgumentException("Library not found: " + library);
        }
        SymbolLookup lookup = SymbolLookup.libraryLookup(library, Arena.global());
        MemorySegment sym = lookup.find(symbolName)
                .orElseThrow(() -> new IllegalArgumentException("Symbol not found: " + symbolName + " in " + library));
        long addr = sym.address();
        if (addr == 0L) {
            throw new IllegalStateException("Resolved symbol address is null: " + symbolName);
        }
        return installSymbolAddress(addr, javaMethod, symbolName);
    }

    private static byte[] buildX64JavaToCTrampoline(long targetAddress) {
        // Moves HotSpot Java arg registers (rsi, rdx, rcx, r8, r9, rdi)
        // into System V C arg registers (rdi, rsi, rdx, rcx, r8, r9) then jumps to target.
        ByteArray out = new ByteArray();
        // mov rax, rdi
        out.write(0x48, 0x89, 0xF8);
        // mov rdi, rsi
        out.write(0x48, 0x89, 0xF7);
        // mov rsi, rdx
        out.write(0x48, 0x89, 0xD6);
        // mov rdx, rcx
        out.write(0x48, 0x89, 0xCA);
        // mov rcx, r8
        out.write(0x4C, 0x89, 0xC1);
        // mov r8, r9
        out.write(0x4D, 0x89, 0xC8);
        // mov r9, rax
        out.write(0x49, 0x89, 0xC1);
        // movabs rax, imm64
        out.write(0x48, 0xB8);
        out.writeLongLE(targetAddress);
        // jmp rax
        out.write(0xFF, 0xE0);
        return out.toByteArray();
    }

    private static final class ByteArray {
        private byte[] data = new byte[64];
        private int size;

        void write(int... bytes) {
            ensure(bytes.length);
            for (int b : bytes) {
                data[size++] = (byte) b;
            }
        }

        void writeLongLE(long value) {
            ensure(8);
            for (int i = 0; i < 8; i++) {
                data[size++] = (byte) ((value >>> (i * 8)) & 0xff);
            }
        }

        void ensure(int extra) {
            int needed = size + extra;
            if (needed > data.length) {
                data = java.util.Arrays.copyOf(data, Math.max(needed, data.length * 2));
            }
        }

        byte[] toByteArray() {
            return java.util.Arrays.copyOf(data, size);
        }
    }

    public static BindResult bindSharedLibraryC(String cSource, String functionName, FunctionDescriptor descriptor) {
        return bindSharedLibraryC(cSource, functionName, descriptor, new String[0]);
    }

    public static BindResult bindSharedLibraryC(String cSource, String functionName, FunctionDescriptor descriptor, String[] flags) {
        return bindSharedLibrarySource(cSource, functionName, descriptor, false, flags, true, true);
    }

    public static BindResult bindSharedLibraryCpp(String cppSource, String functionName, FunctionDescriptor descriptor) {
        return bindSharedLibraryCpp(cppSource, functionName, descriptor, new String[0]);
    }

    public static BindResult bindSharedLibraryCpp(String cppSource, String functionName, FunctionDescriptor descriptor, String[] flags) {
        return bindSharedLibrarySource(cppSource, functionName, descriptor, true, flags, true, true);
    }

    private static BindResult bindSharedLibrarySource(String source, String functionName, FunctionDescriptor descriptor, boolean cpp, String[] flags, boolean critical, boolean allowHeapAccess) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(functionName, "functionName");
        Objects.requireNonNull(descriptor, "descriptor");
        validateCIdentifier(functionName);
        try {
            Path lib = compileSharedLibrary(source, functionName, cpp, flags, false);
            try {
                MethodHandle handle = bindLibrarySymbol(lib, functionName, descriptor, critical, allowHeapAccess);
                return new BindResult(handle, lib, functionName);
            } finally {
                cleanupLoadedTempLibrary(lib);
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to bind native source for " + functionName, e);
        }
    }

    public static Path compileSharedLibrary(String source, String functionName, boolean cpp) throws IOException {
        return compileSharedLibrary(source, functionName, cpp, new String[0]);
    }

    public static Path compileSharedLibrary(String source, String functionName, boolean cpp, String[] extraFlags) throws IOException {
        return compileSharedLibrary(source, functionName, cpp, extraFlags, true);
    }

    private static Path compileSharedLibrary(String source, String functionName, boolean cpp, String[] extraFlags, boolean registerDeleteOnExit) throws IOException {
        Objects.requireNonNull(functionName, "functionName");
        validateCIdentifier(functionName);
        Path dir = Files.createTempDirectory("intrinsic-native-");
        String ext = cpp ? ".cpp" : ".c";
        Path srcFile = dir.resolve("native" + ext);
        String libName = System.mapLibraryName("intrinsic_native_" + sanitize(functionName));
        Path libFile = dir.resolve(libName);
        Path defFile = dir.resolve("exports.def");
        try {
            Files.writeString(srcFile, source);

            List<String> cmd = new ArrayList<>();
            cmd.add("clang");
            if (cpp) {
                cmd.add("-std=c++17");
            } else {
                cmd.add("-std=c11");
            }
            String osName = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
            boolean mac = osName.contains("mac") || osName.contains("darwin");
            boolean windows = osName.contains("win");
            cmd.add("-O3");
            cmd.add(mac ? "-dynamiclib" : "-shared");
            if (!windows) {
                cmd.add("-fPIC");
            }
            cmd.add("-fno-stack-protector");
            if (isLinux()) cmd.add("-fno-plt");
            if (windows) {
                // Export the requested symbol from the PE/COFF DLL so SymbolLookup can find it.
                Files.writeString(defFile, "EXPORTS\n  " + functionName + "\n");
                if (hasGnuOrMingwTarget(extraFlags)) {
                    cmd.add(defFile.toAbsolutePath().toString());
                } else {
                    cmd.add("-Xlinker");
                    cmd.add("/DEF:" + defFile.toAbsolutePath());
                }
            }
            if (extraFlags != null) {
                for (String flag : extraFlags) {
                    if (flag != null && !flag.isBlank()) cmd.add(flag);
                }
            }
            cmd.addAll(List.of(
                    srcFile.toAbsolutePath().toString(),
                    "-o",
                    libFile.toAbsolutePath().toString()));
            runCommand(cmd, dir);
            Files.deleteIfExists(srcFile);
            Files.deleteIfExists(defFile);
            if (registerDeleteOnExit) {
                dir.toFile().deleteOnExit();
                libFile.toFile().deleteOnExit();
            }
            return libFile;
        } catch (Throwable t) {
            deleteRecursivelyQuietly(dir);
            throw t;
        }
    }

    private static void cleanupLoadedTempLibrary(Path libFile) {
        if (libFile == null) {
            return;
        }
        Path dir = libFile.getParent();
        boolean libDeleted = false;
        try {
            Files.deleteIfExists(libFile);
            libDeleted = true;
        } catch (IOException ignored) {
            libFile.toFile().deleteOnExit();
        }
        if (dir != null) {
            try {
                if (libDeleted) {
                    Files.deleteIfExists(dir);
                } else {
                    dir.toFile().deleteOnExit();
                }
            } catch (IOException ignored) {
                dir.toFile().deleteOnExit();
            }
        }
    }

    private static boolean hasGnuOrMingwTarget(String[] extraFlags) {
        if (extraFlags == null) {
            return false;
        }
        for (int i = 0; i < extraFlags.length; i++) {
            String flag = extraFlags[i];
            if (flag == null) {
                continue;
            }
            String lower = flag.toLowerCase(Locale.ROOT);
            String target = null;
            if (lower.startsWith("--target=")) {
                target = lower.substring("--target=".length());
            } else if (lower.startsWith("-target=")) {
                target = lower.substring("-target=".length());
            } else if (lower.equals("--target") || lower.equals("-target")) {
                if (i + 1 < extraFlags.length && extraFlags[i + 1] != null) {
                    target = extraFlags[++i].toLowerCase(Locale.ROOT);
                }
            }
            if (target != null && (target.contains("gnu") || target.contains("mingw"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLinux() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
    }

    private static void validateCIdentifier(String name) {
        if (name.isEmpty()) {
            throw new IllegalArgumentException("functionName is empty");
        }
        char first = name.charAt(0);
        if (!((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z') || first == '_')) {
            throw new IllegalArgumentException("Invalid C function name: " + name);
        }
        for (int i = 1; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_')) {
                throw new IllegalArgumentException("Invalid C function name: " + name);
            }
        }
    }

    private static String sanitize(String name) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.length() == 0 ? "fn" : sb.toString();
    }

    private static void runCommand(List<String> cmd, Path dir) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        byte[] out = p.getInputStream().readAllBytes();
        int code;
        try {
            code = p.waitFor();
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("Command interrupted: " + String.join(" ", cmd), e);
        }
        if (code != 0) {
            String text = new String(out, StandardCharsets.UTF_8);
            throw new IOException("Command failed (" + code + "): " + String.join(" ", cmd) + "\n" + text);
        }
    }
}

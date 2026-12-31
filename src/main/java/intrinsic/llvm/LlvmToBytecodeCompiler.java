package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Call;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FCmp;
import intrinsic.llvm.LlvmIr.FNeg;
import intrinsic.llvm.LlvmIr.FastMath;
import intrinsic.llvm.LlvmIr.FloatConst;
import intrinsic.llvm.LlvmIr.Freeze;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrModule;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.NullPtr;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.vector.IntrinsicDouble4;
import intrinsic.vector.IntrinsicFloat8;
import intrinsic.vector.IntrinsicInt16;
import intrinsic.vector.IntrinsicInt8;
import intrinsic.vector.IntrinsicLong4;
import java.io.File;
import java.io.IOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.TypeKind;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;

public final class LlvmToBytecodeCompiler {
    private static final AtomicLong KERNEL_ID = new AtomicLong();
    private static final ClassDesc CD_UNSAFE = ClassDesc.of("jdk.internal.misc.Unsafe");
    private static final boolean UNSAFE_ARRAY_BASE_OFFSET_RETURNS_INT = unsafeArrayBaseOffsetReturnsInt();
    private static final MethodTypeDesc MTD_UNSAFE_ARRAY_BASE_OFFSET = MethodTypeDesc.of(
            UNSAFE_ARRAY_BASE_OFFSET_RETURNS_INT ? ConstantDescs.CD_int : ConstantDescs.CD_long,
            ConstantDescs.CD_Class);

    private static boolean unsafeArrayBaseOffsetReturnsInt() {
        try {
            intrinsic.Intrinsic.initialize();
            return jdk.internal.misc.Unsafe.class.getMethod("arrayBaseOffset", Class.class).getReturnType() == int.class;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void emitArrayBaseOffset(CodeBuilder code, ClassDesc owner, ClassDesc arrayClass) {
        code.getstatic(owner, "U", CD_UNSAFE);
        code.ldc(arrayClass);
        code.invokevirtual(CD_UNSAFE, "arrayBaseOffset", MTD_UNSAFE_ARRAY_BASE_OFFSET);
        if (UNSAFE_ARRAY_BASE_OFFSET_RETURNS_INT) {
            code.i2l();
        }
    }
    private static final ClassDesc CD_FORCE_INLINE = ClassDesc.of("jdk.internal.vm.annotation.ForceInline");
    private static final ClassDesc CD_STABLE = ClassDesc.of("jdk.internal.vm.annotation.Stable");
    private static final ClassDesc CD_MATH = ClassDesc.of("java.lang.Math");
    private static final ClassDesc CD_SHORT = ClassDesc.of("java.lang.Short");
    private static final ClassDesc CD_INTEGER = ClassDesc.of("java.lang.Integer");
    private static final ClassDesc CD_LONG = ClassDesc.of("java.lang.Long");
    private static final ClassDesc CD_FLOAT = ClassDesc.of("java.lang.Float");
    private static final ClassDesc CD_DOUBLE = ClassDesc.of("java.lang.Double");
    private static final ClassDesc CD_OBJECT = ConstantDescs.CD_Object;
    private static final ClassDesc CD_ILLEGAL_STATE_EXCEPTION = ClassDesc.of("java.lang.IllegalStateException");
    private static final ClassDesc CD_ARITHMETIC_EXCEPTION = ClassDesc.of("java.lang.ArithmeticException");
    private static final ClassDesc CD_MH = ClassDesc.of("java.lang.invoke.MethodHandle");
    private static final Path CACHE_DIR = Path.of(System.getProperty("user.home", "."), ".cache", "intrinsic-llvm");
    private static final double LN2 = Math.log(2.0);
    private static final ThreadLocal<HyperLane.Report> LAST_REPORT =
            ThreadLocal.withInitial(() -> HyperLane.Report.skipped("not run"));
    private static volatile String clangVersion;
    private static final boolean DEBUG = Boolean.getBoolean("intrinsic.debug");

    private record EdgeSplit(String predLabel, String targetLabel, Label label, List<IrPhi> phis) {}

    private LlvmToBytecodeCompiler() {
    }

    public static HyperLane.Report lastHyperLaneReport() {
        return LAST_REPORT.get();
    }

    public static boolean isClangAvailable() {
        try {
            Process p = new ProcessBuilder("clang", "--version").redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor() == 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static MethodHandle compileC(Path cFile, String functionName, String... extraFlags) {
        try {
            String source = Files.readString(cFile, StandardCharsets.UTF_8);
            long vecMask = vectorCapabilityMask();
            String metaKey = metaCacheKey(cFile, source, functionName, extraFlags, vecMask);
            MethodHandle fastHit = tryLoadViaMetaIndex(metaKey, functionName, extraFlags, vecMask);
            if (fastHit != null) {
                return fastHit;
            }

            Path tempLl = Files.createTempFile("intrinsic-llvm-", ".ll");
            Path tempDep = Files.createTempFile("intrinsic-llvm-", ".d");
            try {
                List<String> cmd = new ArrayList<>();
                cmd.add("clang");
                cmd.add("-O3");
                cmd.add("-fno-discard-value-names");
                cmd.add("-fno-unroll-loops");
                cmd.add("-fno-vectorize");
                cmd.add("-fno-slp-vectorize");
                cmd.add("-fno-math-errno");
                cmd.add("-fno-trapping-math");
                if (File.separatorChar == '\\') {
                    cmd.add("-ffreestanding");
                    cmd.add("-fno-builtin");
                }
                cmd.add("-fno-builtin-memcpy");
                cmd.add("-fno-builtin-memset");
                cmd.add("-fno-builtin-memmove");
                Collections.addAll(cmd, extraFlags);
                cmd.add("-MMD");
                cmd.add("-MF");
                cmd.add(tempDep.toAbsolutePath().toString());
                cmd.add("-S");
                cmd.add("-emit-llvm");
                cmd.add(cFile.toAbsolutePath().toString());
                cmd.add("-o");
                cmd.add(tempLl.toAbsolutePath().toString());

                Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                int exit = p.waitFor();
                if (exit != 0) {
                    throw new IllegalStateException("clang failed (exit " + exit + "):\n" + output);
                }

                List<Path> deps = normalizeDeps(parseDepfile(tempDep));
                if (deps.isEmpty()) {
                    deps = List.of(cFile.toAbsolutePath().normalize());
                }
                String depKey = depCacheKey(deps, functionName, extraFlags, vecMask);
                MethodHandle depHit = loadFromCache(depKey, functionName);
                if (depHit != null) {
                    saveDepsIndex(metaKey, deps);
                    return depHit;
                }

                String ir = Files.readString(tempLl, StandardCharsets.UTF_8);
                IrModule mod = LlvmIrParser.parse(ir);
                mod = intrinsic.llvm.pass.InlinerPass.inlineModule(mod, functionName, Map.of());
                IrFunction fn = LlvmIrOptimizer.optimize(findFunction(mod, functionName));
                HyperLane.Result hl = HyperLane.tryVectorize(fn);
                HyperLane.Report report = hl.report();
                String className = "java/lang/invoke/LlvmKernel$$" + KERNEL_ID.incrementAndGet();
                MethodType mt = methodTypeOf(fn);
                MethodHandle vectorHandle = hl.handle().orElse(null);
                if (vectorHandle != null && !vectorHandle.type().equals(mt)) {
                    vectorHandle = null;
                }
                if (vectorHandle != null && report.needsAliasCheck()
                        && !isSelfGuardedPattern(report.pattern())
                        && !canEmitVectorDispatchWithAliasGuard(fn, report.pattern())) {
                    vectorHandle = null;
                    report = new HyperLane.Report(false, report.pattern(), report.lanes(),
                            "alias guard unavailable for parameter layout", false,
                            report.breakEvenN(), report.arithmeticIntensity());
                }
                LAST_REPORT.set(report);
                debugHyperLane(fn, report);
                String pattern = vectorHandle != null ? report.pattern() : null;
                boolean needsAliasCheck = vectorHandle != null && report.needsAliasCheck();
                byte[] bytes = emitClass(className, fn, pattern, needsAliasCheck);
                // Dynamic-spec kernels (getv*, slp*, elem2D*, stencil2D*, gemm*) cannot be re-bound from a pattern name alone.
                if (pattern == null || HyperLane.vectorHandleForPattern(pattern) != null) {
                    saveCacheEntry(depKey, metaKey, deps, bytes, mt, pattern, needsAliasCheck);
                }
                return defineKernel(bytes, functionName, mt, vectorHandle);
            } finally {
                Files.deleteIfExists(tempLl);
                Files.deleteIfExists(tempDep);
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to compile C function '" + functionName + "' from " + cFile, t);
        }
    }

    public static MethodHandle compileC(Path cFile, String functionName, MethodHandle fallback, String... extraFlags) {
        if (fallback == null) {
            throw new IllegalArgumentException("fallback must not be null");
        }
        try {
            MethodHandle compiled = compileC(cFile, functionName, extraFlags);
            return verifyTypeOrFallback(compiled, fallback, "compileC");
        } catch (Throwable t) {
            return fallbackOrDebug(fallback, t, "compileC");
        }
    }

    public static MethodHandle compileIr(String llvmIr, String functionName) {
        return compileIrSpecialized(llvmIr, functionName, Map.of());
    }

    public static MethodHandle compileIrSpecialized(String llvmIr, String functionName, Map<String, IrOperand> constants) {
        return compileIrModule(LlvmIrParser.parse(llvmIr), functionName, constants);
    }

    public static MethodHandle compileIrModule(IrModule mod, String functionName) {
        return compileIrModule(mod, functionName, Map.of());
    }

    public static MethodHandle compileIrModule(IrModule mod, String functionName, Map<String, IrOperand> constants) {
        mod = intrinsic.llvm.pass.InlinerPass.inlineModule(mod, functionName, constants);
        IrFunction fn = LlvmIrOptimizer.specializeAndOptimize(findFunction(mod, functionName), constants);
        HyperLane.Result hl = HyperLane.tryVectorize(fn);
        HyperLane.Report report = hl.report();
        String className = "java/lang/invoke/LlvmKernel$$" + KERNEL_ID.incrementAndGet();
        MethodHandle vectorHandle = hl.handle().orElse(null);
        if (vectorHandle != null && !vectorHandle.type().equals(methodTypeOf(fn))) {
            vectorHandle = null;
        }
        if (vectorHandle != null && report.needsAliasCheck()
                && !isSelfGuardedPattern(report.pattern())
                && !canEmitVectorDispatchWithAliasGuard(fn, report.pattern())) {
            vectorHandle = null;
            report = new HyperLane.Report(false, report.pattern(), report.lanes(),
                    "alias guard unavailable for parameter layout", false,
                    report.breakEvenN(), report.arithmeticIntensity());
        }
        LAST_REPORT.set(report);
        debugHyperLane(fn, report);
        String pattern = vectorHandle != null ? report.pattern() : null;
        boolean needsAliasCheck = vectorHandle != null && report.needsAliasCheck();
        byte[] bytes = emitClass(className, fn, pattern, needsAliasCheck);
        return defineKernel(bytes, functionName, methodTypeOf(fn), vectorHandle);
    }

    public static MethodHandle compileIrResource(Class<?> owner, String resourcePath, String functionName) {
        return compileIrResourceSpecialized(owner, resourcePath, functionName, Map.of());
    }

    public static MethodHandle compileIrResourceSpecialized(Class<?> owner, String resourcePath, String functionName, Map<String, IrOperand> constants) {
        if (owner == null) {
            throw new IllegalArgumentException("owner must not be null");
        }
        if (resourcePath == null || resourcePath.isBlank()) {
            throw new IllegalArgumentException("resourcePath must not be blank");
        }
        try (java.io.InputStream in = owner.getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new IllegalArgumentException("Missing LLVM IR resource '" + resourcePath + "' for " + owner.getName());
            }
            String ir = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return compileIrSpecialized(ir, functionName, constants);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to load LLVM IR resource '" + resourcePath + "' for " + owner.getName(), t);
        }
    }

    public static MethodHandle compileIr(String llvmIr, String functionName, MethodHandle fallback) {
        if (fallback == null) {
            throw new IllegalArgumentException("fallback must not be null");
        }
        try {
            MethodHandle compiled = compileIr(llvmIr, functionName);
            return verifyTypeOrFallback(compiled, fallback, "compileIr");
        } catch (Throwable t) {
            return fallbackOrDebug(fallback, t, "compileIr");
        }
    }

    public static MethodHandle compileIrSpecialized(String llvmIr, String functionName, Map<String, IrOperand> constants, MethodHandle fallback) {
        if (fallback == null) {
            throw new IllegalArgumentException("fallback must not be null");
        }
        try {
            MethodHandle compiled = compileIrSpecialized(llvmIr, functionName, constants);
            return verifyTypeOrFallback(compiled, fallback, "compileIrSpecialized");
        } catch (Throwable t) {
            return fallbackOrDebug(fallback, t, "compileIrSpecialized");
        }
    }

    public static MethodHandle compileIrResource(Class<?> owner, String resourcePath, String functionName, MethodHandle fallback) {
        if (fallback == null) {
            throw new IllegalArgumentException("fallback must not be null");
        }
        try {
            MethodHandle compiled = compileIrResource(owner, resourcePath, functionName);
            return verifyTypeOrFallback(compiled, fallback, "compileIrResource");
        } catch (Throwable t) {
            return fallbackOrDebug(fallback, t, "compileIrResource");
        }
    }

    private static MethodHandle verifyTypeOrFallback(MethodHandle compiled, MethodHandle fallback, String op) {
        if (!compiled.type().equals(fallback.type())) {
            if (DEBUG) {
                System.err.println("[Intrinsic][LLVM] " + op + " fallback: signature mismatch compiled=" + compiled.type() + " fallback=" + fallback.type());
            }
            return fallback;
        }
        return compiled;
    }

    private static MethodHandle fallbackOrDebug(MethodHandle fallback, Throwable t, String op) {
        if (t instanceof VirtualMachineError vme) {
            throw vme;
        }
        if (DEBUG) {
            System.err.println("[Intrinsic][LLVM] " + op + " fallback: " + t);
            t.printStackTrace(System.err);
        }
        return fallback;
    }

    // When lastHyperLaneReport().vectorized() is true, callers must bind the static VEC MethodHandle field before invoking the generated method
    public static byte[] compileIrBytes(String llvmIr, String functionName) {
        IrModule mod = LlvmIrParser.parse(llvmIr);
        mod = intrinsic.llvm.pass.InlinerPass.inlineModule(mod, functionName, Map.of());
        IrFunction fn = LlvmIrOptimizer.optimize(findFunction(mod, functionName));
        HyperLane.Result hl = HyperLane.tryVectorize(fn);
        HyperLane.Report report = hl.report();
        String className = "java/lang/invoke/LlvmKernel$$" + KERNEL_ID.incrementAndGet();
        MethodHandle vectorHandle = hl.handle().orElse(null);
        if (vectorHandle != null && !vectorHandle.type().equals(methodTypeOf(fn))) {
            vectorHandle = null;
        }
        if (vectorHandle != null && report.needsAliasCheck()
                && !isSelfGuardedPattern(report.pattern())
                && !canEmitVectorDispatchWithAliasGuard(fn, report.pattern())) {
            vectorHandle = null;
            report = new HyperLane.Report(false, report.pattern(), report.lanes(),
                    "alias guard unavailable for parameter layout", false,
                    report.breakEvenN(), report.arithmeticIntensity());
        }
        LAST_REPORT.set(report);
        debugHyperLane(fn, report);
        String pattern = vectorHandle != null ? report.pattern() : null;
        boolean needsAliasCheck = vectorHandle != null && report.needsAliasCheck();
        return emitClass(className, fn, pattern, needsAliasCheck);
    }


    public static String explainIr(String llvmIr, String functionName) {
        HyperLane.Report previous = LAST_REPORT.get();
        try {
            if (llvmIr == null) {
                return "HyperLane diagnostic error: llvmIr must not be null";
            }
            if (functionName == null || functionName.isBlank()) {
                return "HyperLane diagnostic error: functionName must not be blank";
            }
            return explainIrModule(LlvmIrParser.parse(llvmIr), functionName);
        } catch (Throwable t) {
            return "HyperLane diagnostic error for " + (functionName == null ? "<null>" : functionName) + ": " + t;
        } finally {
            LAST_REPORT.set(previous);
        }
    }

    public static String explainIrModule(IrModule mod, String functionName) {
        HyperLane.Report previous = LAST_REPORT.get();
        try {
            mod = intrinsic.llvm.pass.InlinerPass.inlineModule(mod, functionName, Map.of());
            IrFunction fn = findDefinedFunctionOrNull(mod, functionName);
            if (fn == null) {
                return missingFunctionDiagnostic(mod, functionName);
            }
            IrFunction optimized = LlvmIrOptimizer.optimize(fn);
            HyperLane.Result result = HyperLane.tryVectorize(optimized);
            HyperLane.Report report = result.report();
            return diagnosticExplanation(optimized, report);
        } catch (Throwable t) {
            return "HyperLane diagnostic error for " + (functionName == null ? "<null>" : functionName) + ": " + t;
        } finally {
            LAST_REPORT.set(previous);
        }
    }

    public static String explainIrResource(Class<?> owner, String resourcePath, String functionName) {
        HyperLane.Report previous = LAST_REPORT.get();
        try {
            if (owner == null) {
                return "HyperLane diagnostic error: owner must not be null";
            }
            if (resourcePath == null || resourcePath.isBlank()) {
                return "HyperLane diagnostic error: resourcePath must not be blank";
            }
            if (functionName == null || functionName.isBlank()) {
                return "HyperLane diagnostic error: functionName must not be blank";
            }
            try (java.io.InputStream in = owner.getResourceAsStream(resourcePath)) {
                if (in == null) {
                    return "HyperLane diagnostic error: missing LLVM IR resource '" + resourcePath + "' for " + owner.getName();
                }
                String ir = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                IrModule mod = LlvmIrParser.parse(ir);
                mod = intrinsic.llvm.pass.InlinerPass.inlineModule(mod, functionName, Map.of());
                IrFunction fn = findDefinedFunctionOrNull(mod, functionName);
                if (fn == null) {
                    return missingFunctionDiagnostic(mod, functionName);
                }
                IrFunction optimized = LlvmIrOptimizer.optimize(fn);
                HyperLane.Result result = HyperLane.tryVectorize(optimized);
                return diagnosticExplanation(optimized, result.report());
            }
        } catch (Throwable t) {
            return "HyperLane diagnostic error for " + (functionName == null ? "<null>" : functionName) + ": " + t;
        } finally {
            LAST_REPORT.set(previous);
        }
    }

    private static IrFunction findDefinedFunctionOrNull(IrModule mod, String functionName) {
        for (IrFunction fn : mod.functions()) {
            if (fn.name().equals(functionName) && !fn.blocks().isEmpty()) {
                return fn;
            }
        }
        return null;
    }

    private static String missingFunctionDiagnostic(IrModule mod, String functionName) {
        List<String> names = new ArrayList<>();
        for (IrFunction fn : mod.functions()) {
            if (!fn.blocks().isEmpty()) {
                names.add(fn.name());
            }
        }
        String available = names.isEmpty() ? "<none>" : String.join(", ", names);
        return "HyperLane diagnostic error: function '" + functionName + "' not found, available defined functions: " + available;
    }

    private static void debugHyperLane(IrFunction fn, HyperLane.Report report) {
        if (DEBUG) {
            System.err.println(report.formatExplanation(fn.name()));
        }
    }

    private static String diagnosticExplanation(IrFunction fn, HyperLane.Report report) {
        if (report.vectorized()) {
            return report.formatExplanation(fn.name());
        }
        if (hasFloatingReductionWithoutReassoc(fn)) {
            StringBuilder sb = new StringBuilder();
            sb.append("HyperLane SCALAR: ").append(fn.name()).append('\n');
            sb.append("  pattern: ").append(report.pattern()).append('\n');
            sb.append("  lanes: ").append(report.lanes()).append('\n');
            sb.append("  aliasCheck: ").append(report.needsAliasCheck()).append('\n');
            sb.append("  reason: floating-point reduction uses fadd without reassoc").append('\n');
            sb.append("  fix: Use -fassociative-math -fno-signed-zeros (or -ffast-math) so floating-point reductions can be vectorized").append('\n');
            return sb.toString();
        }
        return report.formatExplanation(fn.name());
    }

    private static boolean hasFloatingReductionWithoutReassoc(IrFunction fn) {
        Map<String, IrPhi> phiDefs = new HashMap<>();
        Map<String, IrInst> instDefs = new HashMap<>();
        List<IrPhi> floatPhis = new ArrayList<>();
        for (IrBlock block : fn.blocks()) {
            for (IrPhi phi : block.phis()) {
                phiDefs.put(phi.dest(), phi);
                if (phi.type().isFloat()) {
                    floatPhis.add(phi);
                }
            }
            for (IrInst inst : block.instructions()) {
                String dest = instDest(inst);
                if (dest != null) {
                    instDefs.put(dest, inst);
                }
            }
        }
        if (floatPhis.isEmpty()) {
            return false;
        }
        for (IrPhi start : floatPhis) {
            Set<String> visitedPlain = new HashSet<>();
            Set<String> visitedBad = new HashSet<>();
            java.util.ArrayDeque<String> stackVars = new java.util.ArrayDeque<>();
            java.util.ArrayDeque<Boolean> stackBad = new java.util.ArrayDeque<>();
            for (IrIncoming inc : start.incomings()) {
                if (inc.value() instanceof Var v) {
                    stackVars.push(v.name());
                    stackBad.push(Boolean.FALSE);
                }
            }
            while (!stackVars.isEmpty()) {
                String name = stackVars.pop();
                boolean bad = stackBad.pop();
                if (name.equals(start.dest())) {
                    if (bad) {
                        return true;
                    }
                    continue;
                }
                Set<String> seen = bad ? visitedBad : visitedPlain;
                if (!seen.add(name)) {
                    continue;
                }
                IrPhi phi = phiDefs.get(name);
                if (phi != null) {
                    for (IrIncoming inc : phi.incomings()) {
                        if (inc.value() instanceof Var v) {
                            stackVars.push(v.name());
                            stackBad.push(bad);
                        }
                    }
                    continue;
                }
                IrInst inst = instDefs.get(name);
                if (inst == null) {
                    continue;
                }
                boolean nextBad = bad;
                if (inst instanceof BinOp b && b.type().isFloat() && b.op().equals("fadd") && !FastMath.canReassociate(b.flags())) {
                    nextBad = true;
                }
                pushOperandVars(inst, nextBad, stackVars, stackBad);
            }
        }
        return false;
    }

    private static void pushOperandVars(IrInst inst, boolean bad, java.util.ArrayDeque<String> vars, java.util.ArrayDeque<Boolean> flags) {
        switch (inst) {
            case BinOp b -> {
                if (b.lhs() instanceof Var v) { vars.push(v.name()); flags.push(bad); }
                if (b.rhs() instanceof Var v) { vars.push(v.name()); flags.push(bad); }
            }
            case FNeg n -> {
                if (n.operand() instanceof Var v) { vars.push(v.name()); flags.push(bad); }
            }
            case Select s -> {
                if (s.cond() instanceof Var v) { vars.push(v.name()); flags.push(bad); }
                if (s.trueVal() instanceof Var v) { vars.push(v.name()); flags.push(bad); }
                if (s.falseVal() instanceof Var v) { vars.push(v.name()); flags.push(bad); }
            }
            case Cast c -> {
                if (c.value() instanceof Var v) { vars.push(v.name()); flags.push(bad); }
            }
            case Freeze f -> {
                if (f.value() instanceof Var v) { vars.push(v.name()); flags.push(bad); }
            }
            case Call c -> {
                for (IrOperand arg : c.args()) {
                    if (arg instanceof Var v) { vars.push(v.name()); flags.push(bad); }
                }
            }
            default -> {
            }
        }
    }
    private static MethodHandle tryLoadViaMetaIndex(String metaKey, String functionName, String[] extraFlags, long vecMask) {
        Path depsIndex = CACHE_DIR.resolve(metaKey + ".deps");
        if (!Files.exists(depsIndex)) {
            return null;
        }
        try {
            List<String> lines = Files.readAllLines(depsIndex, StandardCharsets.UTF_8);
            if (lines.isEmpty()) {
                return null;
            }
            List<Path> deps = new ArrayList<>(lines.size());
            for (String line : lines) {
                if (!line.isEmpty()) {
                    deps.add(Path.of(line));
                }
            }
            if (deps.isEmpty()) {
                return null;
            }
            String depKey = depCacheKey(deps, functionName, extraFlags, vecMask);
            if (depKey == null) {
                return null;
            }
            return loadFromCache(depKey, functionName);
        } catch (IOException ignored) {
            return null;
        }
    }

    private static MethodHandle loadFromCache(String key, String functionName) {
        Path cachedClass = CACHE_DIR.resolve(key + ".class");
        Path cachedSig = CACHE_DIR.resolve(key + ".sig");
        Path cachedHl = CACHE_DIR.resolve(key + ".hl");
        if (!Files.exists(cachedClass) || !Files.exists(cachedSig)) {
            return null;
        }
        try {
            byte[] bytes = Files.readAllBytes(cachedClass);
            String sig = Files.readString(cachedSig, StandardCharsets.UTF_8).trim();
            String hl = Files.exists(cachedHl) ? Files.readString(cachedHl, StandardCharsets.UTF_8).trim() : "";
            MethodHandle vec = null;
            boolean needsAliasCheck = false;
            if (!hl.isEmpty()) {
                String pattern = hl;
                if (hl.endsWith(":checked")) {
                    pattern = hl.substring(0, hl.length() - ":checked".length());
                    needsAliasCheck = true;
                }
                vec = HyperLane.vectorHandleForPattern(pattern);
                if (vec == null) {
                    return null;
                }
                vec = HyperLane.wrapCachedHandle(pattern, vec, needsAliasCheck, key + ":" + functionName);
                hl = pattern;
            }
            MethodType mt = MethodType.fromMethodDescriptorString(sig, null);
            if (vec != null && !vec.type().equals(mt)) {
                return null;
            }
            LAST_REPORT.set(hl.isEmpty()
                    ? HyperLane.Report.skipped("loaded from disk cache")
                    : hl.contains("F64")
                            ? HyperLane.Report.matchedDouble(hl, needsAliasCheck)
                            : hl.contains("I64")
                                    ? HyperLane.Report.matchedLong(hl, needsAliasCheck)
                                    : (hl.contains("I16") || hl.contains("U16"))
                                            ? HyperLane.Report.matchedShort(hl, needsAliasCheck)
                                            : (hl.contains("I32") || hl.contains("I8") || hl.contains("U8"))
                                                    ? HyperLane.Report.matchedInt(hl, needsAliasCheck)
                                                    : HyperLane.Report.matched(hl, needsAliasCheck));
            return defineKernel(bytes, functionName, mt, vec);
        } catch (NoSuchFileException ignored) {
            return null;
        } catch (IOException | IllegalArgumentException ignored) {
            return null;
        }
    }

    private static void saveCacheEntry(String depKey, String metaKey, List<Path> deps, byte[] bytes, MethodType mt,
                                       String pattern, boolean needsAliasCheck) {
        try {
            Files.createDirectories(CACHE_DIR);
            String hl = pattern == null ? "" : (needsAliasCheck ? pattern + ":checked" : pattern);
            writeAtomically(CACHE_DIR.resolve(depKey + ".hl"), hl.getBytes(StandardCharsets.UTF_8));
            writeAtomically(CACHE_DIR.resolve(depKey + ".sig"), mt.toMethodDescriptorString().getBytes(StandardCharsets.UTF_8));
            writeAtomically(CACHE_DIR.resolve(depKey + ".class"), bytes);
            saveDepsIndex(metaKey, deps);
        } catch (IOException ignored) {
        }
    }

    private static void saveDepsIndex(String metaKey, List<Path> deps) {
        try {
            Files.createDirectories(CACHE_DIR);
            StringBuilder sb = new StringBuilder();
            for (Path dep : deps) {
                sb.append(dep.toString()).append('\n');
            }
            writeAtomically(CACHE_DIR.resolve(metaKey + ".deps"), sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private static void writeAtomically(Path target, byte[] data) throws IOException {
        Path tmp = Files.createTempFile(CACHE_DIR, target.getFileName().toString() + ".", ".tmp");
        try {
            Files.write(tmp, data);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static IrFunction findFunction(IrModule mod, String name) {
        for (IrFunction fn : mod.functions()) {
            if (fn.name().equals(name)) {
                return fn;
            }
        }
        throw new IllegalArgumentException("Function @" + name + " not found in LLVM IR module");
    }

    private static MethodHandle defineKernel(byte[] bytes, String functionName, MethodType mt, MethodHandle vectorHandle) {
        Intrinsic.initialize();
        MethodHandles.Lookup lookup = Intrinsic.definePrivilegedHiddenClass(MethodHandles.class, bytes);
        if (lookup == null) {
            throw new IllegalStateException("Failed to define LLVM kernel hidden class", Intrinsic.lastDefineError());
        }
        try {
            if (vectorHandle != null) {
                MethodHandle setter = lookup.findStaticSetter(lookup.lookupClass(), "VEC", MethodHandle.class);
                setter.invoke(vectorHandle);
            }
            return lookup.findStatic(lookup.lookupClass(), functionName, mt);
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to bind compiled LLVM kernel @" + functionName, t);
        }
    }

    private static byte[] emitClass(String internalName, IrFunction fn, String hlPattern, boolean needsAliasCheck) {
        ClassDesc owner = ClassDesc.ofInternalName(internalName);
        MethodTypeDesc mtd = methodTypeDescOf(fn);
        boolean hasVector = hlPattern != null && !hlPattern.isEmpty();
        return ClassFile.of().build(owner, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withSuperclass(CD_OBJECT);
            cb.withField("U", CD_UNSAFE, fb -> fb.withFlags(ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL));
            if (hasVector) {
                cb.withField("VEC", CD_MH, fb -> fb.withFlags(ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC)
                        .with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(CD_STABLE))));
            }
            cb.withMethod(ConstantDescs.CLASS_INIT_NAME, MethodTypeDesc.of(ConstantDescs.CD_void), ClassFile.ACC_STATIC, mb ->
                    mb.withCode(code -> {
                        code.invokestatic(CD_UNSAFE, "getUnsafe", MethodTypeDesc.of(CD_UNSAFE));
                        code.putstatic(owner, "U", CD_UNSAFE);
                        code.return_(TypeKind.VOID);
                    }));
            if (!hasVector) {
                cb.withMethod(fn.name(), mtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL, mb -> {
                    mb.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(CD_FORCE_INLINE)));
                    mb.withCode(code -> emitFunction(owner, code, fn));
                });
            } else {
                cb.withMethod(fn.name(), mtd, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL, mb -> {
                    mb.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(CD_FORCE_INLINE)));
                    mb.withCode(code -> {
                        if (needsAliasCheck && !isSelfGuardedPattern(hlPattern)) {
                            emitVectorDispatchWithAliasGuard(code, owner, fn, hlPattern, mtd);
                        } else {
                            emitVecHandleOrThrow(code, owner);
                            emitLoadAllArgs(code, fn);
                            code.invokevirtual(CD_MH, "invokeExact", mtd);
                            emitReturn(code, fn.returnType());
                        }
                    });
                });
            }
        });
    }

    private static void emitVecHandleOrThrow(CodeBuilder code, ClassDesc owner) {
        code.getstatic(owner, "VEC", CD_MH);
        code.dup();
        Label vecReady = code.newLabel();
        code.ifnonnull(vecReady);
        code.pop();
        code.new_(ClassDesc.of("java.lang.IllegalStateException"));
        code.dup();
        code.ldc("Static VEC handle is not bound on compiled kernel class");
        code.invokespecial(ClassDesc.of("java.lang.IllegalStateException"), ConstantDescs.INIT_NAME,
                MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String));
        code.athrow();
        code.labelBinding(vecReady);
    }

    private static void emitLoadAllArgs(CodeBuilder code, IrFunction fn) {
        int slot = 0;
        for (IrParam p : fn.params()) {
            loadParam(code, p, slot);
            slot += paramSlotCount(p);
        }
    }

    private static void loadParam(CodeBuilder code, IrParam p, int slot) {
        if (p.isHeapArray()) {
            code.aload(slot);
        } else {
            switch (p.type()) {
                case I64, PTR -> code.lload(slot);
                case F32 -> code.fload(slot);
                case F64 -> code.dload(slot);
                default -> code.iload(slot);
            }
        }
    }

    private static int paramSlotCount(IrParam p) {
        return p.isHeapArray() ? 1 : p.type().slotCount();
    }

    private static boolean isSelfGuardedPattern(String hlPattern) {
        return hlPattern.startsWith("slp")
                || hlPattern.startsWith("getv")
                || hlPattern.startsWith("elem2D")
                || hlPattern.startsWith("stencil2D")
                || hlPattern.startsWith("gemm");
    }

    private static boolean canEmitVectorDispatchWithAliasGuard(IrFunction fn, String hlPattern) {
        List<IrParam> params = fn.params();
        int countIdx = ("emaF32".equals(hlPattern) || "emaF64".equals(hlPattern))
                ? 2 : (params.size() - 1);
        int outIdx = resolveOutputPtrParam(fn);
        return countIdx >= 1 && countIdx < params.size() && outIdx >= 0
                && params.get(countIdx).type() == IrType.I32
                && params.get(outIdx).type() == IrType.PTR;
    }

    private static void emitVectorDispatchWithAliasGuard(CodeBuilder code, ClassDesc owner, IrFunction fn,
                                                         String hlPattern, MethodTypeDesc mtd) {
        if (!canEmitVectorDispatchWithAliasGuard(fn, hlPattern)) {
            emitFunction(owner, code, fn);
            return;
        }
        List<IrParam> params = fn.params();
        int countIdx = ("emaF32".equals(hlPattern) || "emaF64".equals(hlPattern))
                ? 2 : (params.size() - 1);
        int outIdx = resolveOutputPtrParam(fn);

        int[] slots = new int[params.size()];
        int slot = 0;
        for (int i = 0; i < params.size(); i++) {
            slots[i] = slot;
            slot += paramSlotCount(params.get(i));
        }
        int countSlot = slots[countIdx];
        int outSlot = slots[outIdx];
        int byteLenSlot = slot;

        Label scalarFallback = code.newLabel();

        code.iload(countSlot);
        code.ifle(scalarFallback);

        code.iload(countSlot);
        code.i2l();
        code.ldc(0xFFFF_FFFFL);
        code.land();
        int shift = inferElementShift(fn, hlPattern);
        if (shift == 3) {
            code.iconst_3();
        } else if (shift == 1) {
            code.iconst_1();
        } else if (shift == 0) {
            code.iconst_0();
        } else {
            code.iconst_2();
        }
        code.lshl();
        code.lstore(byteLenSlot);

        IrParam outParam = params.get(outIdx);
        for (int i = 0; i < params.size(); i++) {
            if (i == outIdx || i == countIdx) continue;
            IrParam inParam = params.get(i);
            if (inParam.type() != IrType.PTR || outParam.type() != IrType.PTR) continue;
            int inSlot = slots[i];
            Label ok = code.newLabel();

            if (outParam.isHeapArray() && inParam.isHeapArray()) {
                code.aload(outSlot);
                code.aload(inSlot);
                code.if_acmpne(ok);
                code.goto_(scalarFallback);
                code.labelBinding(ok);
                continue;
            }
            if (outParam.isHeapArray() || inParam.isHeapArray()) {
                code.labelBinding(ok);
                continue;
            }

            code.lload(outSlot);
            code.lload(inSlot);
            code.lcmp();
            code.ifeq(isInPlaceSafePattern(hlPattern) ? ok : scalarFallback);

            // Check unsigned distance |in - out| >= byteLen so that pointer arithmetic cannot wrap
            Label inLess = code.newLabel();
            code.lload(inSlot);
            code.lload(outSlot);
            code.invokestatic(CD_LONG, "compareUnsigned",
                    MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_long, ConstantDescs.CD_long));
            code.iflt(inLess);

            code.lload(inSlot);
            code.lload(outSlot);
            code.lsub();
            code.lload(byteLenSlot);
            code.invokestatic(CD_LONG, "compareUnsigned",
                    MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_long, ConstantDescs.CD_long));
            code.ifge(ok);
            code.goto_(scalarFallback);

            code.labelBinding(inLess);
            code.lload(outSlot);
            code.lload(inSlot);
            code.lsub();
            code.lload(byteLenSlot);
            code.invokestatic(CD_LONG, "compareUnsigned",
                    MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_long, ConstantDescs.CD_long));
            code.ifge(ok);
            code.goto_(scalarFallback);

            code.labelBinding(ok);
        }

        emitVecHandleOrThrow(code, owner);
        emitLoadAllArgs(code, fn);
        code.invokevirtual(CD_MH, "invokeExact", mtd);
        emitReturn(code, fn.returnType());

        code.labelBinding(scalarFallback);
        emitFunction(owner, code, fn);
    }

    private static boolean isInPlaceSafePattern(String hlPattern) {
        if (hlPattern == null) {
            return false;
        }
        return hlPattern.startsWith("ema")
                || hlPattern.startsWith("prefixSum")
                || hlPattern.startsWith("scale")
                || hlPattern.startsWith("axpy")
                || hlPattern.startsWith("fma")
                || hlPattern.startsWith("add")
                || hlPattern.startsWith("sub")
                || hlPattern.startsWith("mul")
                || hlPattern.startsWith("min")
                || hlPattern.startsWith("max")
                || hlPattern.startsWith("and")
                || hlPattern.startsWith("or")
                || hlPattern.startsWith("xor");
    }

    private static int inferElementShift(IrFunction fn, String hlPattern) {
        if (hlPattern != null) {
            if (hlPattern.contains("F64") || hlPattern.contains("I64")) return 3;
            if (hlPattern.contains("I16") || hlPattern.contains("U16")) return 1;
            if (hlPattern.contains("I8") || hlPattern.contains("U8")) return 0;
            if (hlPattern.contains("F32") || hlPattern.contains("I32")) return 2;
        }
        int maxBytes = 0;
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Store st) {
                    maxBytes = Math.max(maxBytes, st.type().byteSize);
                } else if (inst instanceof Load ld) {
                    maxBytes = Math.max(maxBytes, ld.type().byteSize);
                }
            }
        }
        if (maxBytes >= 8) return 3;
        if (maxBytes == 2) return 1;
        if (maxBytes == 1) return 0;
        return 2;
    }

    private static int resolveOutputPtrParam(IrFunction fn) {
        List<IrParam> params = fn.params();
        Map<String, Integer> ptrIdx = new HashMap<>();
        for (int i = 0; i < params.size(); i++) {
            if (params.get(i).type() == IrType.PTR) {
                ptrIdx.put(params.get(i).name(), i);
            }
        }
        Map<String, IrOperand> gepBase = new HashMap<>();
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Gep g) {
                    gepBase.put(g.dest(), g.base());
                }
            }
        }
        int found = -1;
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (!(inst instanceof Store st)) continue;
                IrOperand cur = st.addr();
                for (int hops = 0; hops < 16 && cur instanceof LlvmIr.Var v; hops++) {
                    Integer p = ptrIdx.get(v.name());
                    if (p != null) {
                        if (found < 0) found = p;
                        else if (found != p) return -1;
                        break;
                    }
                    cur = gepBase.get(v.name());
                }
            }
        }
        if (found >= 0) return found;
        int fallback = params.size() - 2;
        return (fallback >= 0 && params.get(fallback).type() == IrType.PTR) ? fallback : -1;
    }

    private static void emitFunction(ClassDesc owner, CodeBuilder code, IrFunction fn) {
        if (fn.blocks().isEmpty()) {
            throw new IllegalArgumentException("Function @" + fn.name() + " has no basic blocks");
        }
        Map<String, Integer> slots = new HashMap<>();
        Map<String, String> heapAddrBase = new HashMap<>();
        Set<String> heapBaseVars = new HashSet<>();
        Map<String, String> heapBaseClass = new HashMap<>();
        int nextSlot = 0;

        // Seed heap-array base params before fixed-point classification and slot allocation
        for (IrParam p : fn.params()) {
            int slot = nextSlot;
            slots.put(p.name(), slot);
            nextSlot += paramSlotCount(p);
            if (p.isHeapArray()) {
                heapBaseVars.add(p.name());
                heapBaseClass.put(p.name(), p.heapArrayClassName());
            } else if (p.type().isNarrowInt()) {
                code.iload(slot);
                normalizeNarrow(code, p.type());
                code.istore(slot);
            }
        }

        // Fixed-point propagation of heap-array bases through Gep, IrPhi, and Select.
        // Distinct raw heap-array bases merged by phi/select stay reference locals (heapBaseVars, 1 slot).
        boolean baseChanged = true;
        while (baseChanged) {
            baseChanged = false;
            for (IrBlock b : fn.blocks()) {
                for (IrPhi phi : b.phis()) {
                    if (heapAddrBase.containsKey(phi.dest()) || heapBaseVars.contains(phi.dest()) || phi.type() != IrType.PTR) continue;
                    String common = null;
                    boolean ok = true;
                    boolean sawNull = false;
                    boolean allRawHeapRefs = true;
                    String commonDesc = null;
                    int rawHeapCount = 0;
                    for (IrIncoming inc : phi.incomings()) {
                        if (inc.value() instanceof NullPtr) {
                            sawNull = true;
                            continue;
                        }
                        if (inc.value() instanceof Var v && v.name().equals(phi.dest())) continue;
                        String bn = heapBaseName(inc.value(), heapBaseVars, heapAddrBase);
                        if (bn == null) {
                            // Allow simple single-step self-induction: %p_next = gep %p, ...
                            Gep selfGep = findSingleGepDef(fn, inc.value());
                            if (selfGep != null && selfGep.base() instanceof Var gv && gv.name().equals(phi.dest())) {
                                allRawHeapRefs = false;
                                continue;
                            }
                            ok = false;
                            allRawHeapRefs = false;
                            break;
                        }
                        if (inc.value() instanceof Var v && heapBaseVars.contains(v.name())) {
                            rawHeapCount++;
                            String desc = heapBaseClass.get(v.name());
                            if (desc == null) {
                                allRawHeapRefs = false;
                            } else if (commonDesc == null) {
                                commonDesc = desc;
                            } else if (!commonDesc.equals(desc)) {
                                allRawHeapRefs = false;
                            }
                        } else {
                            allRawHeapRefs = false;
                        }
                        if (common == null) common = bn;
                        else if (!common.equals(bn)) {
                            ok = false;
                        }
                    }
                    if (allRawHeapRefs && rawHeapCount > 0 && commonDesc != null) {
                        heapBaseVars.add(phi.dest());
                        heapBaseClass.put(phi.dest(), commonDesc);
                        baseChanged = true;
                    } else if (ok && !sawNull && common != null) {
                        heapAddrBase.put(phi.dest(), common);
                        baseChanged = true;
                    }
                }
                for (IrInst inst : b.instructions()) {
                    if (inst instanceof Gep g && !heapAddrBase.containsKey(g.dest())) {
                        String baseName = heapBaseName(g.base(), heapBaseVars, heapAddrBase);
                        if (baseName != null) {
                            heapAddrBase.put(g.dest(), baseName);
                            baseChanged = true;
                        }
                    } else if (inst instanceof Select s && !heapAddrBase.containsKey(s.dest()) && !heapBaseVars.contains(s.dest()) && s.type() == IrType.PTR) {
                        String tb = s.trueVal() instanceof NullPtr ? null : heapBaseName(s.trueVal(), heapBaseVars, heapAddrBase);
                        String fb = s.falseVal() instanceof NullPtr ? null : heapBaseName(s.falseVal(), heapBaseVars, heapAddrBase);
                        boolean tNull = s.trueVal() instanceof NullPtr;
                        boolean fNull = s.falseVal() instanceof NullPtr;
                        boolean tRaw = tNull || (s.trueVal() instanceof Var tv && heapBaseVars.contains(tv.name()));
                        boolean fRaw = fNull || (s.falseVal() instanceof Var fv && heapBaseVars.contains(fv.name()));
                        String rawCommonDesc = null;
                        if (tRaw && fRaw && !(tNull && fNull)) {
                            String tDesc = tNull ? null : heapBaseClass.get(((Var) s.trueVal()).name());
                            String fDesc = fNull ? null : heapBaseClass.get(((Var) s.falseVal()).name());
                            rawCommonDesc = tNull ? fDesc : (fNull ? tDesc : (tDesc != null && tDesc.equals(fDesc) ? tDesc : null));
                        }
                        if (rawCommonDesc != null) {
                            heapBaseVars.add(s.dest());
                            heapBaseClass.put(s.dest(), rawCommonDesc);
                            baseChanged = true;
                        } else {
                            if (!tNull && !fNull && tb != null && tb.equals(fb)) {
                                heapAddrBase.put(s.dest(), tb);
                                baseChanged = true;
                            }
                        }
                    }
                }
            }
        }

        Set<String> nullableHeapAddrVars = new HashSet<>();
        for (IrBlock b : fn.blocks()) {
            for (IrPhi phi : b.phis()) {
                if (!heapBaseVars.contains(phi.dest()) && !heapAddrBase.containsKey(phi.dest())
                        && phi.type() == IrType.PTR
                        && isNullableSingleHeapAddrPhi(phi, heapBaseVars, heapAddrBase)) {
                    nullableHeapAddrVars.add(phi.dest());
                }
            }
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Select s && !heapBaseVars.contains(s.dest()) && !heapAddrBase.containsKey(s.dest())
                        && s.type() == IrType.PTR
                        && isNullableSingleHeapAddr(s.trueVal(), s.falseVal(), heapBaseVars, heapAddrBase)) {
                    nullableHeapAddrVars.add(s.dest());
                }
            }
        }

        Map<String, IrBlock> blockMap = new LinkedHashMap<>();
        List<Integer> allocaFreeSlots = new ArrayList<>();
        Map<String, Integer> rawAllocaSlots = new HashMap<>();
        for (IrBlock b : fn.blocks()) {
            blockMap.put(b.label(), b);
            for (IrPhi phi : b.phis()) {
                if (!slots.containsKey(phi.dest())) {
                    slots.put(phi.dest(), nextSlot);
                    nextSlot += heapBaseVars.contains(phi.dest()) ? 1 : phi.type().slotCount();
                }
            }
            for (IrInst inst : b.instructions()) {
                String dest = instDest(inst);
                IrType dt = instType(inst);
                if (dest != null && dt != null && dt != IrType.VOID && !slots.containsKey(dest)) {
                    slots.put(dest, nextSlot);
                    nextSlot += heapBaseVars.contains(dest) ? 1 : dt.slotCount();
                }
                if (inst instanceof Alloca a) {
                    if (a.align() > 16) {
                        int rawSlot = nextSlot;
                        nextSlot += 2;
                        rawAllocaSlots.put(a.dest(), rawSlot);
                        allocaFreeSlots.add(rawSlot);
                    } else {
                        allocaFreeSlots.add(slots.get(a.dest()));
                    }
                }
            }
        }

        // Initialize unpromoted alloca slots to 0L at entry so loop re-entry and early returns are safe
        for (int aSlot : allocaFreeSlots) {
            code.lconst_0();
            code.lstore(aSlot);
        }

        int[] nextSlotRef = {nextSlot};
        Map<String, Label> labels = new HashMap<>();
        for (IrBlock b : fn.blocks()) {
            labels.put(b.label(), code.newLabel());
        }

        List<EdgeSplit> edgeSplits = new ArrayList<>();

        for (IrBlock b : fn.blocks()) {
            code.labelBinding(labels.get(b.label()));
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Load ld && ld.addr() instanceof Var v && nullableHeapAddrVars.contains(v.name())) {
                    throw new UnsupportedOperationException("Cannot load from nullable derived heap pointer " + v.name());
                }
                if (inst instanceof Store st) {
                    if (st.addr() instanceof Var v && nullableHeapAddrVars.contains(v.name())) {
                        throw new UnsupportedOperationException("Cannot store through nullable derived heap pointer " + v.name());
                    }
                    if (st.value() instanceof Var v && (nullableHeapAddrVars.contains(v.name()) || heapBaseVars.contains(v.name()) || heapAddrBase.containsKey(v.name()))) {
                        throw new UnsupportedOperationException("Cannot store heap base or derived heap pointer value " + v.name());
                    }
                }
                if (inst instanceof Gep g && g.base() instanceof Var v && nullableHeapAddrVars.contains(v.name())) {
                    throw new UnsupportedOperationException("Cannot gep nullable derived heap pointer " + v.name());
                }
                if (inst instanceof Cast c && c.value() instanceof Var v && (nullableHeapAddrVars.contains(v.name()) || heapAddrBase.containsKey(v.name()))) {
                    throw new UnsupportedOperationException("Cannot cast derived heap pointer " + v.name());
                }
                if (inst instanceof Freeze f && f.value() instanceof Var v
                        && (heapBaseVars.contains(v.name()) || heapAddrBase.containsKey(v.name()) || nullableHeapAddrVars.contains(v.name()))) {
                    throw new UnsupportedOperationException("Cannot freeze heap array reference or derived pointer " + v.name());
                }
                if (inst instanceof ICmp cmp && cmp.type() == IrType.PTR) {
                    boolean lhsNullable = cmp.lhs() instanceof Var lv && nullableHeapAddrVars.contains(lv.name());
                    boolean rhsNullable = cmp.rhs() instanceof Var rv && nullableHeapAddrVars.contains(rv.name());
                    if (lhsNullable || rhsNullable) {
                        boolean eqOrNe = "eq".equals(cmp.pred()) || "ne".equals(cmp.pred());
                        boolean otherIsNull = (lhsNullable && cmp.rhs() instanceof NullPtr)
                                || (rhsNullable && cmp.lhs() instanceof NullPtr);
                        boolean sameVar = cmp.lhs().equals(cmp.rhs());
                        if (!eqOrNe || (!otherIsNull && !sameVar)) {
                            throw new UnsupportedOperationException("Cannot compare nullable derived heap pointer except eq/ne against null or itself");
                        }
                    }
                }
                if (inst instanceof Call call) {
                    String callee = call.callee();
                    if (callee.startsWith("llvm.memcpy.") || callee.startsWith("llvm.memmove.")) {
                        if (call.args().size() >= 2) {
                            if (call.args().get(0) instanceof Var v && nullableHeapAddrVars.contains(v.name())) {
                                throw new UnsupportedOperationException("Cannot pass nullable derived heap pointer to " + callee + ": " + v.name());
                            }
                            if (call.args().get(1) instanceof Var v && nullableHeapAddrVars.contains(v.name())) {
                                throw new UnsupportedOperationException("Cannot pass nullable derived heap pointer to " + callee + ": " + v.name());
                            }
                        }
                    } else if (callee.startsWith("llvm.memset.")) {
                        if (!call.args().isEmpty() && call.args().get(0) instanceof Var v && nullableHeapAddrVars.contains(v.name())) {
                            throw new UnsupportedOperationException("Cannot pass nullable derived heap pointer to " + callee + ": " + v.name());
                        }
                    }
                }
                emitInst(owner, code, inst, slots, nextSlotRef, heapBaseVars, heapAddrBase, heapBaseClass, rawAllocaSlots, nullableHeapAddrVars, allocaFreeSlots);
            }
            switch (b.terminator()) {
                case Ret ret -> {
                    if (ret.value() instanceof Var v && (nullableHeapAddrVars.contains(v.name()) || heapBaseVars.contains(v.name()) || heapAddrBase.containsKey(v.name()))) {
                        throw new UnsupportedOperationException("Cannot return heap base or derived heap pointer " + v.name());
                    }
                    for (int aSlot : allocaFreeSlots) {
                        emitFreeAllocaSlot(owner, code, aSlot);
                    }
                    if (ret.type() == IrType.VOID || ret.value() == null) {
                        code.return_(TypeKind.VOID);
                    } else {
                        loadOperand(code, ret.value(), slots, heapBaseVars);
                        emitReturn(code, ret.type());
                    }
                }
                case Unreachable ignored -> {
                    for (int aSlot : allocaFreeSlots) {
                        emitFreeAllocaSlot(owner, code, aSlot);
                    }
                    code.new_(CD_ILLEGAL_STATE_EXCEPTION);
                    code.dup();
                    code.loadConstant("Reached LLVM unreachable");
                    code.invokespecial(CD_ILLEGAL_STATE_EXCEPTION, ConstantDescs.INIT_NAME,
                            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String));
                    code.athrow();
                }
                case Br br -> {
                    IrBlock target = requireBlock(blockMap, br.target(), fn.name());
                    emitPhiCopies(owner, code, b.label(), target.phis(), slots, heapBaseVars, heapAddrBase, heapBaseClass, nullableHeapAddrVars);
                    code.goto_(labels.get(br.target()));
                }
                case CondBr cbr -> {
                    IrBlock tBlock = requireBlock(blockMap, cbr.trueTarget(), fn.name());
                    IrBlock fBlock = requireBlock(blockMap, cbr.falseTarget(), fn.name());
                    Label tJump = labels.get(cbr.trueTarget());
                    Label fJump = labels.get(cbr.falseTarget());
                    if (!tBlock.phis().isEmpty()) {
                        Label split = code.newLabel();
                        edgeSplits.add(new EdgeSplit(b.label(), cbr.trueTarget(), split, tBlock.phis()));
                        tJump = split;
                    }
                    if (!fBlock.phis().isEmpty()) {
                        Label split = code.newLabel();
                        edgeSplits.add(new EdgeSplit(b.label(), cbr.falseTarget(), split, fBlock.phis()));
                        fJump = split;
                    }
                    loadOperand(code, cbr.cond(), slots);
                    code.ifne(tJump);
                    code.goto_(fJump);
                }
                case Switch sw -> emitSwitch(code, b.label(), sw, blockMap, labels, edgeSplits, slots, nextSlotRef, fn.name());
            }
        }

        for (EdgeSplit split : edgeSplits) {
            code.labelBinding(split.label());
            emitPhiCopies(owner, code, split.predLabel(), split.phis(), slots, heapBaseVars, heapAddrBase, heapBaseClass, nullableHeapAddrVars);
            code.goto_(labels.get(split.targetLabel()));
        }
    }

    private static Gep findSingleGepDef(IrFunction fn, IrOperand op) {
        if (!(op instanceof Var v)) return null;
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Gep g && g.dest().equals(v.name())) {
                    return g;
                }
            }
        }
        return null;
    }

    private static void emitFreeAllocaSlot(ClassDesc owner, CodeBuilder code, int slot) {
        Label skip = code.newLabel();
        code.lload(slot);
        code.lconst_0();
        code.lcmp();
        code.ifeq(skip);
        code.getstatic(owner, "U", CD_UNSAFE);
        code.lload(slot);
        code.invokevirtual(CD_UNSAFE, "freeMemory", MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_long));
        code.lconst_0();
        code.lstore(slot);
        code.labelBinding(skip);
    }

    private static void emitSwitch(CodeBuilder code, String predLabel, Switch sw,
                                   Map<String, IrBlock> blockMap, Map<String, Label> labels,
                                   List<EdgeSplit> edgeSplits, Map<String, Integer> slots,
                                   int[] nextSlotRef, String fnName) {
        Map<String, Label> localSplits = new HashMap<>();
        Label defaultJump = resolveBranchTarget(predLabel, sw.defaultTarget(), blockMap, labels, localSplits, edgeSplits, code, fnName);
        if (sw.cases().isEmpty()) {
            code.goto_(defaultJump);
            return;
        }
        if (sw.type().isWideInt()) {
            int valSlot = nextSlotRef[0];
            nextSlotRef[0] += 2;
            loadOperand(code, sw.value(), slots);
            code.lstore(valSlot);
            Set<Long> seen = new HashSet<>();
            for (SwitchCase c : sw.cases()) {
                if (!seen.add(c.value())) continue;
                Label targetJump = resolveBranchTarget(predLabel, c.target(), blockMap, labels, localSplits, edgeSplits, code, fnName);
                code.lload(valSlot);
                code.loadConstant(c.value());
                code.lcmp();
                code.ifeq(targetJump);
            }
            code.goto_(defaultJump);
            return;
        }
        TreeMap<Integer, Label> sorted = new TreeMap<>();
        for (SwitchCase c : sw.cases()) {
            int key = sw.type() == IrType.I1
                    ? (int) (c.value() & 1L)
                    : (int) sw.type().narrowSigned(c.value());
            if (!sorted.containsKey(key)) {
                Label targetJump = resolveBranchTarget(predLabel, c.target(), blockMap, labels, localSplits, edgeSplits, code, fnName);
                sorted.put(key, targetJump);
            }
        }
        List<java.lang.classfile.instruction.SwitchCase> switchCases = new ArrayList<>(sorted.size());
        for (Map.Entry<Integer, Label> e : sorted.entrySet()) {
            switchCases.add(java.lang.classfile.instruction.SwitchCase.of(e.getKey(), e.getValue()));
        }
        loadOperand(code, sw.value(), slots);
        code.lookupswitch(defaultJump, switchCases);
    }

    private static Label resolveBranchTarget(String predLabel, String targetLabel,
                                             Map<String, IrBlock> blockMap, Map<String, Label> labels,
                                             Map<String, Label> localSplits, List<EdgeSplit> edgeSplits,
                                             CodeBuilder code, String fnName) {
        IrBlock target = requireBlock(blockMap, targetLabel, fnName);
        if (target.phis().isEmpty()) {
            return labels.get(targetLabel);
        }
        return localSplits.computeIfAbsent(targetLabel, t -> {
            Label split = code.newLabel();
            edgeSplits.add(new EdgeSplit(predLabel, t, split, target.phis()));
            return split;
        });
    }

    private static IrBlock requireBlock(Map<String, IrBlock> blockMap, String target, String fnName) {
        IrBlock block = blockMap.get(target);
        if (block == null) {
            throw new IllegalArgumentException("Missing block target %" + target + " in @" + fnName);
        }
        return block;
    }

    private static void emitPhiCopies(ClassDesc owner, CodeBuilder code, String predLabel, List<IrPhi> phis,
                                      Map<String, Integer> slots, Set<String> heapBaseVars,
                                      Map<String, String> heapAddrBase, Map<String, String> heapBaseClass,
                                      Set<String> nullableHeapAddrVars) {
        if (phis.isEmpty()) return;
        List<IrPhi> matching = new ArrayList<>(phis.size());
        List<IrOperand> values = new ArrayList<>(phis.size());
        for (IrPhi phi : phis) {
            boolean found = false;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(predLabel)) {
                    matching.add(phi);
                    values.add(inc.value());
                    found = true;
                    break;
                }
            }
            if (!found) {
                throw new IllegalStateException("Missing phi incoming for " + phi.dest() + " from predecessor %" + predLabel);
            }
        }
        for (int i = 0; i < values.size(); i++) {
            IrPhi phi = matching.get(i);
            IrOperand val = values.get(i);
            if (heapBaseVars.contains(phi.dest())) {
                loadRefOperand(code, val, slots, heapBaseVars);
            } else if (heapAddrBase.containsKey(phi.dest())) {
                emitPointerOffsetOrLoad(owner, code, val, slots, heapBaseVars, heapAddrBase, heapBaseClass);
            } else {
                if (val instanceof Var v && (heapBaseVars.contains(v.name()) || heapAddrBase.containsKey(v.name()) || nullableHeapAddrVars.contains(v.name()))
                        && !isNullableSingleHeapAddrPhi(phi, heapBaseVars, heapAddrBase)) {
                    throw new UnsupportedOperationException("Cannot merge heap array reference or derived pointer " + v.name() + " into unbacked phi " + phi.dest());
                }
                loadOperand(code, val, slots, heapBaseVars);
            }
        }
        for (int i = matching.size() - 1; i >= 0; i--) {
            IrPhi phi = matching.get(i);
            emitStoreLocal(code, phi.type(), slots.get(phi.dest()), heapBaseVars.contains(phi.dest()));
        }
    }

    private static void emitPointerOffsetOrLoad(ClassDesc owner, CodeBuilder code, IrOperand op,
                                                Map<String, Integer> slots, Set<String> heapBaseVars,
                                                Map<String, String> heapAddrBase, Map<String, String> heapBaseClass) {
        if (op instanceof Var v && heapBaseVars.contains(v.name())) {
            emitArrayBaseOffset(code, owner, ClassDesc.ofDescriptor(heapBaseClass.getOrDefault(v.name(), "[I")));
            return;
        }
        loadOperand(code, op, slots, heapBaseVars);
    }

    private static void emitBaseAndOffset(ClassDesc owner, CodeBuilder code, IrOperand op,
                                          Map<String, Integer> slots, Set<String> heapBaseVars,
                                          Map<String, String> heapAddrBase, Map<String, String> heapBaseClass) {
        String baseName = heapBaseName(op, heapBaseVars, heapAddrBase);
        if (baseName != null) {
            code.aload(slots.get(baseName));
            if (isHeapAddr(op, heapAddrBase)) {
                loadOperand(code, op, slots, heapBaseVars);
            } else {
                emitArrayBaseOffset(code, owner, ClassDesc.ofDescriptor(heapBaseClass.getOrDefault(baseName, "[I")));
            }
        } else {
            code.aconst_null();
            loadOperand(code, op, slots, heapBaseVars);
        }
    }

    private static String heapBaseName(IrOperand op, Set<String> heapBaseVars, Map<String, String> heapAddrBase) {
        if (!(op instanceof Var v)) return null;
        if (heapBaseVars.contains(v.name())) return v.name();
        return heapAddrBase.get(v.name());
    }

    private static boolean isNullableSingleHeapAddrPhi(IrPhi phi,
                                                       Set<String> heapBaseVars,
                                                       Map<String, String> heapAddrBase) {
        boolean sawNull = false;
        String commonBase = null;
        for (IrIncoming inc : phi.incomings()) {
            IrOperand op = inc.value();
            if (op instanceof NullPtr) {
                sawNull = true;
                continue;
            }
            if (op instanceof Var v && v.name().equals(phi.dest())) {
                continue;
            }
            if (!(op instanceof Var v) || heapBaseVars.contains(v.name())) {
                return false;
            }
            String base = heapAddrBase.get(v.name());
            if (base == null) {
                return false;
            }
            if (commonBase == null) {
                commonBase = base;
            } else if (!commonBase.equals(base)) {
                return false;
            }
        }
        return sawNull && commonBase != null;
    }

    private static boolean isNullableSingleHeapAddr(IrOperand op1,
                                                    IrOperand op2,
                                                    Set<String> heapBaseVars,
                                                    Map<String, String> heapAddrBase) {
        boolean sawNull = false;
        String commonBase = null;
        for (IrOperand op : new IrOperand[]{op1, op2}) {
            if (op instanceof NullPtr) {
                sawNull = true;
                continue;
            }
            if (!(op instanceof Var v) || heapBaseVars.contains(v.name())) {
                return false;
            }
            String base = heapAddrBase.get(v.name());
            if (base == null) {
                return false;
            }
            if (commonBase == null) {
                commonBase = base;
            } else if (!commonBase.equals(base)) {
                return false;
            }
        }
        return sawNull && commonBase != null;
    }

    private static boolean isHeapAddr(IrOperand op, Map<String, String> heapAddrBase) {
        return op instanceof Var v && heapAddrBase.containsKey(v.name());
    }

    private static void emitInst(ClassDesc owner, CodeBuilder code, IrInst inst,
                                 Map<String, Integer> slots, int[] nextSlotRef,
                                 Set<String> heapBaseVars, Map<String, String> heapAddrBase) {
        emitInst(owner, code, inst, slots, nextSlotRef, heapBaseVars, heapAddrBase, Map.of());
    }

    private static void emitInst(ClassDesc owner, CodeBuilder code, IrInst inst,
                                 Map<String, Integer> slots, int[] nextSlotRef,
                                 Set<String> heapBaseVars, Map<String, String> heapAddrBase,
                                 Map<String, String> heapBaseClass) {
        emitInst(owner, code, inst, slots, nextSlotRef, heapBaseVars, heapAddrBase, heapBaseClass, Map.of());
    }

    private static void emitInst(ClassDesc owner, CodeBuilder code, IrInst inst,
                                 Map<String, Integer> slots, int[] nextSlotRef,
                                 Set<String> heapBaseVars, Map<String, String> heapAddrBase,
                                 Map<String, String> heapBaseClass, Map<String, Integer> rawAllocaSlots) {
        emitInst(owner, code, inst, slots, nextSlotRef, heapBaseVars, heapAddrBase, heapBaseClass, rawAllocaSlots, Set.of());
    }

    private static void emitInst(ClassDesc owner, CodeBuilder code, IrInst inst,
                                 Map<String, Integer> slots, int[] nextSlotRef,
                                 Set<String> heapBaseVars, Map<String, String> heapAddrBase,
                                 Map<String, String> heapBaseClass, Map<String, Integer> rawAllocaSlots,
                                 Set<String> nullableHeapAddrVars) {
        emitInst(owner, code, inst, slots, nextSlotRef, heapBaseVars, heapAddrBase, heapBaseClass, rawAllocaSlots, nullableHeapAddrVars, List.of());
    }

    private static void emitInst(ClassDesc owner, CodeBuilder code, IrInst inst,
                                 Map<String, Integer> slots, int[] nextSlotRef,
                                 Set<String> heapBaseVars, Map<String, String> heapAddrBase,
                                 Map<String, String> heapBaseClass, Map<String, Integer> rawAllocaSlots,
                                 Set<String> nullableHeapAddrVars, List<Integer> allocaFreeSlots) {
        switch (inst) {
            case BinOp b -> {
                loadOperand(code, b.lhs(), slots);
                loadOperand(code, b.rhs(), slots);
                emitBinOp(code, b.op(), b.type());
                emitStoreLocal(code, b.type(), slots.get(b.dest()));
            }
            case FNeg fn -> {
                loadOperand(code, fn.operand(), slots);
                if (fn.type() == IrType.F64) code.dneg();
                else code.fneg();
                emitStoreLocal(code, fn.type(), slots.get(fn.dest()));
            }
            case ICmp cmp -> {
                emitICmp(owner, code, cmp, slots, nextSlotRef, heapBaseVars, heapAddrBase, heapBaseClass);
                emitStoreLocal(code, IrType.I1, slots.get(cmp.dest()));
            }
            case FCmp cmp -> {
                emitFCmp(code, cmp, slots);
                emitStoreLocal(code, IrType.I1, slots.get(cmp.dest()));
            }
            case Cast c -> {
                if (c.value() instanceof Var cv && (heapBaseVars.contains(cv.name()) || heapAddrBase.containsKey(cv.name()))) {
                    throw new UnsupportedOperationException("Unsupported cast on heap array reference or derived pointer " + cv.name() + ": " + c.op());
                }
                loadOperand(code, c.value(), slots, heapBaseVars);
                emitCast(code, c.op(), c.srcType(), c.dstType());
                emitStoreLocal(code, c.dstType(), slots.get(c.dest()));
            }
            case Select s -> {
                Label isTrue = code.newLabel();
                Label done = code.newLabel();
                boolean isHeapRefSelect = heapBaseVars.contains(s.dest());
                boolean isHeapPtrSelect = heapAddrBase.containsKey(s.dest());
                if (!isHeapRefSelect && !isHeapPtrSelect
                        && ((s.trueVal() instanceof Var tv && (heapBaseVars.contains(tv.name()) || heapAddrBase.containsKey(tv.name()) || nullableHeapAddrVars.contains(tv.name())))
                        || (s.falseVal() instanceof Var fv && (heapBaseVars.contains(fv.name()) || heapAddrBase.containsKey(fv.name()) || nullableHeapAddrVars.contains(fv.name()))))
                        && !isNullableSingleHeapAddr(s.trueVal(), s.falseVal(), heapBaseVars, heapAddrBase)) {
                    throw new UnsupportedOperationException("Cannot select incompatible heap array references or derived pointers in " + s.dest());
                }
                loadOperand(code, s.cond(), slots, heapBaseVars);
                code.ifne(isTrue);
                if (isHeapRefSelect) {
                    loadRefOperand(code, s.falseVal(), slots, heapBaseVars);
                } else if (isHeapPtrSelect) {
                    emitPointerOffsetOrLoad(owner, code, s.falseVal(), slots, heapBaseVars, heapAddrBase, heapBaseClass);
                } else {
                    loadOperand(code, s.falseVal(), slots, heapBaseVars);
                }
                code.goto_(done);
                code.labelBinding(isTrue);
                if (isHeapRefSelect) {
                    loadRefOperand(code, s.trueVal(), slots, heapBaseVars);
                } else if (isHeapPtrSelect) {
                    emitPointerOffsetOrLoad(owner, code, s.trueVal(), slots, heapBaseVars, heapAddrBase, heapBaseClass);
                } else {
                    loadOperand(code, s.trueVal(), slots, heapBaseVars);
                }
                code.labelBinding(done);
                emitStoreLocal(code, s.type(), slots.get(s.dest()), isHeapRefSelect);
            }
            case Freeze f -> {
                loadOperand(code, f.value(), slots);
                emitStoreLocal(code, f.type(), slots.get(f.dest()));
            }
            case Gep g -> {
                String baseName = heapBaseName(g.base(), heapBaseVars, heapAddrBase);
                if (baseName != null) {
                    if (isHeapAddr(g.base(), heapAddrBase)) {
                        loadOperand(code, g.base(), slots);
                    } else {
                        emitArrayBaseOffset(code, owner, ClassDesc.ofDescriptor(heapBaseClass.getOrDefault(baseName, "[I")));
                    }
                    int stride = g.strideBytes();
                    if (stride != 0) {
                        loadOperand(code, g.index(), slots);
                        IrType idxType = g.index().type();
                        if (idxType == IrType.I1) {
                            signExtendNarrow(code, IrType.I1);
                            code.i2l();
                        } else if (!idxType.isWideInt()) {
                            if (idxType == IrType.I8 || idxType == IrType.I16) {
                                signExtendNarrow(code, idxType);
                            }
                            code.i2l();
                        }
                        if (stride == 1) {
                            code.ladd();
                        } else if (stride > 0 && (stride & (stride - 1)) == 0) {
                            code.loadConstant(Integer.numberOfTrailingZeros(stride));
                            code.lshl();
                            code.ladd();
                        } else {
                            code.loadConstant((long) stride);
                            code.lmul();
                            code.ladd();
                        }
                    }
                    emitStoreLocal(code, IrType.PTR, slots.get(g.dest()));
                } else {
                    loadOperand(code, g.base(), slots);
                    int stride = g.strideBytes();
                    if (stride != 0) {
                        loadOperand(code, g.index(), slots);
                        IrType idxType = g.index().type();
                        if (idxType == IrType.I1) {
                            signExtendNarrow(code, IrType.I1);
                            code.i2l();
                        } else if (!idxType.isWideInt()) {
                            if (idxType == IrType.I8 || idxType == IrType.I16) {
                                signExtendNarrow(code, idxType);
                            }
                            code.i2l();
                        }
                        if (stride == 1) {
                            code.ladd();
                        } else if (stride > 0 && (stride & (stride - 1)) == 0) {
                            code.loadConstant(Integer.numberOfTrailingZeros(stride));
                            code.lshl();
                            code.ladd();
                        } else {
                            code.loadConstant((long) stride);
                            code.lmul();
                            code.ladd();
                        }
                    }
                    emitStoreLocal(code, IrType.PTR, slots.get(g.dest()));
                }
            }
            case Load ld -> emitLoad(owner, code, ld, slots, heapBaseVars, heapAddrBase, heapBaseClass);
            case Store st -> emitStore(owner, code, st, slots, heapBaseVars, heapAddrBase, heapBaseClass);
            case Call call -> emitCall(owner, code, call, slots, nextSlotRef, heapBaseVars, heapAddrBase, heapBaseClass, allocaFreeSlots);
            case Alloca a -> {
                int aSlot = slots.get(a.dest());
                Integer rawSlot = rawAllocaSlots.get(a.dest());
                if (rawSlot != null) {
                    long align = a.align();
                    long mask = align - 1L;
                    long allocBytes = (long) a.byteSize() + mask;
                    emitFreeAllocaSlot(owner, code, rawSlot);
                    code.getstatic(owner, "U", CD_UNSAFE);
                    code.loadConstant(allocBytes);
                    code.invokevirtual(CD_UNSAFE, "allocateMemory", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long));
                    code.dup2();
                    code.lstore(rawSlot);
                    code.loadConstant(mask);
                    code.ladd();
                    code.loadConstant(~mask);
                    code.land();
                    emitStoreLocal(code, IrType.PTR, aSlot);
                } else {
                    emitFreeAllocaSlot(owner, code, aSlot);
                    code.getstatic(owner, "U", CD_UNSAFE);
                    code.loadConstant((long) a.byteSize());
                    code.invokevirtual(CD_UNSAFE, "allocateMemory", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long));
                    emitStoreLocal(code, IrType.PTR, aSlot);
                }
            }
        }
    }

    private static void emitLoad(ClassDesc owner, CodeBuilder code, Load ld, Map<String, Integer> slots,
                                 Set<String> heapBaseVars, Map<String, String> heapAddrBase,
                                 Map<String, String> heapBaseClass) {
        code.getstatic(owner, "U", CD_UNSAFE);
        emitBaseAndOffset(owner, code, ld.addr(), slots, heapBaseVars, heapAddrBase, heapBaseClass);
        if (ld.isPlain()) {
            switch (ld.type()) {
                case I1 -> {
                    code.invokevirtual(CD_UNSAFE, "getByte", MethodTypeDesc.of(ConstantDescs.CD_byte, CD_OBJECT, ConstantDescs.CD_long));
                    code.iconst_1();
                    code.iand();
                }
                case I8 -> code.invokevirtual(CD_UNSAFE, "getByte", MethodTypeDesc.of(ConstantDescs.CD_byte, CD_OBJECT, ConstantDescs.CD_long));
                case I16 -> code.invokevirtual(CD_UNSAFE, "getShortUnaligned", MethodTypeDesc.of(ConstantDescs.CD_short, CD_OBJECT, ConstantDescs.CD_long));
                case I32 -> code.invokevirtual(CD_UNSAFE, "getIntUnaligned", MethodTypeDesc.of(ConstantDescs.CD_int, CD_OBJECT, ConstantDescs.CD_long));
                case I64, PTR -> code.invokevirtual(CD_UNSAFE, "getLongUnaligned", MethodTypeDesc.of(ConstantDescs.CD_long, CD_OBJECT, ConstantDescs.CD_long));
                case F32 -> {
                    code.invokevirtual(CD_UNSAFE, "getIntUnaligned", MethodTypeDesc.of(ConstantDescs.CD_int, CD_OBJECT, ConstantDescs.CD_long));
                    code.invokestatic(CD_FLOAT, "intBitsToFloat", MethodTypeDesc.of(ConstantDescs.CD_float, ConstantDescs.CD_int));
                }
                case F64 -> {
                    code.invokevirtual(CD_UNSAFE, "getLongUnaligned", MethodTypeDesc.of(ConstantDescs.CD_long, CD_OBJECT, ConstantDescs.CD_long));
                    code.invokestatic(CD_DOUBLE, "longBitsToDouble", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_long));
                }
                default -> throw new IllegalArgumentException("Unsupported load type: " + ld.type());
            }
        } else {
            String suffix = loadAccessSuffix(ld);
            switch (ld.type()) {
                case I1 -> {
                    code.invokevirtual(CD_UNSAFE, "getByte" + suffix, MethodTypeDesc.of(ConstantDescs.CD_byte, CD_OBJECT, ConstantDescs.CD_long));
                    code.iconst_1();
                    code.iand();
                }
                case I8 -> code.invokevirtual(CD_UNSAFE, "getByte" + suffix, MethodTypeDesc.of(ConstantDescs.CD_byte, CD_OBJECT, ConstantDescs.CD_long));
                case I16 -> code.invokevirtual(CD_UNSAFE, "getShort" + suffix, MethodTypeDesc.of(ConstantDescs.CD_short, CD_OBJECT, ConstantDescs.CD_long));
                case I32 -> code.invokevirtual(CD_UNSAFE, "getInt" + suffix, MethodTypeDesc.of(ConstantDescs.CD_int, CD_OBJECT, ConstantDescs.CD_long));
                case I64, PTR -> code.invokevirtual(CD_UNSAFE, "getLong" + suffix, MethodTypeDesc.of(ConstantDescs.CD_long, CD_OBJECT, ConstantDescs.CD_long));
                case F32 -> code.invokevirtual(CD_UNSAFE, "getFloat" + suffix, MethodTypeDesc.of(ConstantDescs.CD_float, CD_OBJECT, ConstantDescs.CD_long));
                case F64 -> code.invokevirtual(CD_UNSAFE, "getDouble" + suffix, MethodTypeDesc.of(ConstantDescs.CD_double, CD_OBJECT, ConstantDescs.CD_long));
                default -> throw new IllegalArgumentException("Unsupported load type: " + ld.type());
            }
        }
        emitStoreLocal(code, ld.type(), slots.get(ld.dest()));
    }

    private static void emitStore(ClassDesc owner, CodeBuilder code, Store st, Map<String, Integer> slots,
                                  Set<String> heapBaseVars, Map<String, String> heapAddrBase,
                                  Map<String, String> heapBaseClass) {
        code.getstatic(owner, "U", CD_UNSAFE);
        emitBaseAndOffset(owner, code, st.addr(), slots, heapBaseVars, heapAddrBase, heapBaseClass);
        loadOperand(code, st.value(), slots, heapBaseVars);
        if (st.isPlain()) {
            switch (st.type()) {
                case I1, I8 -> code.invokevirtual(CD_UNSAFE, "putByte", MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long, ConstantDescs.CD_byte));
                case I16 -> code.invokevirtual(CD_UNSAFE, "putShortUnaligned", MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long, ConstantDescs.CD_short));
                case I32 -> code.invokevirtual(CD_UNSAFE, "putIntUnaligned", MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long, ConstantDescs.CD_int));
                case I64, PTR -> code.invokevirtual(CD_UNSAFE, "putLongUnaligned", MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long, ConstantDescs.CD_long));
                case F32 -> {
                    code.invokestatic(CD_FLOAT, "floatToRawIntBits", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_float));
                    code.invokevirtual(CD_UNSAFE, "putIntUnaligned", MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long, ConstantDescs.CD_int));
                }
                case F64 -> {
                    code.invokestatic(CD_DOUBLE, "doubleToRawLongBits", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_double));
                    code.invokevirtual(CD_UNSAFE, "putLongUnaligned", MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long, ConstantDescs.CD_long));
                }
                default -> throw new IllegalArgumentException("Unsupported store type: " + st.type());
            }
        } else {
            String suffix = storeAccessSuffix(st);
            switch (st.type()) {
                case I1, I8 -> code.invokevirtual(CD_UNSAFE, "putByte" + suffix, MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long, ConstantDescs.CD_byte));
                case I16 -> code.invokevirtual(CD_UNSAFE, "putShort" + suffix, MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long, ConstantDescs.CD_short));
                case I32 -> code.invokevirtual(CD_UNSAFE, "putInt" + suffix, MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long, ConstantDescs.CD_int));
                case I64, PTR -> code.invokevirtual(CD_UNSAFE, "putLong" + suffix, MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long, ConstantDescs.CD_long));
                case F32 -> code.invokevirtual(CD_UNSAFE, "putFloat" + suffix, MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long, ConstantDescs.CD_float));
                case F64 -> code.invokevirtual(CD_UNSAFE, "putDouble" + suffix, MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long, ConstantDescs.CD_double));
                default -> throw new IllegalArgumentException("Unsupported store type: " + st.type());
            }
        }
    }

    private static String loadAccessSuffix(Load ld) {
        if (ld.isVolatile()) return "Volatile";
        return switch (ld.ordering()) {
            case ACQUIRE -> "Acquire";
            case MONOTONIC, UNORDERED -> "Opaque";
            default -> "Volatile";
        };
    }

    private static String storeAccessSuffix(Store st) {
        if (st.isVolatile()) return "Volatile";
        return switch (st.ordering()) {
            case RELEASE -> "Release";
            case MONOTONIC, UNORDERED -> "Opaque";
            default -> "Volatile";
        };
    }

    private static void emitBinOp(CodeBuilder code, String op, IrType type) {
        if (type.isWideInt()) {
            switch (op) {
                case "add" -> code.ladd();
                case "sub" -> code.lsub();
                case "mul" -> code.lmul();
                case "sdiv" -> code.ldiv();
                case "srem" -> code.lrem();
                case "udiv" -> code.invokestatic(CD_LONG, "divideUnsigned", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long, ConstantDescs.CD_long));
                case "urem" -> code.invokestatic(CD_LONG, "remainderUnsigned", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long, ConstantDescs.CD_long));
                case "and" -> code.land();
                case "or" -> code.lor();
                case "xor" -> code.lxor();
                case "shl" -> {
                    code.l2i();
                    code.lshl();
                }
                case "lshr" -> {
                    code.l2i();
                    code.lushr();
                }
                case "ashr" -> {
                    code.l2i();
                    code.lshr();
                }
                default -> throw new IllegalArgumentException("Unsupported i64 binop: " + op);
            }
        } else if (type.isIntLike) {
            boolean narrow = type.isNarrowInt();
            switch (op) {
                case "add" -> {
                    code.iadd();
                    if (narrow) normalizeNarrow(code, type);
                }
                case "sub" -> {
                    code.isub();
                    if (narrow) normalizeNarrow(code, type);
                }
                case "mul" -> {
                    code.imul();
                    if (narrow) normalizeNarrow(code, type);
                }
                case "sdiv" -> {
                    if (type == IrType.I1) {
                        code.swap();
                        signExtendNarrow(code, IrType.I1);
                        code.swap();
                        signExtendNarrow(code, IrType.I1);
                    }
                    code.idiv();
                    if (narrow) normalizeNarrow(code, type);
                }
                case "srem" -> {
                    if (type == IrType.I1) {
                        code.swap();
                        signExtendNarrow(code, IrType.I1);
                        code.swap();
                        signExtendNarrow(code, IrType.I1);
                    }
                    code.irem();
                    if (narrow) normalizeNarrow(code, type);
                }
                case "udiv" -> {
                    if (narrow) {
                        code.swap();
                        maskUnsigned(code, type);
                        code.swap();
                        maskUnsigned(code, type);
                    }
                    code.invokestatic(CD_INTEGER, "divideUnsigned", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int, ConstantDescs.CD_int));
                    if (narrow) normalizeNarrow(code, type);
                }
                case "urem" -> {
                    if (narrow) {
                        code.swap();
                        maskUnsigned(code, type);
                        code.swap();
                        maskUnsigned(code, type);
                    }
                    code.invokestatic(CD_INTEGER, "remainderUnsigned", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int, ConstantDescs.CD_int));
                    if (narrow) normalizeNarrow(code, type);
                }
                case "and" -> code.iand();
                case "or" -> code.ior();
                case "xor" -> code.ixor();
                case "shl" -> {
                    code.ishl();
                    if (narrow) normalizeNarrow(code, type);
                }
                case "lshr" -> {
                    if (narrow) {
                        code.swap();
                        maskUnsigned(code, type);
                        code.swap();
                    }
                    code.iushr();
                    if (narrow) normalizeNarrow(code, type);
                }
                case "ashr" -> {
                    if (type == IrType.I1) {
                        code.swap();
                        signExtendNarrow(code, IrType.I1);
                        code.swap();
                    }
                    code.ishr();
                    if (narrow) normalizeNarrow(code, type);
                }
                default -> throw new IllegalArgumentException("Unsupported int binop: " + op);
            }
        } else if (type == IrType.F32) {
            switch (op) {
                case "fadd" -> code.fadd();
                case "fsub" -> code.fsub();
                case "fmul" -> code.fmul();
                case "fdiv" -> code.fdiv();
                case "frem" -> code.frem();
                default -> throw new IllegalArgumentException("Unsupported f32 binop: " + op);
            }
        } else if (type == IrType.F64) {
            switch (op) {
                case "fadd" -> code.dadd();
                case "fsub" -> code.dsub();
                case "fmul" -> code.dmul();
                case "fdiv" -> code.ddiv();
                case "frem" -> code.drem();
                default -> throw new IllegalArgumentException("Unsupported f64 binop: " + op);
            }
        }
    }

    private static void loadRefOperand(CodeBuilder code, IrOperand op, Map<String, Integer> slots, Set<String> heapBaseVars) {
        if (op instanceof NullPtr) {
            code.aconst_null();
            return;
        }
        if (op instanceof Var v && heapBaseVars.contains(v.name())) {
            code.aload(slots.get(v.name()));
            return;
        }
        throw new UnsupportedOperationException("Expected heap array reference or null, got: " + op);
    }

    private static void emitICmp(ClassDesc owner, CodeBuilder code, ICmp cmp,
                                 Map<String, Integer> slots, int[] nextSlotRef,
                                 Set<String> heapBaseVars, Map<String, String> heapAddrBase,
                                 Map<String, String> heapBaseClass) {
        boolean lhsRef = cmp.lhs() instanceof Var lv && heapBaseVars.contains(lv.name());
        boolean rhsRef = cmp.rhs() instanceof Var rv && heapBaseVars.contains(rv.name());
        boolean lhsDerived = isHeapAddr(cmp.lhs(), heapAddrBase);
        boolean rhsDerived = isHeapAddr(cmp.rhs(), heapAddrBase);
        if (cmp.type() == IrType.PTR && (lhsRef || rhsRef || lhsDerived || rhsDerived)) {
            if (!"eq".equals(cmp.pred()) && !"ne".equals(cmp.pred())) {
                throw new UnsupportedOperationException("Unsupported heap reference icmp pred: " + cmp.pred());
            }
            boolean needBaseOff = lhsDerived || rhsDerived
                    || (lhsRef && !rhsRef && !(cmp.rhs() instanceof NullPtr))
                    || (rhsRef && !lhsRef && !(cmp.lhs() instanceof NullPtr));
            if (needBaseOff) {
                int b1 = nextSlotRef[0]++;
                int o1 = nextSlotRef[0];
                nextSlotRef[0] += 2;
                int b2 = nextSlotRef[0]++;
                int o2 = nextSlotRef[0];
                nextSlotRef[0] += 2;
                emitBaseAndOffset(owner, code, cmp.lhs(), slots, heapBaseVars, heapAddrBase, heapBaseClass);
                code.lstore(o1);
                code.astore(b1);
                emitBaseAndOffset(owner, code, cmp.rhs(), slots, heapBaseVars, heapAddrBase, heapBaseClass);
                code.lstore(o2);
                code.astore(b2);
                Label isEq = code.newLabel();
                Label notEq = code.newLabel();
                Label done = code.newLabel();
                code.aload(b1);
                code.aload(b2);
                code.if_acmpne(notEq);
                code.lload(o1);
                code.lload(o2);
                code.lcmp();
                code.ifeq(isEq);
                code.labelBinding(notEq);
                if ("eq".equals(cmp.pred())) code.iconst_0();
                else code.iconst_1();
                code.goto_(done);
                code.labelBinding(isEq);
                if ("eq".equals(cmp.pred())) code.iconst_1();
                else code.iconst_0();
                code.labelBinding(done);
                return;
            }
            Label isTrue = code.newLabel();
            Label done = code.newLabel();
            loadRefOperand(code, cmp.lhs(), slots, heapBaseVars);
            loadRefOperand(code, cmp.rhs(), slots, heapBaseVars);
            if ("eq".equals(cmp.pred())) {
                code.if_acmpeq(isTrue);
            } else {
                code.if_acmpne(isTrue);
            }
            code.iconst_0();
            code.goto_(done);
            code.labelBinding(isTrue);
            code.iconst_1();
            code.labelBinding(done);
            return;
        }
        Label isTrue = code.newLabel();
        Label done = code.newLabel();
        loadOperand(code, cmp.lhs(), slots, heapBaseVars);
        loadOperand(code, cmp.rhs(), slots, heapBaseVars);
        boolean isLong = cmp.type().isWideInt();
        boolean narrowUnsigned = !isLong && cmp.type().isNarrowInt();
        boolean signedI1 = cmp.type() == IrType.I1;
        switch (cmp.pred()) {
            case "eq" -> {
                if (isLong) { code.lcmp(); code.ifeq(isTrue); }
                else code.if_icmpeq(isTrue);
            }
            case "ne" -> {
                if (isLong) { code.lcmp(); code.ifne(isTrue); }
                else code.if_icmpne(isTrue);
            }
            case "slt" -> {
                if (isLong) { code.lcmp(); code.iflt(isTrue); }
                else {
                    if (signedI1) signExtendPairI1(code);
                    code.if_icmplt(isTrue);
                }
            }
            case "sle" -> {
                if (isLong) { code.lcmp(); code.ifle(isTrue); }
                else {
                    if (signedI1) signExtendPairI1(code);
                    code.if_icmple(isTrue);
                }
            }
            case "sgt" -> {
                if (isLong) { code.lcmp(); code.ifgt(isTrue); }
                else {
                    if (signedI1) signExtendPairI1(code);
                    code.if_icmpgt(isTrue);
                }
            }
            case "sge" -> {
                if (isLong) { code.lcmp(); code.ifge(isTrue); }
                else {
                    if (signedI1) signExtendPairI1(code);
                    code.if_icmpge(isTrue);
                }
            }
            case "ult" -> {
                if (narrowUnsigned) maskPairUnsigned(code, cmp.type());
                emitUnsignedCompare(code, isLong);
                code.iflt(isTrue);
            }
            case "ule" -> {
                if (narrowUnsigned) maskPairUnsigned(code, cmp.type());
                emitUnsignedCompare(code, isLong);
                code.ifle(isTrue);
            }
            case "ugt" -> {
                if (narrowUnsigned) maskPairUnsigned(code, cmp.type());
                emitUnsignedCompare(code, isLong);
                code.ifgt(isTrue);
            }
            case "uge" -> {
                if (narrowUnsigned) maskPairUnsigned(code, cmp.type());
                emitUnsignedCompare(code, isLong);
                code.ifge(isTrue);
            }
            default -> throw new IllegalArgumentException("Unsupported icmp pred: " + cmp.pred());
        }
        code.iconst_0();
        code.goto_(done);
        code.labelBinding(isTrue);
        code.iconst_1();
        code.labelBinding(done);
    }

    private static void signExtendPairI1(CodeBuilder code) {
        code.swap();
        signExtendNarrow(code, IrType.I1);
        code.swap();
        signExtendNarrow(code, IrType.I1);
    }

    private static void maskPairUnsigned(CodeBuilder code, IrType type) {
        code.swap();
        maskUnsigned(code, type);
        code.swap();
        maskUnsigned(code, type);
    }

    private static void emitUnsignedCompare(CodeBuilder code, boolean isLong) {
        if (isLong) {
            code.invokestatic(CD_LONG, "compareUnsigned", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_long, ConstantDescs.CD_long));
        } else {
            code.invokestatic(CD_INTEGER, "compareUnsigned", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int, ConstantDescs.CD_int));
        }
    }

    private static void normalizeNarrow(CodeBuilder code, IrType type) {
        switch (type) {
            case I1 -> {
                code.iconst_1();
                code.iand();
            }
            case I8 -> code.i2b();
            case I16 -> code.i2s();
            default -> {
            }
        }
    }

    private static void signExtendNarrow(CodeBuilder code, IrType type) {
        switch (type) {
            case I1 -> {
                code.iconst_1();
                code.iand();
                code.ineg();
            }
            case I8 -> code.i2b();
            case I16 -> code.i2s();
            default -> {
            }
        }
    }

    private static void maskUnsigned(CodeBuilder code, IrType type) {
        switch (type) {
            case I1 -> {
                code.iconst_1();
                code.iand();
            }
            case I8 -> {
                code.loadConstant(0xFF);
                code.iand();
            }
            case I16 -> {
                code.loadConstant(0xFFFF);
                code.iand();
            }
            default -> {
            }
        }
    }

    private static void emitFCmp(CodeBuilder code, FCmp cmp, Map<String, Integer> slots) {
        if (cmp.pred().equals("true")) {
            code.iconst_1();
            return;
        }
        if (cmp.pred().equals("false")) {
            code.iconst_0();
            return;
        }
        Label isTrue = code.newLabel();
        Label isFalse = code.newLabel();
        Label done = code.newLabel();
        boolean isDouble = cmp.type() == IrType.F64;
        switch (cmp.pred()) {
            case "ord" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.lhs(), slots);
                if (isDouble) code.dcmpl(); else code.fcmpl();
                code.ifne(isFalse);
                loadOperand(code, cmp.rhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpl(); else code.fcmpl();
                code.ifeq(isTrue);
            }
            case "uno" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.lhs(), slots);
                if (isDouble) code.dcmpl(); else code.fcmpl();
                code.ifne(isTrue);
                loadOperand(code, cmp.rhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpl(); else code.fcmpl();
                code.ifne(isTrue);
            }
            case "oeq" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpl(); else code.fcmpl();
                code.ifeq(isTrue);
            }
            case "ueq" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpl(); else code.fcmpl();
                code.ifgt(isFalse);
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpg(); else code.fcmpg();
                code.ifge(isTrue);
            }
            case "one" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpl(); else code.fcmpl();
                code.ifgt(isTrue);
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpg(); else code.fcmpg();
                code.iflt(isTrue);
            }
            case "une" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpl(); else code.fcmpl();
                code.ifne(isTrue);
            }
            case "olt" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpg(); else code.fcmpg();
                code.iflt(isTrue);
            }
            case "ole" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpg(); else code.fcmpg();
                code.ifle(isTrue);
            }
            case "ogt" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpl(); else code.fcmpl();
                code.ifgt(isTrue);
            }
            case "oge" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpl(); else code.fcmpl();
                code.ifge(isTrue);
            }
            case "ult" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpl(); else code.fcmpl();
                code.iflt(isTrue);
            }
            case "ule" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpl(); else code.fcmpl();
                code.ifle(isTrue);
            }
            case "ugt" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpg(); else code.fcmpg();
                code.ifgt(isTrue);
            }
            case "uge" -> {
                loadOperand(code, cmp.lhs(), slots);
                loadOperand(code, cmp.rhs(), slots);
                if (isDouble) code.dcmpg(); else code.fcmpg();
                code.ifge(isTrue);
            }
            default -> throw new IllegalArgumentException("Unsupported fcmp pred: " + cmp.pred());
        }
        code.labelBinding(isFalse);
        code.iconst_0();
        code.goto_(done);
        code.labelBinding(isTrue);
        code.iconst_1();
        code.labelBinding(done);
    }

    private static void emitCast(CodeBuilder code, String op, IrType src, IrType dst) {
        switch (op) {
            case "sext" -> {
                signExtendNarrow(code, src);
                if (dst.isWideInt() && !src.isWideInt()) {
                    code.i2l();
                }
            }
            case "zext" -> {
                maskUnsigned(code, src);
                if (dst.isWideInt() && !src.isWideInt()) {
                    code.i2l();
                    if (src == IrType.I32) {
                        code.loadConstant(0xFFFF_FFFFL);
                        code.land();
                    }
                }
            }
            case "trunc" -> {
                if (src.isWideInt() && !dst.isWideInt()) {
                    code.l2i();
                }
                normalizeNarrow(code, dst);
            }
            case "bitcast" -> {
                if (src == dst || (src.isWideInt() && dst.isWideInt())) {
                } else if (src == IrType.I32 && dst == IrType.F32) {
                    code.invokestatic(CD_FLOAT, "intBitsToFloat", MethodTypeDesc.of(ConstantDescs.CD_float, ConstantDescs.CD_int));
                } else if (src == IrType.F32 && dst == IrType.I32) {
                    code.invokestatic(CD_FLOAT, "floatToRawIntBits", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_float));
                } else if (src == IrType.I64 && dst == IrType.F64) {
                    code.invokestatic(CD_DOUBLE, "longBitsToDouble", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_long));
                } else if (src == IrType.F64 && dst == IrType.I64) {
                    code.invokestatic(CD_DOUBLE, "doubleToRawLongBits", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_double));
                } else if (src.isIntLike && dst.isIntLike && src.slotCount() == dst.slotCount()) {
                } else {
                    throw new IllegalArgumentException("Unsupported bitcast: " + src + " -> " + dst);
                }
            }
            case "ptrtoint", "ptrtoaddr" -> {
                if (src == IrType.PTR && dst == IrType.I64) {
                } else if (src == IrType.PTR && dst == IrType.I32) {
                    code.l2i();
                } else if (src == IrType.I64 && dst == IrType.I64) {
                } else {
                    throw new IllegalArgumentException("Unsupported " + op + ": " + src + " -> " + dst);
                }
            }
            case "inttoptr" -> {
                if (src == IrType.I64 && dst == IrType.PTR) {
                } else if (src == IrType.I32 && dst == IrType.PTR) {
                    code.i2l();
                    code.loadConstant(0xFFFF_FFFFL);
                    code.land();
                } else if (src == IrType.I64 && dst == IrType.I64) {
                } else {
                    throw new IllegalArgumentException("Unsupported inttoptr: " + src + " -> " + dst);
                }
            }
            case "sitofp" -> {
                if (src.isWideInt()) {
                    if (dst == IrType.F32) code.l2f();
                    else code.l2d();
                } else {
                    if (src == IrType.I1) signExtendNarrow(code, IrType.I1);
                    if (dst == IrType.F32) code.i2f();
                    else code.i2d();
                }
            }
            case "uitofp" -> {
                if (src.isWideInt()) {
                    emitUnsignedLongToFloat(code, dst == IrType.F64);
                } else if (src == IrType.I32) {
                    code.i2l();
                    code.loadConstant(0xFFFF_FFFFL);
                    code.land();
                    if (dst == IrType.F32) code.l2f();
                    else code.l2d();
                } else {
                    maskUnsigned(code, src);
                    if (dst == IrType.F32) code.i2f();
                    else code.i2d();
                }
            }
            case "fptosi" -> {
                if (dst.isWideInt()) {
                    if (src == IrType.F32) code.f2l();
                    else code.d2l();
                } else {
                    if (src == IrType.F32) code.f2i();
                    else code.d2i();
                    normalizeNarrow(code, dst);
                }
            }
            case "fpext" -> {
                if (src == IrType.F32 && dst == IrType.F64) code.f2d();
            }
            case "fptrunc" -> {
                if (src == IrType.F64 && dst == IrType.F32) code.d2f();
            }
            default -> throw new IllegalArgumentException("Unsupported cast: " + op);
        }
    }

    private static void emitUnsignedLongToFloat(CodeBuilder code, boolean toDouble) {
        Label isNeg = code.newLabel();
        Label done = code.newLabel();
        code.dup2();
        code.lconst_0();
        code.lcmp();
        code.iflt(isNeg);
        if (toDouble) code.l2d();
        else code.l2f();
        code.goto_(done);

        code.labelBinding(isNeg);
        code.dup2();
        code.lconst_1();
        code.land();
        code.dup2_x2();
        code.pop2();
        code.iconst_1();
        code.lushr();
        code.lor();
        if (toDouble) {
            code.l2d();
            code.dup2();
            code.dadd();
        } else {
            code.l2f();
            code.dup();
            code.fadd();
        }
        code.labelBinding(done);
    }

    private static boolean isNoOpIntrinsic(String c) {
        return c.startsWith("llvm.lifetime.start.")
                || c.startsWith("llvm.lifetime.end.")
                || c.startsWith("llvm.invariant.start.")
                || c.startsWith("llvm.invariant.end.")
                || c.equals("llvm.assume")
                || c.equals("llvm.experimental.noalias.scope.decl")
                || c.startsWith("llvm.dbg.");
    }

    private static void emitZeroValue(CodeBuilder code, IrType type) {
        switch (type) {
            case I64, PTR -> code.lconst_0();
            case F32 -> code.fconst_0();
            case F64 -> code.dconst_0();
            default -> code.iconst_0();
        }
    }

    private static void emitUnsignedLengthToLong(CodeBuilder code, IrOperand lenOp,
                                                 Map<String, Integer> slots, Set<String> heapBaseVars) {
        loadOperand(code, lenOp, slots, heapBaseVars);
        IrType lenType = lenOp.type();
        if (!lenType.isWideInt()) {
            if (lenType.isNarrowInt()) {
                maskUnsigned(code, lenType);
                code.i2l();
            } else {
                code.i2l();
                code.loadConstant(0xFFFF_FFFFL);
                code.land();
            }
        }
    }

    private static void emitCall(ClassDesc owner, CodeBuilder code, Call call, Map<String, Integer> slots, int[] nextSlotRef) {
        emitCall(owner, code, call, slots, nextSlotRef, Set.of(), Map.of(), Map.of(), List.of());
    }

    private static void emitCall(ClassDesc owner, CodeBuilder code, Call call, Map<String, Integer> slots, int[] nextSlotRef,
                                 Set<String> heapBaseVars, Map<String, String> heapAddrBase,
                                 Map<String, String> heapBaseClass, List<Integer> allocaFreeSlots) {
        String c = call.callee();
        if (isNoOpIntrinsic(c)) {
            if (call.dest() != null && call.retType() != IrType.VOID) {
                emitZeroValue(code, call.retType());
                emitStoreLocal(code, call.retType(), slots.get(call.dest()));
            }
            return;
        }
        if (c.equals("llvm.jvm.throw_div_by_zero")) {
            for (int aSlot : allocaFreeSlots) {
                emitFreeAllocaSlot(owner, code, aSlot);
            }
            code.new_(CD_ARITHMETIC_EXCEPTION);
            code.dup();
            code.loadConstant("/ by zero");
            code.invokespecial(CD_ARITHMETIC_EXCEPTION, ConstantDescs.INIT_NAME,
                    MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String));
            code.athrow();
            return;
        }
        if (c.startsWith("llvm.memcpy.") || c.startsWith("llvm.memmove.")) {
            code.getstatic(owner, "U", CD_UNSAFE);
            emitBaseAndOffset(owner, code, call.args().get(1), slots, heapBaseVars, heapAddrBase, heapBaseClass);
            emitBaseAndOffset(owner, code, call.args().get(0), slots, heapBaseVars, heapAddrBase, heapBaseClass);
            emitUnsignedLengthToLong(code, call.args().get(2), slots, heapBaseVars);
            code.invokevirtual(CD_UNSAFE, "copyMemory",
                    MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long,
                            CD_OBJECT, ConstantDescs.CD_long, ConstantDescs.CD_long));
            return;
        }
        if (c.startsWith("llvm.memset.")) {
            code.getstatic(owner, "U", CD_UNSAFE);
            emitBaseAndOffset(owner, code, call.args().get(0), slots, heapBaseVars, heapAddrBase, heapBaseClass);
            emitUnsignedLengthToLong(code, call.args().get(2), slots, heapBaseVars);
            loadOperand(code, call.args().get(1), slots, heapBaseVars);
            code.i2b();
            code.invokevirtual(CD_UNSAFE, "setMemory",
                    MethodTypeDesc.of(ConstantDescs.CD_void, CD_OBJECT, ConstantDescs.CD_long,
                            ConstantDescs.CD_long, ConstantDescs.CD_byte));
            return;
        }
        if (c.equals("llvm.jvm.arraylength")) {
            IrOperand arg = call.args().get(0);
            String baseName = heapBaseName(arg, heapBaseVars, heapAddrBase);
            if (baseName != null && !isHeapAddr(arg, heapAddrBase)) {
                code.aload(slots.get(baseName));
            } else if (arg instanceof Var v && heapBaseVars.contains(v.name())) {
                code.aload(slots.get(v.name()));
            } else {
                throw new IllegalArgumentException("llvm.jvm.arraylength requires a heap array base operand");
            }
            code.arraylength();
            if (call.dest() != null && call.retType() != IrType.VOID) {
                emitStoreLocal(code, call.retType(), slots.get(call.dest()));
            }
            return;
        }
        boolean nnan = FastMath.has(call.fastMathFlags(), FastMath.NNAN);
        switch (c) {
            case "llvm.fma.f32", "llvm.fmuladd.f32" -> {
                for (IrOperand a : call.args()) loadOperand(code, a, slots);
                code.invokestatic(CD_MATH, "fma", MethodTypeDesc.of(ConstantDescs.CD_float, ConstantDescs.CD_float, ConstantDescs.CD_float, ConstantDescs.CD_float));
            }
            case "llvm.fma.f64", "llvm.fmuladd.f64" -> {
                for (IrOperand a : call.args()) loadOperand(code, a, slots);
                code.invokestatic(CD_MATH, "fma", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double, ConstantDescs.CD_double, ConstantDescs.CD_double));
            }
            case "llvm.sqrt.f32" -> emitUnaryMathF32(code, call.args().get(0), slots, "sqrt");
            case "llvm.sqrt.f64" -> emitUnaryMathF64(code, call.args().get(0), slots, "sqrt");
            case "llvm.fabs.f32" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_MATH, "abs", MethodTypeDesc.of(ConstantDescs.CD_float, ConstantDescs.CD_float));
            }
            case "llvm.fabs.f64" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_MATH, "abs", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double));
            }
            case "llvm.floor.f32" -> emitUnaryMathF32(code, call.args().get(0), slots, "floor");
            case "llvm.floor.f64" -> emitUnaryMathF64(code, call.args().get(0), slots, "floor");
            case "llvm.ceil.f32" -> emitUnaryMathF32(code, call.args().get(0), slots, "ceil");
            case "llvm.ceil.f64" -> emitUnaryMathF64(code, call.args().get(0), slots, "ceil");
            case "llvm.trunc.f32" -> emitFloatTrunc(code, call.args().get(0), slots, nextSlotRef, false);
            case "llvm.trunc.f64" -> emitFloatTrunc(code, call.args().get(0), slots, nextSlotRef, true);
            case "llvm.round.f32" -> emitFloatRound(code, call.args().get(0), slots, nextSlotRef, false);
            case "llvm.round.f64" -> emitFloatRound(code, call.args().get(0), slots, nextSlotRef, true);
            case "llvm.rint.f32", "llvm.nearbyint.f32" -> emitUnaryMathF32(code, call.args().get(0), slots, "rint");
            case "llvm.rint.f64", "llvm.nearbyint.f64" -> emitUnaryMathF64(code, call.args().get(0), slots, "rint");
            case "llvm.copysign.f32" -> {
                loadOperand(code, call.args().get(0), slots);
                loadOperand(code, call.args().get(1), slots);
                code.invokestatic(CD_MATH, "copySign", MethodTypeDesc.of(ConstantDescs.CD_float, ConstantDescs.CD_float, ConstantDescs.CD_float));
            }
            case "llvm.copysign.f64" -> {
                loadOperand(code, call.args().get(0), slots);
                loadOperand(code, call.args().get(1), slots);
                code.invokestatic(CD_MATH, "copySign", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double, ConstantDescs.CD_double));
            }
            case "llvm.sin.f32" -> emitUnaryMathF32(code, call.args().get(0), slots, "sin");
            case "llvm.sin.f64" -> emitUnaryMathF64(code, call.args().get(0), slots, "sin");
            case "llvm.cos.f32" -> emitUnaryMathF32(code, call.args().get(0), slots, "cos");
            case "llvm.cos.f64" -> emitUnaryMathF64(code, call.args().get(0), slots, "cos");
            case "llvm.exp.f32" -> emitUnaryMathF32(code, call.args().get(0), slots, "exp");
            case "llvm.exp.f64" -> emitUnaryMathF64(code, call.args().get(0), slots, "exp");
            case "llvm.exp2.f32" -> {
                code.loadConstant(2.0);
                loadOperand(code, call.args().get(0), slots);
                code.f2d();
                code.invokestatic(CD_MATH, "pow", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double, ConstantDescs.CD_double));
                code.d2f();
            }
            case "llvm.exp2.f64" -> {
                code.loadConstant(2.0);
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_MATH, "pow", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double, ConstantDescs.CD_double));
            }
            case "llvm.log.f32" -> emitUnaryMathF32(code, call.args().get(0), slots, "log");
            case "llvm.log.f64" -> emitUnaryMathF64(code, call.args().get(0), slots, "log");
            case "llvm.log2.f32" -> {
                loadOperand(code, call.args().get(0), slots);
                code.f2d();
                emitLog2Double(code, nextSlotRef);
                code.d2f();
            }
            case "llvm.log2.f64" -> {
                loadOperand(code, call.args().get(0), slots);
                emitLog2Double(code, nextSlotRef);
            }
            case "llvm.pow.f32" -> {
                loadOperand(code, call.args().get(0), slots);
                code.f2d();
                loadOperand(code, call.args().get(1), slots);
                code.f2d();
                code.invokestatic(CD_MATH, "pow", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double, ConstantDescs.CD_double));
                code.d2f();
            }
            case "llvm.pow.f64" -> {
                loadOperand(code, call.args().get(0), slots);
                loadOperand(code, call.args().get(1), slots);
                code.invokestatic(CD_MATH, "pow", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double, ConstantDescs.CD_double));
            }
            case "llvm.minnum.f32", "llvm.minimumnum.f32", "llvm.fminimumnum.f32" -> emitMinMax(code, call, slots, nextSlotRef, false, false, nnan);
            case "llvm.maxnum.f32", "llvm.maximumnum.f32", "llvm.fmaximumnum.f32" -> emitMinMax(code, call, slots, nextSlotRef, true, false, nnan);
            case "llvm.minnum.f64", "llvm.minimumnum.f64", "llvm.fminimumnum.f64" -> emitMinMax(code, call, slots, nextSlotRef, false, true, nnan);
            case "llvm.maxnum.f64", "llvm.maximumnum.f64", "llvm.fmaximumnum.f64" -> emitMinMax(code, call, slots, nextSlotRef, true, true, nnan);
            case "llvm.minimum.f32" -> emitMinMax(code, call, slots, nextSlotRef, false, false, true);
            case "llvm.maximum.f32" -> emitMinMax(code, call, slots, nextSlotRef, true, false, true);
            case "llvm.minimum.f64" -> emitMinMax(code, call, slots, nextSlotRef, false, true, true);
            case "llvm.maximum.f64" -> emitMinMax(code, call, slots, nextSlotRef, true, true, true);
            case "llvm.smax.i8", "llvm.smax.i16", "llvm.smax.i32", "llvm.smax.i64" ->
                    emitSignedIntMinMax(code, call, slots, true);
            case "llvm.smin.i8", "llvm.smin.i16", "llvm.smin.i32", "llvm.smin.i64" ->
                    emitSignedIntMinMax(code, call, slots, false);
            case "llvm.umax.i8", "llvm.umax.i16", "llvm.umax.i32", "llvm.umax.i64" ->
                    emitUnsignedIntMinMax(code, call, slots, nextSlotRef, true);
            case "llvm.umin.i8", "llvm.umin.i16", "llvm.umin.i32", "llvm.umin.i64" ->
                    emitUnsignedIntMinMax(code, call, slots, nextSlotRef, false);
            case "llvm.abs.i8", "llvm.abs.i16", "llvm.abs.i32", "llvm.abs.i64" ->
                    emitIntAbs(code, call, slots);
            case "llvm.fshl.i8", "llvm.fshl.i16", "llvm.fshl.i32", "llvm.fshl.i64" ->
                    emitFunnelShift(code, call, slots, nextSlotRef, true);
            case "llvm.fshr.i8", "llvm.fshr.i16", "llvm.fshr.i32", "llvm.fshr.i64" ->
                    emitFunnelShift(code, call, slots, nextSlotRef, false);
            case "llvm.bitreverse.i8", "llvm.bitreverse.i16" -> {
                IrType ty = c.endsWith(".i8") ? IrType.I8 : IrType.I16;
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_INTEGER, "reverse", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int));
                code.loadConstant(ty == IrType.I8 ? 24 : 16);
                code.iushr();
                normalizeNarrow(code, ty);
            }
            case "llvm.bitreverse.i32" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_INTEGER, "reverse", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int));
            }
            case "llvm.bitreverse.i64" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_LONG, "reverse", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long));
            }
            case "llvm.ctpop.i8", "llvm.ctpop.i16" -> {
                IrType ty = c.endsWith(".i8") ? IrType.I8 : IrType.I16;
                loadOperand(code, call.args().get(0), slots);
                maskUnsigned(code, ty);
                code.invokestatic(CD_INTEGER, "bitCount", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int));
                normalizeNarrow(code, ty);
            }
            case "llvm.ctpop.i32" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_INTEGER, "bitCount", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int));
            }
            case "llvm.ctpop.i64" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_LONG, "bitCount", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_long));
                code.i2l();
            }
            case "llvm.ctlz.i8", "llvm.ctlz.i16" -> {
                IrType ty = c.endsWith(".i8") ? IrType.I8 : IrType.I16;
                loadOperand(code, call.args().get(0), slots);
                maskUnsigned(code, ty);
                code.invokestatic(CD_INTEGER, "numberOfLeadingZeros", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int));
                code.loadConstant(ty == IrType.I8 ? 24 : 16);
                code.isub();
                normalizeNarrow(code, ty);
            }
            case "llvm.ctlz.i32" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_INTEGER, "numberOfLeadingZeros", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int));
            }
            case "llvm.ctlz.i64" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_LONG, "numberOfLeadingZeros", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_long));
                code.i2l();
            }
            case "llvm.cttz.i8", "llvm.cttz.i16" -> {
                IrType ty = c.endsWith(".i8") ? IrType.I8 : IrType.I16;
                loadOperand(code, call.args().get(0), slots);
                maskUnsigned(code, ty);
                code.loadConstant(ty == IrType.I8 ? 0x100 : 0x10000);
                code.ior();
                code.invokestatic(CD_INTEGER, "numberOfTrailingZeros", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int));
                normalizeNarrow(code, ty);
            }
            case "llvm.cttz.i32" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_INTEGER, "numberOfTrailingZeros", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int));
            }
            case "llvm.cttz.i64" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_LONG, "numberOfTrailingZeros", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_long));
                code.i2l();
            }
            case "llvm.bswap.i16" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_SHORT, "reverseBytes", MethodTypeDesc.of(ConstantDescs.CD_short, ConstantDescs.CD_short));
            }
            case "llvm.bswap.i32" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_INTEGER, "reverseBytes", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int));
            }
            case "llvm.bswap.i64" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_LONG, "reverseBytes", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long));
            }
            case "llvm.smulh.i64" -> {
                for (IrOperand a : call.args()) loadOperand(code, a, slots);
                code.invokestatic(CD_MATH, "multiplyHigh", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long, ConstantDescs.CD_long));
            }
            case "llvm.umulh.i64" -> {
                for (IrOperand a : call.args()) loadOperand(code, a, slots);
                code.invokestatic(CD_MATH, "unsignedMultiplyHigh", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long, ConstantDescs.CD_long));
            }
            default -> throw new IllegalArgumentException("Unsupported LLVM call target: @" + c);
        }
        if (call.dest() != null && call.retType() != IrType.VOID) {
            emitStoreLocal(code, call.retType(), slots.get(call.dest()));
        } else if (call.retType() != IrType.VOID) {
            if (call.retType().isCategory2) code.pop2();
            else code.pop();
        }
    }

    private static void emitUnaryMathF32(CodeBuilder code, IrOperand arg, Map<String, Integer> slots, String methodName) {
        loadOperand(code, arg, slots);
        code.f2d();
        code.invokestatic(CD_MATH, methodName, MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double));
        code.d2f();
    }

    private static void emitUnaryMathF64(CodeBuilder code, IrOperand arg, Map<String, Integer> slots, String methodName) {
        loadOperand(code, arg, slots);
        code.invokestatic(CD_MATH, methodName, MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double));
    }

    private static void emitLog2Double(CodeBuilder code, int[] nextSlotRef) {
        int valSlot = nextSlotRef[0];
        nextSlotRef[0] += 2;
        code.dstore(valSlot);

        Label slow = code.newLabel();
        Label done = code.newLabel();
        code.dload(valSlot);
        code.dconst_0();
        code.dcmpl();
        code.ifle(slow);
        code.dload(valSlot);
        code.invokestatic(CD_DOUBLE, "isFinite", MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_double));
        code.ifeq(slow);
        code.dload(valSlot);
        code.invokestatic(CD_DOUBLE, "doubleToRawLongBits", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_double));
        code.loadConstant(0x000F_FFFF_FFFF_FFFFL);
        code.land();
        code.lconst_0();
        code.lcmp();
        code.ifne(slow);
        code.dload(valSlot);
        code.invokestatic(CD_MATH, "getExponent", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_double));
        code.i2d();
        code.goto_(done);

        code.labelBinding(slow);
        code.dload(valSlot);
        code.invokestatic(CD_MATH, "log", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double));
        code.loadConstant(LN2);
        code.ddiv();
        code.labelBinding(done);
    }

    private static void emitFloatTrunc(CodeBuilder code, IrOperand arg, Map<String, Integer> slots,
                                       int[] nextSlotRef, boolean isDouble) {
        int valSlot = nextSlotRef[0];
        nextSlotRef[0] += 2;
        loadOperand(code, arg, slots);
        if (!isDouble) code.f2d();
        code.dstore(valSlot);

        Label nonNeg = code.newLabel();
        Label done = code.newLabel();
        code.dload(valSlot);
        code.dconst_0();
        code.dcmpg();
        code.ifge(nonNeg);
        code.dload(valSlot);
        code.invokestatic(CD_MATH, "ceil", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double));
        code.goto_(done);
        code.labelBinding(nonNeg);
        code.dload(valSlot);
        code.invokestatic(CD_MATH, "floor", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double));
        code.labelBinding(done);
        if (!isDouble) code.d2f();
    }

    private static void emitFloatRound(CodeBuilder code, IrOperand arg, Map<String, Integer> slots,
                                       int[] nextSlotRef, boolean isDouble) {
        int xSlot = nextSlotRef[0];
        int aSlot = xSlot + 2;
        int tSlot = aSlot + 2;
        nextSlotRef[0] = tSlot + 2;

        loadOperand(code, arg, slots);
        if (!isDouble) code.f2d();
        code.dstore(xSlot);

        code.dload(xSlot);
        code.invokestatic(CD_MATH, "abs", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double));
        code.dup2();
        code.dstore(aSlot);
        code.invokestatic(CD_MATH, "floor", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double));
        code.dstore(tSlot);

        Label done = code.newLabel();
        code.dload(aSlot);
        code.dload(tSlot);
        code.dsub();
        code.loadConstant(0.5);
        code.dcmpl();
        code.iflt(done);
        code.dload(tSlot);
        code.dconst_1();
        code.dadd();
        code.dstore(tSlot);

        code.labelBinding(done);
        code.dload(tSlot);
        code.dload(xSlot);
        code.invokestatic(CD_MATH, "copySign", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double, ConstantDescs.CD_double));
        if (!isDouble) code.d2f();
    }

    private static void emitSignedIntMinMax(CodeBuilder code, Call call, Map<String, Integer> slots, boolean isMax) {
        IrType ty = call.retType();
        String methodName = isMax ? "max" : "min";
        if (ty.isWideInt()) {
            loadOperand(code, call.args().get(0), slots);
            loadOperand(code, call.args().get(1), slots);
            code.invokestatic(CD_MATH, methodName, MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long, ConstantDescs.CD_long));
            return;
        }
        loadOperand(code, call.args().get(0), slots);
        if (ty.isNarrowInt()) signExtendNarrow(code, ty);
        loadOperand(code, call.args().get(1), slots);
        if (ty.isNarrowInt()) signExtendNarrow(code, ty);
        code.invokestatic(CD_MATH, methodName, MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int, ConstantDescs.CD_int));
        if (ty.isNarrowInt()) normalizeNarrow(code, ty);
    }

    private static void emitUnsignedIntMinMax(CodeBuilder code, Call call, Map<String, Integer> slots,
                                              int[] nextSlotRef, boolean isMax) {
        IrType ty = call.retType();
        boolean isLong = ty.isWideInt();
        int width = isLong ? 2 : 1;
        int slotA = nextSlotRef[0];
        int slotB = slotA + width;
        nextSlotRef[0] = slotB + width;

        loadOperand(code, call.args().get(0), slots);
        if (!isLong && ty.isNarrowInt()) maskUnsigned(code, ty);
        if (isLong) code.lstore(slotA); else code.istore(slotA);

        loadOperand(code, call.args().get(1), slots);
        if (!isLong && ty.isNarrowInt()) maskUnsigned(code, ty);
        if (isLong) code.lstore(slotB); else code.istore(slotB);

        Label takeA = code.newLabel();
        Label done = code.newLabel();
        if (isLong) {
            code.lload(slotA);
            code.lload(slotB);
            code.invokestatic(CD_LONG, "compareUnsigned", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_long, ConstantDescs.CD_long));
        } else {
            code.iload(slotA);
            code.iload(slotB);
            code.invokestatic(CD_INTEGER, "compareUnsigned", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int, ConstantDescs.CD_int));
        }
        if (isMax) code.ifge(takeA); else code.ifle(takeA);
        if (isLong) code.lload(slotB); else code.iload(slotB);
        code.goto_(done);
        code.labelBinding(takeA);
        if (isLong) code.lload(slotA); else code.iload(slotA);
        code.labelBinding(done);
        if (!isLong && ty.isNarrowInt()) normalizeNarrow(code, ty);
    }

    private static void emitIntAbs(CodeBuilder code, Call call, Map<String, Integer> slots) {
        IrType ty = call.retType();
        loadOperand(code, call.args().get(0), slots);
        if (ty.isWideInt()) {
            code.invokestatic(CD_MATH, "abs", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long));
            return;
        }
        if (ty.isNarrowInt()) signExtendNarrow(code, ty);
        code.invokestatic(CD_MATH, "abs", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int));
        if (ty.isNarrowInt()) normalizeNarrow(code, ty);
    }

    private static void emitFunnelShift(CodeBuilder code, Call call, Map<String, Integer> slots,
                                        int[] nextSlotRef, boolean isLeft) {
        IrType ty = call.retType();
        IrOperand hi = call.args().get(0);
        IrOperand lo = call.args().get(1);
        IrOperand shift = call.args().get(2);

        if (ty == IrType.I32 && hi.equals(lo)) {
            loadOperand(code, hi, slots);
            loadOperand(code, shift, slots);
            code.invokestatic(CD_INTEGER, isLeft ? "rotateLeft" : "rotateRight",
                    MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int, ConstantDescs.CD_int));
            return;
        }
        if (ty == IrType.I64 && hi.equals(lo)) {
            loadOperand(code, hi, slots);
            loadOperand(code, shift, slots);
            code.l2i();
            code.invokestatic(CD_LONG, isLeft ? "rotateLeft" : "rotateRight",
                    MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long, ConstantDescs.CD_int));
            return;
        }

        if (ty == IrType.I8 || ty == IrType.I16) {
            int width = ty.bitWidth;
            int sSlot = nextSlotRef[0]++;
            loadOperand(code, shift, slots);
            code.loadConstant(width - 1);
            code.iand();
            code.istore(sSlot);

            loadOperand(code, hi, slots);
            maskUnsigned(code, ty);
            if (isLeft) {
                code.iload(sSlot);
                code.ishl();
                loadOperand(code, lo, slots);
                maskUnsigned(code, ty);
                code.loadConstant(width);
                code.iload(sSlot);
                code.isub();
                code.iushr();
            } else {
                code.loadConstant(width);
                code.iload(sSlot);
                code.isub();
                code.ishl();
                loadOperand(code, lo, slots);
                maskUnsigned(code, ty);
                code.iload(sSlot);
                code.iushr();
            }
            code.ior();
            normalizeNarrow(code, ty);
            return;
        }

        if (ty == IrType.I32) {
            loadOperand(code, hi, slots);
            code.i2l();
            code.loadConstant(32);
            code.lshl();
            loadOperand(code, lo, slots);
            code.i2l();
            code.loadConstant(0xFFFF_FFFFL);
            code.land();
            code.lor();
            loadOperand(code, shift, slots);
            code.loadConstant(31);
            code.iand();
            if (isLeft) {
                code.lshl();
                code.loadConstant(32);
                code.lushr();
            } else {
                code.lushr();
            }
            code.l2i();
            return;
        }

        int hiSlot = nextSlotRef[0];
        int loSlot = hiSlot + 2;
        int sSlot = loSlot + 2;
        nextSlotRef[0] = sSlot + 1;

        loadOperand(code, hi, slots);
        code.lstore(hiSlot);
        loadOperand(code, lo, slots);
        code.lstore(loSlot);
        loadOperand(code, shift, slots);
        code.l2i();
        code.loadConstant(63);
        code.iand();
        code.istore(sSlot);

        Label nonZero = code.newLabel();
        Label done = code.newLabel();
        code.iload(sSlot);
        code.ifne(nonZero);
        code.lload(isLeft ? hiSlot : loSlot);
        code.goto_(done);

        code.labelBinding(nonZero);
        if (isLeft) {
            code.lload(hiSlot);
            code.iload(sSlot);
            code.lshl();
            code.lload(loSlot);
            code.loadConstant(64);
            code.iload(sSlot);
            code.isub();
            code.lushr();
        } else {
            code.lload(hiSlot);
            code.loadConstant(64);
            code.iload(sSlot);
            code.isub();
            code.lshl();
            code.lload(loSlot);
            code.iload(sSlot);
            code.lushr();
        }
        code.lor();
        code.labelBinding(done);
    }

    private static void emitMinMax(CodeBuilder code, Call call, Map<String, Integer> slots,
                                   int[] nextSlotRef, boolean isMax, boolean isDouble, boolean nnan) {
        if (call.args().size() != 2) {
            throw new IllegalArgumentException("min/max intrinsic expects 2 args: " + call.callee());
        }
        if ((isDouble && (call.args().get(0).type() != IrType.F64 || call.args().get(1).type() != IrType.F64))
                || (!isDouble && (call.args().get(0).type() != IrType.F32 || call.args().get(1).type() != IrType.F32))) {
            throw new IllegalArgumentException("min/max intrinsic arg type mismatch: " + call.callee());
        }
        String methodName = isMax ? "max" : "min";
        ClassDesc cd = isDouble ? ConstantDescs.CD_double : ConstantDescs.CD_float;
        MethodTypeDesc desc = MethodTypeDesc.of(cd, cd, cd);
        if (nnan) {
            loadOperand(code, call.args().get(0), slots);
            loadOperand(code, call.args().get(1), slots);
            code.invokestatic(CD_MATH, methodName, desc);
            return;
        }
        int width = isDouble ? 2 : 1;
        int slotA = nextSlotRef[0];
        int slotB = slotA + width;
        nextSlotRef[0] = slotB + width;

        loadOperand(code, call.args().get(0), slots);
        if (isDouble) code.dstore(slotA); else code.fstore(slotA);
        loadOperand(code, call.args().get(1), slots);
        if (isDouble) code.dstore(slotB); else code.fstore(slotB);

        Label retA = code.newLabel();
        Label retB = code.newLabel();
        Label done = code.newLabel();

        if (isDouble) {
            code.dload(slotA);
            code.dload(slotA);
            code.dcmpl();
            code.ifne(retB);
            code.dload(slotB);
            code.dload(slotB);
            code.dcmpl();
            code.ifne(retA);
            code.dload(slotA);
            code.dload(slotB);
            code.invokestatic(CD_MATH, methodName, desc);
            code.goto_(done);
            code.labelBinding(retA);
            code.dload(slotA);
            code.goto_(done);
            code.labelBinding(retB);
            code.dload(slotB);
        } else {
            code.fload(slotA);
            code.fload(slotA);
            code.fcmpl();
            code.ifne(retB);
            code.fload(slotB);
            code.fload(slotB);
            code.fcmpl();
            code.ifne(retA);
            code.fload(slotA);
            code.fload(slotB);
            code.invokestatic(CD_MATH, methodName, desc);
            code.goto_(done);
            code.labelBinding(retA);
            code.fload(slotA);
            code.goto_(done);
            code.labelBinding(retB);
            code.fload(slotB);
        }
        code.labelBinding(done);
    }

    private static void loadOperand(CodeBuilder code, IrOperand op, Map<String, Integer> slots) {
        loadOperand(code, op, slots, Set.of());
    }

    private static void loadOperand(CodeBuilder code, IrOperand op, Map<String, Integer> slots, Set<String> heapBaseVars) {
        switch (op) {
            case Var v -> {
                int slot = slots.get(v.name());
                if (heapBaseVars.contains(v.name())) {
                    code.aload(slot);
                    return;
                }
                switch (v.type()) {
                    case I64, PTR -> code.lload(slot);
                    case F32 -> code.fload(slot);
                    case F64 -> code.dload(slot);
                    default -> code.iload(slot);
                }
            }
            case IntConst ic -> {
                if (ic.type().isWideInt()) {
                    code.loadConstant(ic.value());
                } else if (ic.type() == IrType.I1) {
                    code.loadConstant((int) (ic.value() & 1L));
                } else {
                    code.loadConstant((int) ic.type().narrowSigned(ic.value()));
                }
            }
            case FloatConst fc -> {
                if (fc.type() == IrType.F64) {
                    code.loadConstant(fc.value());
                } else {
                    code.loadConstant(fc.floatValue());
                }
            }
            case NullPtr ignored -> code.lconst_0();
        }
    }

    private static void emitStoreLocal(CodeBuilder code, IrType type, int slot) {
        emitStoreLocal(code, type, slot, false);
    }

    private static void emitStoreLocal(CodeBuilder code, IrType type, int slot, boolean ref) {
        if (ref) {
            code.astore(slot);
            return;
        }
        switch (type) {
            case I64, PTR -> code.lstore(slot);
            case F32 -> code.fstore(slot);
            case F64 -> code.dstore(slot);
            default -> code.istore(slot);
        }
    }

    private static void emitReturn(CodeBuilder code, IrType type) {
        switch (type) {
            case VOID -> code.return_(TypeKind.VOID);
            case I64, PTR -> code.lreturn();
            case F32 -> code.freturn();
            case F64 -> code.dreturn();
            default -> code.ireturn();
        }
    }

    private static String instDest(IrInst inst) {
        return switch (inst) {
            case BinOp b -> b.dest();
            case FNeg fn -> fn.dest();
            case ICmp c -> c.dest();
            case FCmp c -> c.dest();
            case Cast c -> c.dest();
            case Select s -> s.dest();
            case Freeze f -> f.dest();
            case Alloca a -> a.dest();
            case Gep g -> g.dest();
            case Load ld -> ld.dest();
            case Store ignored -> null;
            case Call c -> c.dest();
        };
    }

    private static IrType instType(IrInst inst) {
        return switch (inst) {
            case BinOp b -> b.type();
            case FNeg fn -> fn.type();
            case ICmp ignored -> IrType.I1;
            case FCmp ignored -> IrType.I1;
            case Cast c -> c.dstType();
            case Select s -> s.type();
            case Freeze f -> f.type();
            case Alloca ignored -> IrType.PTR;
            case Gep ignored -> IrType.PTR;
            case Load ld -> ld.type();
            case Store ignored -> IrType.VOID;
            case Call c -> c.retType();
        };
    }

    private static MethodType methodTypeOf(IrFunction fn) {
        Class<?>[] pTypes = new Class<?>[fn.params().size()];
        for (int i = 0; i < pTypes.length; i++) {
            pTypes[i] = javaClass(fn.params().get(i));
        }
        return MethodType.methodType(javaClass(fn.returnType()), pTypes);
    }

    private static MethodTypeDesc methodTypeDescOf(IrFunction fn) {
        ClassDesc[] pDescs = new ClassDesc[fn.params().size()];
        for (int i = 0; i < pDescs.length; i++) {
            pDescs[i] = classDesc(fn.params().get(i));
        }
        return MethodTypeDesc.of(classDesc(fn.returnType()), pDescs);
    }

    private static Class<?> javaClass(IrParam p) {
        if (p.isHeapArray()) {
            try {
                return Class.forName(p.heapArrayClassName().replace('/', '.'), false, Intrinsic.class.getClassLoader());
            } catch (ClassNotFoundException e) {
                throw new IllegalArgumentException("Unknown heap array class: " + p.heapArrayClassName(), e);
            }
        }
        return javaClass(p.type());
    }

    private static Class<?> javaClass(IrType t) {
        return switch (t) {
            case VOID -> void.class;
            case I1, I8, I16, I32 -> int.class;
            case I64, PTR -> long.class;
            case F32 -> float.class;
            case F64 -> double.class;
        };
    }

    private static ClassDesc classDesc(IrParam p) {
        if (p.isHeapArray()) {
            return ClassDesc.ofDescriptor(p.heapArrayClassName());
        }
        return classDesc(p.type());
    }

    private static ClassDesc classDesc(IrType t) {
        return switch (t) {
            case VOID -> ConstantDescs.CD_void;
            case I1, I8, I16, I32 -> ConstantDescs.CD_int;
            case I64, PTR -> ConstantDescs.CD_long;
            case F32 -> ConstantDescs.CD_float;
            case F64 -> ConstantDescs.CD_double;
        };
    }

    private static String metaCacheKey(Path cFile, String source, String fnName, String[] extraFlags, long vecMask) {
        try {
            MessageDigest md = newKeyDigest("hyperlane-v5-meta", fnName, extraFlags, vecMask);
            md.update((byte) 0);
            md.update(source.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(cFile.toAbsolutePath().normalize().toString().getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(System.getProperty("user.dir", "").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String depCacheKey(List<Path> deps, String fnName, String[] extraFlags, long vecMask) {
        try {
            MessageDigest md = newKeyDigest("hyperlane-v5-dep", fnName, extraFlags, vecMask);
            for (Path dep : deps) {
                if (!Files.isReadable(dep)) {
                    return null;
                }
                md.update((byte) 0);
                md.update(dep.toString().getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0);
                md.update(Files.readAllBytes(dep));
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (IOException ignored) {
            return null;
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static MessageDigest newKeyDigest(String versionTag, String fnName, String[] extraFlags, long vecMask) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(versionTag.getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update(fnName.getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update(System.getProperty("os.arch", "").getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update(clangVersion().getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update(Long.toString(vecMask).getBytes(StandardCharsets.UTF_8));
        for (String f : extraFlags) {
            md.update((byte) 0);
            md.update(f.getBytes(StandardCharsets.UTF_8));
        }
        return md;
    }

    private static List<Path> normalizeDeps(List<Path> raw) {
        return raw.stream()
                .map(p -> p.toAbsolutePath().normalize())
                .distinct()
                .sorted(Comparator.comparing(Path::toString))
                .toList();
    }

    private static List<Path> parseDepfile(Path depFile) throws IOException {
        if (!Files.exists(depFile)) return List.of();
        String raw = Files.readString(depFile, StandardCharsets.UTF_8);
        String joined = raw.replace("\\\r\n", " ").replace("\\\n", " ");
        int colon = findDepSeparator(joined);
        if (colon < 0) return List.of();
        String deps = joined.substring(colon + 1);
        List<Path> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < deps.length(); i++) {
            char ch = deps.charAt(i);
            if (Character.isWhitespace(ch)) {
                if (cur.length() > 0) {
                    out.add(Path.of(cur.toString()));
                    cur.setLength(0);
                }
                continue;
            }
            if (ch == '\\' && i + 1 < deps.length()) {
                char next = deps.charAt(i + 1);
                if (File.separatorChar == '\\') {
                    if (next == ' ' || next == '#' || next == '\\') {
                        cur.append(next);
                        i++;
                        continue;
                    }
                    cur.append('\\');
                    continue;
                }
                cur.append(next);
                i++;
                continue;
            }
            if (ch == '$' && i + 1 < deps.length() && deps.charAt(i + 1) == '$') {
                cur.append('$');
                i++;
                continue;
            }
            cur.append(ch);
        }
        if (cur.length() > 0) {
            out.add(Path.of(cur.toString()));
        }
        return out;
    }

    private static int findDepSeparator(String joined) {
        for (int i = 0; i < joined.length(); i++) {
            char ch = joined.charAt(i);
            if (ch == '\\' && i + 1 < joined.length()) {
                i++;
                continue;
            }
            if (ch == ':') {
                boolean driveLetter = i == 1
                        && Character.isLetter(joined.charAt(0))
                        && i + 1 < joined.length()
                        && (joined.charAt(i + 1) == '\\' || joined.charAt(i + 1) == '/');
                if (!driveLetter && (i + 1 >= joined.length() || Character.isWhitespace(joined.charAt(i + 1)))) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static String clangVersion() {
        String v = clangVersion;
        if (v != null) return v;
        synchronized (LlvmToBytecodeCompiler.class) {
            v = clangVersion;
            if (v != null) return v;
            try {
                Process p = new ProcessBuilder("clang", "--version").redirectErrorStream(true).start();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                p.waitFor();
                v = out.strip();
            } catch (Throwable t) {
                v = "unknown";
            }
            clangVersion = v;
            return v;
        }
    }

    private static long vectorCapabilityMask() {
        long mask = 0L;
        if (IntrinsicFloat8.hasVectorizedAdd()) mask |= 1L << 0;
        if (IntrinsicFloat8.hasVectorizedSub()) mask |= 1L << 1;
        if (IntrinsicFloat8.hasVectorizedMul()) mask |= 1L << 2;
        if (IntrinsicFloat8.hasVectorizedMin()) mask |= 1L << 3;
        if (IntrinsicFloat8.hasVectorizedMax()) mask |= 1L << 4;
        if (IntrinsicFloat8.hasVectorizedFma()) mask |= 1L << 5;
        if (IntrinsicFloat8.hasVectorizedSum()) mask |= 1L << 6;
        if (IntrinsicInt8.hasVectorizedDotI8()) mask |= 1L << 7;
        if (IntrinsicInt8.hasVectorizedDotU8()) mask |= 1L << 8;
        if (IntrinsicInt8.hasVectorizedDotU8I8()) mask |= 1L << 9;
        if (IntrinsicInt8.hasVectorizedSumI32()) mask |= 1L << 10;
        if (IntrinsicInt8.hasVectorizedAddI32()) mask |= 1L << 11;
        if (IntrinsicInt8.hasVectorizedSubI32()) mask |= 1L << 12;
        if (IntrinsicInt8.hasVectorizedMulI32()) mask |= 1L << 13;
        if (IntrinsicDouble4.hasVectorizedAdd()) mask |= 1L << 14;
        if (IntrinsicDouble4.hasVectorizedSub()) mask |= 1L << 15;
        if (IntrinsicDouble4.hasVectorizedMul()) mask |= 1L << 16;
        if (IntrinsicDouble4.hasVectorizedDiv()) mask |= 1L << 17;
        if (IntrinsicDouble4.hasVectorizedMin()) mask |= 1L << 18;
        if (IntrinsicDouble4.hasVectorizedMax()) mask |= 1L << 19;
        if (IntrinsicDouble4.hasVectorizedFma()) mask |= 1L << 20;
        if (IntrinsicDouble4.hasVectorizedSum()) mask |= 1L << 21;
        if (IntrinsicDouble4.hasVectorizedDot()) mask |= 1L << 22;
        if (IntrinsicLong4.hasVectorizedSumI64()) mask |= 1L << 23;
        if (IntrinsicLong4.hasVectorizedAddI64()) mask |= 1L << 24;
        if (IntrinsicLong4.hasVectorizedSubI64()) mask |= 1L << 25;
        if (IntrinsicLong4.hasVectorizedMulI64()) mask |= 1L << 26;
        if (IntrinsicLong4.hasVectorizedAndI64()) mask |= 1L << 27;
        if (IntrinsicLong4.hasVectorizedOrI64()) mask |= 1L << 28;
        if (IntrinsicLong4.hasVectorizedXorI64()) mask |= 1L << 29;
        if (IntrinsicFloat8.hasVectorizedDot()) mask |= 1L << 30;
        if (IntrinsicFloat8.hasVectorizedAxpy()) mask |= 1L << 31;
        if (IntrinsicFloat8.hasVectorizedScale()) mask |= 1L << 32;
        if (IntrinsicFloat8.hasVectorizedMinF32()) mask |= 1L << 33;
        if (IntrinsicFloat8.hasVectorizedMaxF32()) mask |= 1L << 34;
        if (IntrinsicDouble4.hasVectorizedAxpy()) mask |= 1L << 35;
        if (IntrinsicDouble4.hasVectorizedScale()) mask |= 1L << 36;
        if (IntrinsicInt8.hasVectorizedMinI32()) mask |= 1L << 37;
        if (IntrinsicInt8.hasVectorizedMaxI32()) mask |= 1L << 38;
        if (IntrinsicInt16.hasVectorizedDotI16()) mask |= 1L << 39;
        if (IntrinsicInt16.hasVectorizedDotU16()) mask |= 1L << 40;
        if (IntrinsicInt16.hasVectorizedDotU16I16()) mask |= 1L << 41;
        if (IntrinsicInt16.hasVectorizedSumI16()) mask |= 1L << 42;
        if (IntrinsicInt16.hasVectorizedSumU16()) mask |= 1L << 43;
        if (IntrinsicInt16.hasVectorizedAddI16()) mask |= 1L << 44;
        if (IntrinsicInt16.hasVectorizedSubI16()) mask |= 1L << 45;
        if (IntrinsicInt16.hasVectorizedMulI16()) mask |= 1L << 46;
        if (IntrinsicInt16.hasVectorizedAndI16()) mask |= 1L << 47;
        if (IntrinsicInt16.hasVectorizedOrI16()) mask |= 1L << 48;
        if (IntrinsicInt16.hasVectorizedXorI16()) mask |= 1L << 49;
        if (IntrinsicInt8.hasVectorizedDotStrided()) mask |= 1L << 50;
        if (IntrinsicInt8.hasVectorizedSumI8()) mask |= 1L << 51;
        if (IntrinsicInt8.hasVectorizedSumU8()) mask |= 1L << 52;
        if (IntrinsicFloat8.isVectorSupportAvailable()) mask |= 1L << 53;
        if (IntrinsicDouble4.isVectorSupportAvailable()) mask |= 1L << 54;
        if (IntrinsicInt8.isVectorSupportAvailable()) mask |= 1L << 55;
        if (IntrinsicLong4.isVectorSupportAvailable()) mask |= 1L << 56;
        if (IntrinsicInt16.isVectorSupportAvailable()) mask |= 1L << 57;
        return mask;
    }
}
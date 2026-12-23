package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Call;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FCmp;
import intrinsic.llvm.LlvmIr.FNeg;
import intrinsic.llvm.LlvmIr.FastMath;
import intrinsic.llvm.LlvmIr.FloatConst;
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
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.vector.IntrinsicFloat8;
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
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

public final class LlvmToBytecodeCompiler {
    private static final AtomicLong KERNEL_ID = new AtomicLong();
    private static final ClassDesc CD_UNSAFE = ClassDesc.of("jdk.internal.misc.Unsafe");
    private static final ClassDesc CD_FORCE_INLINE = ClassDesc.of("jdk.internal.vm.annotation.ForceInline");
    private static final ClassDesc CD_STABLE = ClassDesc.of("jdk.internal.vm.annotation.Stable");
    private static final ClassDesc CD_MATH = ClassDesc.of("java.lang.Math");
    private static final ClassDesc CD_INTEGER = ClassDesc.of("java.lang.Integer");
    private static final ClassDesc CD_LONG = ClassDesc.of("java.lang.Long");
    private static final ClassDesc CD_FLOAT = ClassDesc.of("java.lang.Float");
    private static final ClassDesc CD_DOUBLE = ClassDesc.of("java.lang.Double");
    private static final ClassDesc CD_OBJECT = ConstantDescs.CD_Object;
    private static final ClassDesc CD_ILLEGAL_STATE_EXCEPTION = ClassDesc.of("java.lang.IllegalStateException");
    private static final ClassDesc CD_MH = ClassDesc.of("java.lang.invoke.MethodHandle");
    private static final Path CACHE_DIR = Path.of(System.getProperty("user.home", "."), ".cache", "intrinsic-llvm");
    private static final ThreadLocal<HyperLane.Report> LAST_REPORT =
            ThreadLocal.withInitial(() -> HyperLane.Report.skipped("not run"));
    private static volatile String clangVersion;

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
            int vecMask = vectorCapabilityMask();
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
                IrFunction fn = LlvmIrOptimizer.optimize(findFunction(mod, functionName));
                HyperLane.Result hl = HyperLane.tryVectorize(fn);
                LAST_REPORT.set(hl.report());
                String className = "java/lang/invoke/LlvmKernel$$" + KERNEL_ID.incrementAndGet();
                String pattern = hl.handle().isPresent() ? hl.report().pattern() : null;
                byte[] bytes = emitClass(className, fn, pattern);
                MethodType mt = methodTypeOf(fn);
                saveCacheEntry(depKey, metaKey, deps, bytes, mt, pattern);
                return defineKernel(bytes, functionName, mt, hl.handle().orElse(null));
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

    public static MethodHandle compileIr(String llvmIr, String functionName) {
        return compileIrSpecialized(llvmIr, functionName, Map.of());
    }

    public static MethodHandle compileIrSpecialized(String llvmIr, String functionName, Map<String, IrOperand> constants) {
        IrModule mod = LlvmIrParser.parse(llvmIr);
        IrFunction fn = LlvmIrOptimizer.specializeAndOptimize(findFunction(mod, functionName), constants);
        HyperLane.Result hl = HyperLane.tryVectorize(fn);
        LAST_REPORT.set(hl.report());
        String className = "java/lang/invoke/LlvmKernel$$" + KERNEL_ID.incrementAndGet();
        String pattern = hl.handle().isPresent() ? hl.report().pattern() : null;
        byte[] bytes = emitClass(className, fn, pattern);
        return defineKernel(bytes, functionName, methodTypeOf(fn), hl.handle().orElse(null));
    }

    public static byte[] compileIrBytes(String llvmIr, String functionName) {
        IrModule mod = LlvmIrParser.parse(llvmIr);
        IrFunction fn = LlvmIrOptimizer.optimize(findFunction(mod, functionName));
        String className = "java/lang/invoke/LlvmKernel$$" + KERNEL_ID.incrementAndGet();
        return emitClass(className, fn, null);
    }

    private static MethodHandle tryLoadViaMetaIndex(String metaKey, String functionName, String[] extraFlags, int vecMask) {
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
            if (!hl.isEmpty()) {
                vec = HyperLane.vectorHandleForPattern(hl);
                if (vec == null) {
                    // Pattern not currently vectorized on this JVM; force recompilation.
                    return null;
                }
            }
            MethodType mt = MethodType.fromMethodDescriptorString(sig, null);
            LAST_REPORT.set(hl.isEmpty()
                    ? HyperLane.Report.skipped("loaded from disk cache")
                    : HyperLane.Report.matched(hl));
            return defineKernel(bytes, functionName, mt, vec);
        } catch (NoSuchFileException ignored) {
            return null;
        } catch (IOException | IllegalArgumentException ignored) {
            return null;
        }
    }

    private static void saveCacheEntry(String depKey, String metaKey, List<Path> deps, byte[] bytes, MethodType mt, String pattern) {
        try {
            Files.createDirectories(CACHE_DIR);
            writeAtomically(CACHE_DIR.resolve(depKey + ".hl"), (pattern == null ? "" : pattern).getBytes(StandardCharsets.UTF_8));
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

    private static byte[] emitClass(String internalName, IrFunction fn, String hlPattern) {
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
                        code.getstatic(owner, "VEC", CD_MH);
                        emitLoadAllArgs(code, fn);
                        code.invokevirtual(CD_MH, "invokeExact", mtd);
                        emitReturn(code, fn.returnType());
                    });
                });
            }
        });
    }

    private static void emitLoadAllArgs(CodeBuilder code, IrFunction fn) {
        int slot = 0;
        for (IrParam p : fn.params()) {
            switch (p.type()) {
                case I64, PTR -> code.lload(slot);
                case F32 -> code.fload(slot);
                case F64 -> code.dload(slot);
                default -> code.iload(slot);
            }
            slot += p.type().slotCount();
        }
    }

    private static void loadLongArg(CodeBuilder code, IrFunction fn, int argIndex) {
        int slot = 0;
        for (int i = 0; i < argIndex; i++) slot += fn.params().get(i).type().slotCount();
        code.lload(slot);
    }

    private static void loadIntArg(CodeBuilder code, IrFunction fn, int argIndex) {
        int slot = 0;
        for (int i = 0; i < argIndex; i++) slot += fn.params().get(i).type().slotCount();
        code.iload(slot);
    }

    private static void emitFunction(ClassDesc owner, CodeBuilder code, IrFunction fn) {
        if (fn.blocks().isEmpty()) {
            throw new IllegalArgumentException("Function @" + fn.name() + " has no basic blocks");
        }
        Map<String, Integer> slots = new HashMap<>();
        int nextSlot = 0;

        for (IrParam p : fn.params()) {
            int slot = nextSlot;
            slots.put(p.name(), slot);
            nextSlot += p.type().slotCount();
            if (p.type().isNarrowInt()) {
                code.iload(slot);
                normalizeNarrow(code, p.type());
                code.istore(slot);
            }
        }

        Map<String, IrBlock> blockMap = new LinkedHashMap<>();
        for (IrBlock b : fn.blocks()) {
            blockMap.put(b.label(), b);
            for (IrPhi phi : b.phis()) {
                if (!slots.containsKey(phi.dest())) {
                    slots.put(phi.dest(), nextSlot);
                    nextSlot += phi.type().slotCount();
                }
            }
            for (IrInst inst : b.instructions()) {
                String dest = instDest(inst);
                IrType dt = instType(inst);
                if (dest != null && dt != null && dt != IrType.VOID && !slots.containsKey(dest)) {
                    slots.put(dest, nextSlot);
                    nextSlot += dt.slotCount();
                }
            }
        }

        int[] nextSlotRef = {nextSlot};
        Map<String, Label> labels = new HashMap<>();
        for (IrBlock b : fn.blocks()) {
            labels.put(b.label(), code.newLabel());
        }

        record EdgeSplit(String predLabel, String targetLabel, Label label, List<IrPhi> phis) {}
        List<EdgeSplit> edgeSplits = new ArrayList<>();

        for (IrBlock b : fn.blocks()) {
            code.labelBinding(labels.get(b.label()));
            for (IrInst inst : b.instructions()) {
                emitInst(owner, code, inst, slots, nextSlotRef);
            }
            switch (b.terminator()) {
                case Ret ret -> {
                    if (ret.type() == IrType.VOID || ret.value() == null) {
                        code.return_(TypeKind.VOID);
                    } else {
                        loadOperand(code, ret.value(), slots);
                        emitReturn(code, ret.type());
                    }
                }
                case Unreachable ignored -> {
                    code.new_(CD_ILLEGAL_STATE_EXCEPTION);
                    code.dup();
                    code.loadConstant("Reached LLVM unreachable");
                    code.invokespecial(CD_ILLEGAL_STATE_EXCEPTION, ConstantDescs.INIT_NAME,
                            MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String));
                    code.athrow();
                }
                case Br br -> {
                    IrBlock target = requireBlock(blockMap, br.target(), fn.name());
                    emitPhiCopies(code, b.label(), target.phis(), slots);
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
            }
        }

        for (EdgeSplit split : edgeSplits) {
            code.labelBinding(split.label());
            emitPhiCopies(code, split.predLabel(), split.phis(), slots);
            code.goto_(labels.get(split.targetLabel()));
        }
    }

    private static IrBlock requireBlock(Map<String, IrBlock> blockMap, String target, String fnName) {
        IrBlock block = blockMap.get(target);
        if (block == null) {
            throw new IllegalArgumentException("Missing block target %" + target + " in @" + fnName);
        }
        return block;
    }

    private static void emitPhiCopies(CodeBuilder code, String predLabel, List<IrPhi> phis, Map<String, Integer> slots) {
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
        for (IrOperand val : values) {
            loadOperand(code, val, slots);
        }
        for (int i = matching.size() - 1; i >= 0; i--) {
            IrPhi phi = matching.get(i);
            emitStoreLocal(code, phi.type(), slots.get(phi.dest()));
        }
    }

    private static void emitInst(ClassDesc owner, CodeBuilder code, IrInst inst,
                                 Map<String, Integer> slots, int[] nextSlotRef) {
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
                emitICmp(code, cmp, slots);
                emitStoreLocal(code, IrType.I1, slots.get(cmp.dest()));
            }
            case FCmp cmp -> {
                emitFCmp(code, cmp, slots);
                emitStoreLocal(code, IrType.I1, slots.get(cmp.dest()));
            }
            case Cast c -> {
                loadOperand(code, c.value(), slots);
                emitCast(code, c.op(), c.srcType(), c.dstType());
                emitStoreLocal(code, c.dstType(), slots.get(c.dest()));
            }
            case Select s -> {
                Label isTrue = code.newLabel();
                Label done = code.newLabel();
                loadOperand(code, s.cond(), slots);
                code.ifne(isTrue);
                loadOperand(code, s.falseVal(), slots);
                code.goto_(done);
                code.labelBinding(isTrue);
                loadOperand(code, s.trueVal(), slots);
                code.labelBinding(done);
                emitStoreLocal(code, s.type(), slots.get(s.dest()));
            }
            case Gep g -> {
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
            case Load ld -> emitLoad(owner, code, ld, slots);
            case Store st -> emitStore(owner, code, st, slots);
            case Call call -> emitCall(code, call, slots, nextSlotRef);
        }
    }

    private static void emitLoad(ClassDesc owner, CodeBuilder code, Load ld, Map<String, Integer> slots) {
        code.getstatic(owner, "U", CD_UNSAFE);
        code.aconst_null();
        loadOperand(code, ld.addr(), slots);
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

    private static void emitStore(ClassDesc owner, CodeBuilder code, Store st, Map<String, Integer> slots) {
        code.getstatic(owner, "U", CD_UNSAFE);
        code.aconst_null();
        loadOperand(code, st.addr(), slots);
        loadOperand(code, st.value(), slots);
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
                default -> throw new IllegalArgumentException("Unsupported f32 binop: " + op);
            }
        } else if (type == IrType.F64) {
            switch (op) {
                case "fadd" -> code.dadd();
                case "fsub" -> code.dsub();
                case "fmul" -> code.dmul();
                case "fdiv" -> code.ddiv();
                default -> throw new IllegalArgumentException("Unsupported f64 binop: " + op);
            }
        }
    }

    private static void emitICmp(CodeBuilder code, ICmp cmp, Map<String, Integer> slots) {
        Label isTrue = code.newLabel();
        Label done = code.newLabel();
        loadOperand(code, cmp.lhs(), slots);
        loadOperand(code, cmp.rhs(), slots);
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

    private static void emitCall(CodeBuilder code, Call call, Map<String, Integer> slots, int[] nextSlotRef) {
        String c = call.callee();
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
            case "llvm.sqrt.f32" -> {
                loadOperand(code, call.args().get(0), slots);
                code.f2d();
                code.invokestatic(CD_MATH, "sqrt", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double));
                code.d2f();
            }
            case "llvm.sqrt.f64" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_MATH, "sqrt", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double));
            }
            case "llvm.fabs.f32" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_MATH, "abs", MethodTypeDesc.of(ConstantDescs.CD_float, ConstantDescs.CD_float));
            }
            case "llvm.fabs.f64" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_MATH, "abs", MethodTypeDesc.of(ConstantDescs.CD_double, ConstantDescs.CD_double));
            }
            case "llvm.minnum.f32" -> emitMinMax(code, call, slots, nextSlotRef, false, false, nnan);
            case "llvm.maxnum.f32" -> emitMinMax(code, call, slots, nextSlotRef, true, false, nnan);
            case "llvm.minnum.f64" -> emitMinMax(code, call, slots, nextSlotRef, false, true, nnan);
            case "llvm.maxnum.f64" -> emitMinMax(code, call, slots, nextSlotRef, true, true, nnan);
            case "llvm.ctpop.i32" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_INTEGER, "bitCount", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int));
            }
            case "llvm.ctpop.i64" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_LONG, "bitCount", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_long));
                code.i2l();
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
            case "llvm.cttz.i32" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_INTEGER, "numberOfTrailingZeros", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int));
            }
            case "llvm.cttz.i64" -> {
                loadOperand(code, call.args().get(0), slots);
                code.invokestatic(CD_LONG, "numberOfTrailingZeros", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_long));
                code.i2l();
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
            case "llvm.fminimumnum.f32", "llvm.minimum.f32" -> emitMinMax(code, call, slots, nextSlotRef, false, false, nnan);
            case "llvm.fmaximumnum.f32", "llvm.maximum.f32" -> emitMinMax(code, call, slots, nextSlotRef, true, false, nnan);
            case "llvm.fminimumnum.f64", "llvm.minimum.f64" -> emitMinMax(code, call, slots, nextSlotRef, false, true, nnan);
            case "llvm.fmaximumnum.f64", "llvm.maximum.f64" -> emitMinMax(code, call, slots, nextSlotRef, true, true, nnan);
            default -> throw new IllegalArgumentException("Unsupported LLVM call target: @" + c);
        }
        if (call.dest() != null && call.retType() != IrType.VOID) {
            emitStoreLocal(code, call.retType(), slots.get(call.dest()));
        } else if (call.retType() != IrType.VOID) {
            if (call.retType().isCategory2) code.pop2();
            else code.pop();
        }
    }

    private static void emitMinMax(CodeBuilder code, Call call, Map<String, Integer> slots,
                                   int[] nextSlotRef, boolean isMax, boolean isDouble, boolean nnan) {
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
        switch (op) {
            case Var v -> {
                int slot = slots.get(v.name());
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
            case Gep ignored -> IrType.PTR;
            case Load ld -> ld.type();
            case Store ignored -> IrType.VOID;
            case Call c -> c.retType();
        };
    }

    private static MethodType methodTypeOf(IrFunction fn) {
        Class<?>[] pTypes = new Class<?>[fn.params().size()];
        for (int i = 0; i < pTypes.length; i++) {
            pTypes[i] = javaClass(fn.params().get(i).type());
        }
        return MethodType.methodType(javaClass(fn.returnType()), pTypes);
    }

    private static MethodTypeDesc methodTypeDescOf(IrFunction fn) {
        ClassDesc[] pDescs = new ClassDesc[fn.params().size()];
        for (int i = 0; i < pDescs.length; i++) {
            pDescs[i] = classDesc(fn.params().get(i).type());
        }
        return MethodTypeDesc.of(classDesc(fn.returnType()), pDescs);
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

    private static ClassDesc classDesc(IrType t) {
        return switch (t) {
            case VOID -> ConstantDescs.CD_void;
            case I1, I8, I16, I32 -> ConstantDescs.CD_int;
            case I64, PTR -> ConstantDescs.CD_long;
            case F32 -> ConstantDescs.CD_float;
            case F64 -> ConstantDescs.CD_double;
        };
    }

    private static String metaCacheKey(Path cFile, String source, String fnName, String[] extraFlags, int vecMask) {
        try {
            MessageDigest md = newKeyDigest("hyperlane-v4-meta", fnName, extraFlags, vecMask);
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

    private static String depCacheKey(List<Path> deps, String fnName, String[] extraFlags, int vecMask) {
        try {
            MessageDigest md = newKeyDigest("hyperlane-v4-dep", fnName, extraFlags, vecMask);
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

    private static MessageDigest newKeyDigest(String versionTag, String fnName, String[] extraFlags, int vecMask) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(versionTag.getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update(fnName.getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update(System.getProperty("os.arch", "").getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update(clangVersion().getBytes(StandardCharsets.UTF_8));
        md.update((byte) 0);
        md.update(Integer.toString(vecMask & 0x7F).getBytes(StandardCharsets.UTF_8));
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

    private static int vectorCapabilityMask() {
        int mask = 0;
        if (IntrinsicFloat8.hasVectorizedAdd()) mask |= 1;
        if (IntrinsicFloat8.hasVectorizedSub()) mask |= 2;
        if (IntrinsicFloat8.hasVectorizedMul()) mask |= 4;
        if (IntrinsicFloat8.hasVectorizedMin()) mask |= 8;
        if (IntrinsicFloat8.hasVectorizedMax()) mask |= 16;
        if (IntrinsicFloat8.hasVectorizedFma()) mask |= 32;
        if (IntrinsicFloat8.hasVectorizedSum()) mask |= 64;
        return mask;
    }
}
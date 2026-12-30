/*
 * Copyright (C) 2026 ExodusCoder9
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License version 3
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 */
package intrinsic.llvm;

import intrinsic.bytecode.ContendedPass;
import intrinsic.jvmci.JvmciNativeInstaller;
import intrinsic.llvm.LlvmIr.AtomicOrdering;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.CfgSimplifyPass;
import intrinsic.llvm.pass.CorrelatedValuePropagationPass;
import intrinsic.llvm.pass.DseAndStoreForwardPass;
import intrinsic.llvm.pass.InstCombinePass;
import intrinsic.llvm.pass.JumpThreadingPass;
import intrinsic.llvm.pass.LoopIdiomPass;
import intrinsic.llvm.pass.ReassociatePass;
import intrinsic.llvm.pass.SccpPass;
import intrinsic.llvm.pass.VectorScalarizerPass;
import intrinsic.llvm.pass.VectorScalarizerPass.FunctionState;
import intrinsic.llvm.pass.VectorScalarizerPass.VecType;
import intrinsic.opt.pass.MonomorphizePass;
import intrinsic.vm.HotSpotMetaspace;
import java.lang.classfile.Annotation;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class AuditFixes5RegressionTest {

    private static Set<String> collectDefinedNames(List<IrBlock> blocks, List<IrParam> params) {
        Set<String> defined = new HashSet<>();
        for (IrParam p : params) {
            defined.add(p.name());
        }
        for (IrBlock b : blocks) {
            for (IrPhi phi : b.phis()) {
                defined.add(phi.dest());
            }
            for (IrInst inst : b.instructions()) {
                String d = switch (inst) {
                    case BinOp bo -> bo.dest();
                    case Cast c -> c.dest();
                    case Gep g -> g.dest();
                    case ICmp ic -> ic.dest();
                    case Load ld -> ld.dest();
                    case Select s -> s.dest();
                    default -> null;
                };
                if (d != null) {
                    defined.add(d);
                }
            }
        }
        return defined;
    }

    private static void assertNoDanglingVar(IrOperand op, Set<String> defined) {
        if (op instanceof Var v) {
            assertTrue(defined.contains(v.name()), "Dangling SSA reference: " + v.name());
        }
    }

    private static void assertNoDanglingRefs(List<IrBlock> blocks, List<IrParam> params) {
        Set<String> defined = collectDefinedNames(blocks, params);
        for (IrBlock b : blocks) {
            for (IrPhi phi : b.phis()) {
                for (IrIncoming inc : phi.incomings()) {
                    assertNoDanglingVar(inc.value(), defined);
                }
            }
            for (IrInst inst : b.instructions()) {
                switch (inst) {
                    case BinOp bo -> {
                        assertNoDanglingVar(bo.lhs(), defined);
                        assertNoDanglingVar(bo.rhs(), defined);
                    }
                    case Cast c -> assertNoDanglingVar(c.value(), defined);
                    case Gep g -> {
                        assertNoDanglingVar(g.base(), defined);
                        assertNoDanglingVar(g.index(), defined);
                    }
                    case ICmp ic -> {
                        assertNoDanglingVar(ic.lhs(), defined);
                        assertNoDanglingVar(ic.rhs(), defined);
                    }
                    case Load ld -> assertNoDanglingVar(ld.addr(), defined);
                    case Select s -> {
                        assertNoDanglingVar(s.cond(), defined);
                        assertNoDanglingVar(s.trueVal(), defined);
                        assertNoDanglingVar(s.falseVal(), defined);
                    }
                    case Store st -> {
                        assertNoDanglingVar(st.value(), defined);
                        assertNoDanglingVar(st.addr(), defined);
                    }
                    default -> {
                    }
                }
            }
            switch (b.terminator()) {
                case Ret r -> {
                    if (r.value() != null) {
                        assertNoDanglingVar(r.value(), defined);
                    }
                }
                case CondBr cb -> assertNoDanglingVar(cb.cond(), defined);
                default -> {
                }
            }
        }
    }

    // Fix 1
    @Test
    void dseKeepsStoreWhenAliasingLoadIntervenes() {
        Var p = new Var("%p", IrType.PTR);
        Var q = new Var("%q", IrType.PTR);
        List<IrParam> params = List.of(new IrParam(IrType.PTR, "%p"), new IrParam(IrType.PTR, "%q"));
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Store(IrType.I32, new IntConst(10L, IrType.I32), p),
                new Load("%x", IrType.I32, q),
                new Store(IrType.I32, new IntConst(20L, IrType.I32), p)
        ), new Ret(IrType.I32, new Var("%x", IrType.I32)));

        List<IrBlock> out = DseAndStoreForwardPass.run(List.of(entry), new HashMap<>(), params);
        long storeCount = out.get(0).instructions().stream().filter(i -> i instanceof Store).count();
        assertEquals(2L, storeCount, "First store must not be eliminated across potentially aliasing load");
    }

    // Fix 2a
    @Test
    void instCombineLeavesNoDanglingRefsAtIterationCap() {
        List<IrParam> params = List.of(new IrParam(IrType.I32, "%x"));
        List<IrBlock> blocks = new ArrayList<>();
        List<IrInst> b0Insts = new ArrayList<>();
        List<IrInst> b1Insts = new ArrayList<>();
        // Chain long enough to exceed MAX_ITERATIONS when resolved backward
        b0Insts.add(new BinOp("%u0", "add", IrType.I32, new Var("%v5", IrType.I32), new IntConst(1L, IrType.I32)));
        for (int i = 5; i >= 1; i--) {
            b1Insts.add(new BinOp("%v" + i, "add", IrType.I32, new Var("%v" + (i - 1), IrType.I32), new IntConst(0L, IrType.I32)));
        }
        b1Insts.add(new BinOp("%v0", "add", IrType.I32, new Var("%x", IrType.I32), new IntConst(0L, IrType.I32)));
        blocks.add(new IrBlock("entry", List.of(), b0Insts, new Br("b1")));
        blocks.add(new IrBlock("b1", List.of(), b1Insts, new Ret(IrType.I32, new Var("%u0", IrType.I32))));

        List<IrBlock> out = InstCombinePass.combine(blocks, new HashMap<>());
        assertNoDanglingRefs(out, params);
    }

    // Fix 2b
    @Test
    void cvpLeavesNoDanglingRefsAtIterationCap() {
        List<IrParam> params = List.of(new IrParam(IrType.I32, "%a"), new IrParam(IrType.I32, "%b"));
        List<IrInst> entryInsts = new ArrayList<>();
        entryInsts.add(new ICmp("%cond", "sgt", IrType.I32, new Var("%a", IrType.I32), new IntConst(0L, IrType.I32)));
        // Use %s7 in an earlier block before %s7..%s0 are eliminated in reverse order
        List<IrInst> useInsts = List.of(
                new BinOp("%res", "add", IrType.I32, new Var("%s7", IrType.I32), new IntConst(1L, IrType.I32))
        );
        List<IrInst> defInsts = new ArrayList<>();
        defInsts.add(new ICmp("%ispos", "sgt", IrType.I32, new Var("%a", IrType.I32), new IntConst(-1L, IrType.I32)));
        for (int i = 7; i >= 1; i--) {
            defInsts.add(new Select("%s" + i, IrType.I32, new Var("%ispos", IrType.I1),
                    new Var("%s" + (i - 1), IrType.I32), new Var("%b", IrType.I32)));
        }
        defInsts.add(new Select("%s0", IrType.I32, new Var("%ispos", IrType.I1),
                new IntConst(42L, IrType.I32), new Var("%b", IrType.I32)));
        List<IrBlock> blocks = List.of(
                new IrBlock("entry", List.of(), entryInsts, new CondBr(new Var("%cond", IrType.I1), "use", "exit")),
                new IrBlock("use", List.of(), useInsts, new Ret(IrType.I32, new Var("%res", IrType.I32))),
                new IrBlock("exit", List.of(), defInsts, new Ret(IrType.I32, new Var("%s7", IrType.I32)))
        );

        List<IrBlock> out = CorrelatedValuePropagationPass.run(blocks, new HashMap<>(), params);
        assertNoDanglingRefs(out, params);
    }

    // Fix 2c
    @Test
    void dseLeavesNoDanglingRefsAtIterationCap() {
        List<IrParam> params = List.of(new IrParam(IrType.PTR, "%p"));
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Load("%l0", IrType.I32, new Var("%p", IrType.PTR)),
                new Load("%l1", IrType.I32, new Var("%p", IrType.PTR)),
                new Load("%l2", IrType.I32, new Var("%p", IrType.PTR)),
                new Load("%l3", IrType.I32, new Var("%p", IrType.PTR)),
                new Load("%l4", IrType.I32, new Var("%p", IrType.PTR)),
                new Load("%l5", IrType.I32, new Var("%p", IrType.PTR))
        ), new Ret(IrType.I32, new Var("%l5", IrType.I32)));
        IrBlock use = new IrBlock("use", List.of(), List.of(
                new BinOp("%r", "add", IrType.I32, new Var("%l5", IrType.I32), new Var("%l4", IrType.I32))
        ), new Ret(IrType.I32, new Var("%r", IrType.I32)));
        List<IrBlock> out = DseAndStoreForwardPass.run(List.of(entry, use), new HashMap<>(), params);
        assertNoDanglingRefs(out, params);
    }

    // Fixes 3 and 8
    @Test
    void hotSpotMetaspaceReadableBytesChecksBoundariesExactly() throws Exception {
        Method inRanges = HotSpotMetaspace.class.getDeclaredMethod("inReadableRanges", long[].class, long.class, long.class);
        inRanges.setAccessible(true);
        long[] ranges = new long[]{0x1000L, 0x2000L};

        assertTrue((boolean) inRanges.invoke(null, ranges, 0x1FFFL, 1L));
        assertFalse((boolean) inRanges.invoke(null, ranges, 0x1FFFL, 2L));
        assertTrue((boolean) inRanges.invoke(null, ranges, 0x1FFEL, 2L));
        assertFalse((boolean) inRanges.invoke(null, ranges, 0x1FFEL, 8L));
        assertFalse((boolean) inRanges.invoke(null, ranges, 0x2000L, 1L));
        assertFalse((boolean) inRanges.invoke(null, ranges, 0x1000L, 0L));

        Method isReadableBytes = HotSpotMetaspace.class.getDeclaredMethod("isReadableBytes", long.class, long.class);
        isReadableBytes.setAccessible(true);
        assertFalse((boolean) isReadableBytes.invoke(null, 0L, 1L));
        assertFalse((boolean) isReadableBytes.invoke(null, -1L, 2L));

        Method cpSymbol = HotSpotMetaspace.class.getDeclaredMethod("constantPoolSymbol", long.class, int.class);
        cpSymbol.setAccessible(true);
        assertNull(cpSymbol.invoke(null, 0L, 1));
    }

    // Fixes 4 and 11
    @Test
    void jvmciNativeInstallerFlagCheckAndErrorPropagation() throws Exception {
        Method flagCheck = JvmciNativeInstaller.class.getDeclaredMethod("isEnableJvmciFlagTrue");
        flagCheck.setAccessible(true);
        Object flagVal = flagCheck.invoke(null);
        assertInstanceOf(Boolean.class, flagVal);

        if (!JvmciNativeInstaller.isAvailable()) {
            Method target = AuditFixes5RegressionTest.class.getDeclaredMethod("dummyTarget", int.class);
            String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
            String arch = System.getProperty("os.arch", "").toLowerCase(java.util.Locale.ROOT);
            boolean linuxX64 = os.contains("linux") && (arch.equals("amd64") || arch.equals("x86_64"));
            Class<? extends Throwable> expected = linuxX64 ? IllegalStateException.class : UnsupportedOperationException.class;
            assertThrows(expected, () ->
                    JvmciNativeInstaller.installC("int f(int x) { return x; }", "f", target));
        }

        // Verify source does not silently return 0L on installCodeBytes failure or pass -fPIC on Windows
        String src = Files.readString(Path.of("src/main/java/intrinsic/jvmci/JvmciNativeInstaller.java"));
        assertFalse(src.contains("JVMCI install failed for"));
        assertTrue(src.contains("if (!windows)"));
        assertTrue(src.contains("args[i] = -1;"));
    }

    @SuppressWarnings("unused")
    private static int dummyTarget(int x) {
        return x;
    }

    // Fix 5
    @Test
    void intrinsicBootstrapGuardsVectorAndEvalSeparately() throws Exception {
        String src = Files.readString(Path.of("src/main/java/intrinsic/Intrinsic.java"));
        assertFalse(src.contains("!anyLoaded(selfLoader, allVectorClasses) && !anyLoaded(selfLoader, BOOTSTRAP_EVAL_CLASSES)"));
        assertFalse(src.contains("!allLoaded(selfLoader, allVectorClasses) && !allLoaded(selfLoader, BOOTSTRAP_EVAL_CLASSES)"));
        assertTrue(src.contains("if (!allLoaded(selfLoader, BOOTSTRAP_EVAL_CLASSES))"));
        assertTrue(src.contains("if (!allLoaded(selfLoader, allVectorClasses))"));
    }

    // Fix 6
    @Test
    void sccpDoesNotCreateCyclicSubstOnDeadPhiCycle() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(), new Br("loop"));
        IrBlock loop = new IrBlock("loop", List.of(
                new IrPhi("%a", IrType.I32, List.of(
                        new IrIncoming(new Var("%b", IrType.I32), "entry"),
                        new IrIncoming(new Var("%b", IrType.I32), "dead")
                )),
                new IrPhi("%b", IrType.I32, List.of(
                        new IrIncoming(new Var("%a", IrType.I32), "entry"),
                        new IrIncoming(new Var("%a", IrType.I32), "dead")
                ))
        ), List.of(), new Ret(IrType.I32, new Var("%a", IrType.I32)));
        IrBlock dead = new IrBlock("dead", List.of(), List.of(), new Br("loop"));

        Map<String, IrOperand> subst = new HashMap<>();
        SccpPass.run(List.of(entry, loop, dead), List.of(), subst);
        boolean cyclic = subst.get("%a") instanceof Var va && va.name().equals("%b")
                && subst.get("%b") instanceof Var vb && vb.name().equals("%a");
        assertFalse(cyclic, "SCCP must not emit cyclic %a <-> %b substitutions");
    }

    // Fix 7
    @Test
    void cfgSimplifyDetectsDownstreamPhiCycle() {
        IrBlock b = new IrBlock("b", List.of(
                new IrPhi("%start", IrType.I32, List.of(new IrIncoming(new Var("%a", IrType.I32), "p"))),
                new IrPhi("%a", IrType.I32, List.of(new IrIncoming(new Var("%b", IrType.I32), "p"))),
                new IrPhi("%b", IrType.I32, List.of(new IrIncoming(new Var("%a", IrType.I32), "p")))
        ), List.of(), new Ret(IrType.I32, new Var("%start", IrType.I32)));

        Map<String, IrOperand> subst = new HashMap<>();
        List<IrBlock> out = CfgSimplifyPass.collapseSinglePhis(List.of(b), subst);
        assertFalse(subst.containsKey("%start"), "start must not be substituted into downstream phi cycle");
        assertTrue(out.get(0).phis().stream().anyMatch(p -> p.dest().equals("%start")));
    }

    // Fix 9
    @Test
    void reassociateKeepsRootWhenSubstIsNull() {
        List<IrParam> params = List.of(new IrParam(IrType.I32, "%x"));
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new BinOp("%t1", "add", IrType.I32, new Var("%x", IrType.I32), new IntConst(0L, IrType.I32)),
                new BinOp("%root", "add", IrType.I32, new Var("%t1", IrType.I32), new IntConst(0L, IrType.I32))
        ), new Ret(IrType.I32, new Var("%root", IrType.I32)));

        List<IrBlock> out = ReassociatePass.reassociate(List.of(entry), params, null);
        assertNoDanglingRefs(out, params);
    }

    // Fix 10
    @Test
    void loopIdiomRejectsPointerType() {
        IrBlock pre = new IrBlock("pre", List.of(), List.of(), new Br("loop"));
        IrBlock loop = new IrBlock("loop", List.of(
                new IrPhi("%xp", IrType.PTR, List.of(
                        new IrIncoming(new Var("%x0", IrType.PTR), "pre"),
                        new IrIncoming(new Var("%xn", IrType.PTR), "loop")
                )),
                new IrPhi("%cp", IrType.I32, List.of(
                        new IrIncoming(new IntConst(0L, IrType.I32), "pre"),
                        new IrIncoming(new Var("%cn", IrType.I32), "loop")
                ))
        ), List.of(
                new BinOp("%xm1", "sub", IrType.PTR, new Var("%xp", IrType.PTR), new IntConst(1L, IrType.PTR)),
                new BinOp("%xn", "and", IrType.PTR, new Var("%xp", IrType.PTR), new Var("%xm1", IrType.PTR)),
                new BinOp("%cn", "add", IrType.I32, new Var("%cp", IrType.I32), new IntConst(1L, IrType.I32)),
                new ICmp("%cmp", "ne", IrType.PTR, new Var("%xn", IrType.PTR), new IntConst(0L, IrType.PTR))
        ), new CondBr(new Var("%cmp", IrType.I1), "loop", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new Var("%cn", IrType.I32)));

        List<IrBlock> out = LoopIdiomPass.recognizeLoopIdioms(List.of(pre, loop, exit), new HashMap<>());
        assertEquals(List.of(pre, loop, exit), out);
    }

    // Fix 12
    @Test
    void contendedPassAvoidsDuplicateAcrossVisibleAndInvisible() {
        ClassDesc selfCd = ClassDesc.of("intrinsic.test.DupContended");
        ClassDesc jdkContended = ClassDesc.of("jdk.internal.vm.annotation.Contended");
        ClassDesc intrinsicContended = ClassDesc.of("intrinsic.annotation.Contended");
        byte[] input = ClassFile.of().build(selfCd, cb -> {
            cb.withSuperclass(ConstantDescs.CD_Object);
            cb.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(jdkContended)));
            cb.with(RuntimeInvisibleAnnotationsAttribute.of(Annotation.of(intrinsicContended)));
            cb.withField("f", ConstantDescs.CD_int, fb -> {
                fb.with(RuntimeInvisibleAnnotationsAttribute.of(Annotation.of(jdkContended)));
                fb.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(intrinsicContended)));
            });
        });

        byte[] transformed = ContendedPass.transform(input).orElseThrow();
        ClassModel cm = ClassFile.of().parse(transformed);
        assertEquals(1, countJdkContended(cm.attributes()));
        FieldModel field = cm.fields().stream().filter(f -> f.fieldName().equalsString("f")).findFirst().orElseThrow();
        assertEquals(1, countJdkContended(field.attributes()));
    }

    private static int countJdkContended(List<java.lang.classfile.Attribute<?>> attrs) {
        int count = 0;
        String target = "Ljdk/internal/vm/annotation/Contended;";
        for (var a : attrs) {
            if (a instanceof RuntimeVisibleAnnotationsAttribute rvaa) {
                for (Annotation ann : rvaa.annotations()) {
                    if (target.equals(ann.classSymbol().descriptorString())) {
                        count++;
                    }
                }
            } else if (a instanceof RuntimeInvisibleAnnotationsAttribute riaa) {
                for (Annotation ann : riaa.annotations()) {
                    if (target.equals(ann.classSymbol().descriptorString())) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    // Fix 13
    @Test
    void cvpInstTypeReturnsPtrForGep() throws Exception {
        Method instType = CorrelatedValuePropagationPass.class.getDeclaredMethod("instType", IrInst.class);
        instType.setAccessible(true);
        Gep gep = new Gep("%g", 4, new Var("%p", IrType.PTR), new IntConst(1L, IrType.I64));
        assertEquals(IrType.PTR, instType.invoke(null, gep));
    }

    // Fix 14
    @Test
    void jumpThreadingEvaluatesPhisSimultaneously() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new ICmp("%eq", "eq", IrType.I32, new Var("%k", IrType.I32), new IntConst(1L, IrType.I32))
        ), new CondBr(new Var("%eq", IrType.I1), "b", "exit"));
        IrBlock b = new IrBlock("b", List.of(
                new IrPhi("%p1", IrType.I32, List.of(new IrIncoming(new IntConst(10L, IrType.I32), "entry"))),
                new IrPhi("%p2", IrType.I32, List.of(new IrIncoming(new Var("%p1", IrType.I32), "entry")))
        ), List.of(
                new ICmp("%c", "eq", IrType.I32, new Var("%p2", IrType.I32), new IntConst(10L, IrType.I32))
        ), new CondBr(new Var("%c", IrType.I1), "t", "exit"));
        IrBlock t = new IrBlock("t", List.of(), List.of(), new Ret(IrType.I32, new IntConst(1L, IrType.I32)));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new IntConst(0L, IrType.I32)));

        List<IrBlock> out = JumpThreadingPass.threadJumps(List.of(entry, b, t, exit), new HashMap<>());
        assertNotNull(out);
        // %p2 must not have been folded via %p1 = 10 during snapshot evaluation
        IrBlock entryOut = out.get(0);
        if (entryOut.terminator() instanceof CondBr cb) {
            assertEquals("b", cb.trueTarget());
        }
    }

    // Fix 15
    @Test
    void resolveMethodFlagsHasNoUnreachableFallbackBlock() throws Exception {
        String src = Files.readString(Path.of("src/main/java/intrinsic/vm/HotSpotMetaspace.java"));
        assertFalse(src.contains("Offset is known from VMStructs; do not scan arbitrary offsets"));
        assertFalse(src.contains("JDK 25-28 default"));
    }

    // Fix 16
    @Test
    void nativeBootstrapSweepSkipsLivePidAndDeletesDeadPid(@TempDir Path dir) throws Exception {
        long livePid = ProcessHandle.current().pid();
        long deadPid = 999_999_999L;
        Path liveFile = dir.resolve("libintrinsic.so.loader-" + livePid + "-100");
        Path deadFile = dir.resolve("libintrinsic.so.loader-" + deadPid + "-200");
        Files.writeString(liveFile, "live");
        Files.writeString(deadFile, "dead");
        // Set live file mtime to now so current-pid age filter also keeps it
        Class<?> nbClass = Class.forName("intrinsic.NativeBootstrap");
        Method sweep = nbClass.getDeclaredMethod("sweepOldLoaderCopies", Path.class, String.class, String.class);
        sweep.setAccessible(true);
        sweep.invoke(null, dir, "libintrinsic.so", "exclude");

        assertTrue(Files.exists(liveFile));
        assertFalse(Files.exists(deadFile));

        String src = Files.readString(Path.of("src/main/java/intrinsic/NativeBootstrap.java"));
        assertTrue(src.contains("lastFailureCause = null;"));
    }

    // Fix 17
    @Test
    void monomorphizeSameBlockRejectsInvertedRange() throws Exception {
        Method sameBlock = MonomorphizePass.class.getDeclaredMethod("sameBlock", int[].class, int.class, int.class);
        sameBlock.setAccessible(true);
        assertFalse((boolean) sameBlock.invoke(null, new int[]{0, 0, 0}, 2, 1));
        assertTrue((boolean) sameBlock.invoke(null, new int[]{0, 0, 0}, 1, 2));
    }

    // Fix 18
    @Test
    void hyperLaneWrapCachedHandleWrapsAdaptiveKernels() {
        MethodHandle raw = HyperLane.vectorHandleForPattern("sum");
        if (raw == null) {
            return;
        }
        MethodHandle wrapped = HyperLane.wrapCachedHandle("sum", raw, false, "audit-fix-18");
        assertNotNull(wrapped);
        assertNotSame(raw, wrapped);
        assertEquals(raw.type(), wrapped.type());
    }

    // Fix 19
    @Test
    void vectorScalarizerBailsOutOnI1MemoryOps() {
        VecType i1Vec = new VecType(4, IrType.I1);
        FunctionState state = new FunctionState();
        List<IrInst> out = new ArrayList<>();
        assertThrows(UnsupportedOperationException.class, () ->
                VectorScalarizerPass.scalarizeLoad("%v", i1Vec, new Var("%p", IrType.PTR), false, AtomicOrdering.NONE, 0, state, out));
        assertTrue(out.isEmpty());
        assertNull(state.lookupVecLanes("%v"));

        IrOperand[] lanes = new IrOperand[]{
                new IntConst(1L, IrType.I1),
                new IntConst(0L, IrType.I1),
                new IntConst(1L, IrType.I1),
                new IntConst(0L, IrType.I1)
        };
        assertThrows(UnsupportedOperationException.class, () ->
                VectorScalarizerPass.scalarizeStore(i1Vec, lanes, new Var("%p", IrType.PTR), false, AtomicOrdering.NONE, 0, state, out));
        assertTrue(out.isEmpty());

        String irLoad = """
                define void @f(ptr %p) {
                entry:
                  %v = load <4 x i1>, ptr %p
                  ret void
                }
                """;
        assertThrows(IllegalArgumentException.class, () -> LlvmIrParser.parse(irLoad));

        String irStore = """
                define void @f(ptr %p) {
                entry:
                  store <4 x i1> zeroinitializer, ptr %p
                  ret void
                }
                """;
        assertThrows(IllegalArgumentException.class, () -> LlvmIrParser.parse(irStore));
    }
}

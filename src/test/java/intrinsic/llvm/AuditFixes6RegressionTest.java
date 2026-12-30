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

import intrinsic.Intrinsic;
import intrinsic.bytecode.ContendedPass;
import intrinsic.jvmci.JvmciNativeInstaller;
import intrinsic.llvm.LlvmIr.AtomicOrdering;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FCmp;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.OpFlags;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.CorrelatedValuePropagationPass;
import intrinsic.llvm.pass.EarlyCsePass;
import intrinsic.llvm.pass.FoldAndPropagatePass;
import intrinsic.llvm.pass.IndVarSimplifyPass;
import intrinsic.llvm.pass.VectorScalarizerPass;
import intrinsic.opt.pass.MonomorphizePass;
import intrinsic.opt.pass.ScalarReplacePass;
import intrinsic.stable.StableFloat;
import intrinsic.stable.StableFloatArray;
import intrinsic.vector.VectorKernelGenerator;
import intrinsic.vm.HotSpotMetaspace;
import intrinsic.vm.HotSpotVmStructs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.classfile.Annotation;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class AuditFixes6RegressionTest {

    // Fix 1
    public static int redirectTarget(int x) {
        return x + 1;
    }

    @Test
    void hiddenClassStrongLinkAndRedirectRetention() throws Exception {
        Field strongLink = Intrinsic.class.getDeclaredField("STRONG_LOADER_LINK");
        strongLink.setAccessible(true);
        assertEquals(4, strongLink.getInt(null));

        Field retained = HotSpotMetaspace.class.getDeclaredField("RETAINED_REDIRECT_OBJECTS");
        retained.setAccessible(true);
        assertNotNull(retained.get(null));

        if (!HotSpotMetaspace.isAvailable()) {
            return;
        }
        ClassDesc ownerCd = ClassDesc.of("intrinsic.llvm.AuditFixes6RedirectImpl");
        byte[] bytes = ClassFile.of().build(ownerCd, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withSuperclass(ConstantDescs.CD_Object);
            cb.withMethod("replacement", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, mb -> mb.withCode(code -> {
                        code.iload(0);
                        code.iconst_2();
                        code.iadd();
                        code.ireturn();
                    }));
        });
        MethodHandles.Lookup lookup = Intrinsic.definePrivilegedHiddenClass(AuditFixes6RegressionTest.class, bytes);
        assertNotNull(lookup);
        Class<?> hidden = lookup.lookupClass();
        Method repl = hidden.getDeclaredMethod("replacement", int.class);
        Method target = AuditFixes6RegressionTest.class.getDeclaredMethod("redirectTarget", int.class);
        HotSpotMetaspace.redirectMethod(target, repl);
        @SuppressWarnings("unchecked")
        Set<Object> set = (Set<Object>) retained.get(null);
        assertTrue(set.contains(repl));
        assertTrue(set.contains(hidden));
    }

    // Fix 2
    @Test
    void unsignedShiftComparisonsRejectNegativeCounts() {
        assertNull(FoldAndPropagatePass.tryFoldBinOp("shl", IrType.I64, new IntConst(1L, IrType.I64), new IntConst(-1L, IrType.I64), 0));
        assertNull(FoldAndPropagatePass.tryFoldBinOp("lshr", IrType.I64, new IntConst(-1L, IrType.I64), new IntConst(-1L, IrType.I64), 0));
        assertNull(FoldAndPropagatePass.tryFoldBinOp("ashr", IrType.I64, new IntConst(-1L, IrType.I64), new IntConst(-1L, IrType.I64), 0));

        List<IrBlock> blocks = List.of(new IrBlock("entry", List.of(), List.of(
                new BinOp("%s", "lshr", IrType.I64, new Var("%x", IrType.I64), new IntConst(-1L, IrType.I64)),
                new ICmp("%c", "ult", IrType.I64, new Var("%s", IrType.I64), new IntConst(2L, IrType.I64))
        ), new Ret(IrType.I1, new Var("%c", IrType.I1))));
        List<IrBlock> afterCvp = CorrelatedValuePropagationPass.run(blocks, new HashMap<>(), List.of(new IrParam(IrType.I64, "%x")));
        assertTrue(afterCvp.get(0).terminator() instanceof Ret r && r.value() instanceof Var,
                "CVP must not prove unsigned shift by -1L produces value < 2");
    }

    // Fix 3
    @Test
    void indVarSimplifyRequiresNswForSignedLatchComparison() {
        IrBlock pre = new IrBlock("pre", List.of(), List.of(), new Br("loop"));
        IrBlock loopNuwOnly = new IrBlock("loop",
                List.of(new IrPhi("%i", IrType.I32, List.of(
                        new IrIncoming(new IntConst(0L, IrType.I32), "pre"),
                        new IrIncoming(new Var("%inext", IrType.I32), "loop")))),
                List.of(
                        new LlvmIr.Cast("%ix", "zext", IrType.I32, new Var("%i", IrType.I32), IrType.I64),
                        new BinOp("%inext", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1L, IrType.I32), OpFlags.NUW),
                        new ICmp("%cond", "slt", IrType.I32, new Var("%inext", IrType.I32), new Var("%n", IrType.I32))
                ),
                new CondBr(new Var("%cond", IrType.I1), "loop", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.VOID, null));
        List<IrParam> params = List.of(new IrParam(IrType.I32, "%n"));

        List<IrBlock> outNuw = IndVarSimplifyPass.simplify(List.of(pre, loopNuwOnly, exit), params, new HashMap<>());
        assertEquals(IrType.I32, outNuw.get(1).phis().get(0).type());

        IrBlock loopNsw = new IrBlock("loop",
                loopNuwOnly.phis(),
                List.of(
                        new LlvmIr.Cast("%ix", "zext", IrType.I32, new Var("%i", IrType.I32), IrType.I64),
                        new BinOp("%inext", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1L, IrType.I32), OpFlags.NSW),
                        new ICmp("%cond", "slt", IrType.I32, new Var("%inext", IrType.I32), new Var("%n", IrType.I32))
                ),
                new CondBr(new Var("%cond", IrType.I1), "loop", "exit"));

        List<IrBlock> outNsw = IndVarSimplifyPass.simplify(List.of(pre, loopNsw, exit), params, new HashMap<>());
        assertEquals(IrType.I64, outNsw.get(1).phis().get(0).type());
    }

    // Fix 4
    @Test
    void slpVectorizerRejectsMismatchedCompareElementType() throws Exception {
        Method allICmp = SlpVectorizer.class.getDeclaredMethod("allICmpSamePred",
                IrInst[].class, VectorKernelGenerator.ElementType.class);
        Method allFCmp = SlpVectorizer.class.getDeclaredMethod("allFCmpSamePred",
                IrInst[].class, VectorKernelGenerator.ElementType.class);
        allICmp.setAccessible(true);
        allFCmp.setAccessible(true);

        IrInst[] i32Cmps = new IrInst[]{
                new ICmp("%c0", "slt", IrType.I32, new Var("%a0", IrType.I32), new IntConst(0L, IrType.I32)),
                new ICmp("%c1", "slt", IrType.I32, new Var("%a1", IrType.I32), new IntConst(0L, IrType.I32))
        };
        assertFalse((boolean) allICmp.invoke(null, i32Cmps, VectorKernelGenerator.ElementType.F32));
        assertTrue((boolean) allICmp.invoke(null, i32Cmps, VectorKernelGenerator.ElementType.I32));

        IrInst[] f32Cmps = new IrInst[]{
                new FCmp("%c0", "olt", IrType.F32, new Var("%a0", IrType.F32), new Var("%b0", IrType.F32)),
                new FCmp("%c1", "olt", IrType.F32, new Var("%a1", IrType.F32), new Var("%b1", IrType.F32))
        };
        assertFalse((boolean) allFCmp.invoke(null, f32Cmps, VectorKernelGenerator.ElementType.F64));
        assertTrue((boolean) allFCmp.invoke(null, f32Cmps, VectorKernelGenerator.ElementType.F32));
    }

    // Fix 5
    @Test
    void heapAddrBasePreservesNullabilityOnPhiAndSelect() throws Throwable {
        String selectIr = """
                define i32 @select_null_gep(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  %m = select i1 %flag, ptr null, ptr %gep
                  %isNull = icmp eq ptr %m, null
                  %r = zext i1 %isNull to i32
                  ret i32 %r
                }
                """;
        IrFunction selectFn = LlvmIrParser.parse(selectIr).functions().get(0);
        List<IrParam> heapParams = List.of(
                new IrParam(IrType.PTR, "%a", false, "[I"),
                new IrParam(IrType.I32, "%pickNull"));
        IrFunction heapSelectFn = new IrFunction(selectFn.name(), selectFn.returnType(), heapParams, selectFn.blocks());
        MethodHandle selectMh = LlvmToBytecodeCompiler.compileIrModule(new LlvmIr.IrModule(List.of(heapSelectFn)), "select_null_gep");
        int[] data = new int[]{1, 2, 3, 4};
        assertEquals(1, (int) selectMh.invoke(data, 1));
        assertEquals(0, (int) selectMh.invoke(data, 0));

        String phiIr = """
                define i32 @phi_null_gep(ptr %a, i32 %pickNull) {
                entry:
                  %gep = getelementptr inbounds i32, ptr %a, i64 1
                  %flag = icmp ne i32 %pickNull, 0
                  br i1 %flag, label %then, label %else
                then:
                  br label %merge
                else:
                  br label %merge
                merge:
                  %m = phi ptr [ null, %then ], [ %gep, %else ]
                  %isNull = icmp eq ptr %m, null
                  %r = zext i1 %isNull to i32
                  ret i32 %r
                }
                """;
        IrFunction phiFn = LlvmIrParser.parse(phiIr).functions().get(0);
        IrFunction heapPhiFn = new IrFunction(phiFn.name(), phiFn.returnType(), heapParams, phiFn.blocks());
        MethodHandle phiMh = LlvmToBytecodeCompiler.compileIrModule(new LlvmIr.IrModule(List.of(heapPhiFn)), "phi_null_gep");
        assertEquals(1, (int) phiMh.invoke(data, 1));
        assertEquals(0, (int) phiMh.invoke(data, 0));
    }

    // Fix 6
    static final class WithClinit {
        static int initCount = 1;
        final int v;
        WithClinit(int v) { this.v = v; }
    }

    static final class WithoutClinit {
        final int v;
        WithoutClinit(int v) { this.v = v; }
    }

    @Test
    void scalarReplacePassRejectsClassWithClinit() throws Exception {
        Method hasClinit = ScalarReplacePass.class.getDeclaredMethod("hasClassInitializerInHierarchy", Class.class, String.class);
        hasClinit.setAccessible(true);
        assertTrue((boolean) hasClinit.invoke(null, AuditFixes6RegressionTest.class, WithClinit.class.getName().replace('.', '/')));
        assertFalse((boolean) hasClinit.invoke(null, AuditFixes6RegressionTest.class, WithoutClinit.class.getName().replace('.', '/')));
    }

    // Fix 7
    public static int sampleIntMethod(int x) {
        return x + 1;
    }

    @Test
    void optimizeMethodRejectsReturnTypeMismatch() {
        MethodType wrongType = MethodType.methodType(long.class, int.class);
        assertThrows(IllegalArgumentException.class, () ->
                Intrinsic.optimizeMethod(MethodHandles.lookup(), AuditFixes6RegressionTest.class, "sampleIntMethod", wrongType));
    }

    // Fix 8
    @Test
    void contendedPassPromotesInvisibleToVisibleAndOmitsEmptyInvisibleAttr() {
        ClassDesc selfCd = ClassDesc.of("intrinsic.test.PromoteContended");
        ClassDesc intrinsicContended = ClassDesc.of("intrinsic.annotation.Contended");
        byte[] input = ClassFile.of().build(selfCd, cb -> {
            cb.withSuperclass(ConstantDescs.CD_Object);
            cb.with(RuntimeInvisibleAnnotationsAttribute.of(Annotation.of(intrinsicContended)));
            cb.withField("f", ConstantDescs.CD_int, fb ->
                    fb.with(RuntimeInvisibleAnnotationsAttribute.of(Annotation.of(intrinsicContended))));
        });
        byte[] transformed = ContendedPass.transform(input).orElseThrow();
        ClassModel cm = ClassFile.of().parse(transformed);
        assertTrue(cm.findAttribute(Attributes.runtimeInvisibleAnnotations()).isEmpty());
        assertTrue(cm.findAttribute(Attributes.runtimeVisibleAnnotations())
                .map(a -> a.annotations().stream().anyMatch(ann ->
                        ann.classSymbol().descriptorString().equals("Ljdk/internal/vm/annotation/Contended;")))
                .orElse(false));
        FieldModel f = cm.fields().stream().filter(field -> field.fieldName().equalsString("f")).findFirst().orElseThrow();
        assertTrue(f.findAttribute(Attributes.runtimeInvisibleAnnotations()).isEmpty());
        assertTrue(f.findAttribute(Attributes.runtimeVisibleAnnotations())
                .map(a -> a.annotations().stream().anyMatch(ann ->
                        ann.classSymbol().descriptorString().equals("Ljdk/internal/vm/annotation/Contended;")))
                .orElse(false));
    }

    // Fix 9
    public static class PublicTarget {
        public void pub() {}
        void pkg() {}
    }

    static class PackageTarget {
        public void pub() {}
    }

    @Test
    void monomorphizePassRequiresPublicClassesMethodsAndNonHidden() throws Exception {
        Method classAcc = MonomorphizePass.class.getDeclaredMethod("isAccessibleFromOwnerPackage", Class.class, Class.class);
        Method methodAcc = MonomorphizePass.class.getDeclaredMethod("isMethodAccessibleFromOwnerPackage", Class.class, Class.class, Method.class);
        classAcc.setAccessible(true);
        methodAcc.setAccessible(true);

        assertTrue((boolean) classAcc.invoke(null, AuditFixes6RegressionTest.class, PublicTarget.class));
        assertFalse((boolean) classAcc.invoke(null, AuditFixes6RegressionTest.class, PackageTarget.class));

        ClassDesc hiddenCd = ClassDesc.of("intrinsic.llvm.HiddenMonoTarget");
        byte[] hiddenBytes = ClassFile.of().build(hiddenCd, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withSuperclass(ConstantDescs.CD_Object);
        });
        Class<?> hidden = MethodHandles.lookup().defineHiddenClass(hiddenBytes, true).lookupClass();
        assertFalse((boolean) classAcc.invoke(null, AuditFixes6RegressionTest.class, hidden));

        Method pubM = PublicTarget.class.getDeclaredMethod("pub");
        Method pkgM = PublicTarget.class.getDeclaredMethod("pkg");
        assertTrue((boolean) methodAcc.invoke(null, AuditFixes6RegressionTest.class, PublicTarget.class, pubM));
        assertFalse((boolean) methodAcc.invoke(null, AuditFixes6RegressionTest.class, PublicTarget.class, pkgM));
    }

    // Fix 10
    @Test
    void nativeBootstrapWritesSha256SidecarAtomically(@TempDir Path tempDir) throws Exception {
        Class<?> nb = Class.forName("intrinsic.NativeBootstrap");
        Method compile = nb.getDeclaredMethod("compileFromSource", Path.class, String.class, String.class, String.class);
        compile.setAccessible(true);
        Path built = (Path) compile.invoke(null, tempDir, "linux-x86_64", "libintrinsic_bootstrap.so", "linux");
        if (built != null) {
            assertTrue(Files.isRegularFile(built));
            Path sidecar = tempDir.resolve(built.getFileName().toString() + ".sha256");
            assertTrue(Files.isRegularFile(sidecar));
            assertEquals(64, Files.readString(sidecar).trim().length());
            try (var stream = Files.list(tempDir)) {
                assertFalse(stream.anyMatch(p -> p.getFileName().toString().endsWith(".tmp")));
            }
        }
    }

    // Fix 11
    @Test
    void hotSpotVmStructsHandlesHighBitAddressesAndValidatesFlagOffsets() throws Exception {
        Class<?> rangeCls = Class.forName("intrinsic.vm.HotSpotVmStructs$MemoryRange");
        var ctor = rangeCls.getDeclaredConstructor(long.class, long.class);
        ctor.setAccessible(true);
        Object highRange = ctor.newInstance(0xFFFF_8000_0000_0000L, 0xFFFF_8000_0000_1000L);
        Method inReadable = HotSpotVmStructs.class.getDeclaredMethod("inReadableRange", List.class, long.class, long.class);
        inReadable.setAccessible(true);
        assertTrue((boolean) inReadable.invoke(null, List.of(highRange), 0xFFFF_8000_0000_0100L, 16L));
        assertFalse((boolean) inReadable.invoke(null, List.of(highRange), 0L, 16L));
        assertFalse((boolean) inReadable.invoke(null, List.of(highRange), 0xFFFF_8000_0000_0FF8L, 16L));
    }

    // Fix 12
    @Test
    void hyperLaneBalanceExprMemoizesSharedDag() {
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(3), () -> {
            Class<?> exprClass = intrinsic.vector.ExprNode.class;
            intrinsic.vector.ExprNode cur = intrinsic.vector.ExprNode.load(0);
            for (int i = 0; i < 26; i++) {
                cur = intrinsic.vector.ExprNode.binary(VectorKernelGenerator.EXPR_ADD, cur, cur);
            }
            Method balance = HyperLane.class.getDeclaredMethod("balanceExpr", Object.class, Class.class, boolean.class, boolean.class);
            balance.setAccessible(true);
            Object out = balance.invoke(null, cur, exprClass, false, false);
            assertNotNull(out);
        });
    }

    // Fix 13
    @Test
    void hyperLaneTryIfConvertDiamondLoopRewritesExitPhis() throws Exception {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(), new Br("header"));
        IrBlock header = new IrBlock("header",
                List.of(new IrPhi("%i", IrType.I32, List.of(
                        new IrIncoming(new IntConst(0L, IrType.I32), "entry"),
                        new IrIncoming(new Var("%inext", IrType.I32), "merge")))),
                List.of(new ICmp("%selcond", "slt", IrType.I32, new Var("%i", IrType.I32), new IntConst(5L, IrType.I32))),
                new CondBr(new Var("%selcond", IrType.I1), "then", "else"));
        IrBlock thenBlk = new IrBlock("then", List.of(), List.of(), new Br("merge"));
        IrBlock elseBlk = new IrBlock("else", List.of(), List.of(), new Br("merge"));
        IrBlock merge = new IrBlock("merge",
                List.of(new IrPhi("%v", IrType.I32, List.of(
                        new IrIncoming(new IntConst(1L, IrType.I32), "then"),
                        new IrIncoming(new IntConst(2L, IrType.I32), "else")))),
                List.of(
                        new BinOp("%inext", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1L, IrType.I32)),
                        new ICmp("%lcond", "slt", IrType.I32, new Var("%inext", IrType.I32), new Var("%n", IrType.I32))
                ),
                new CondBr(new Var("%lcond", IrType.I1), "header", "exit"));
        IrBlock exit = new IrBlock("exit",
                List.of(new IrPhi("%out", IrType.I32, List.of(new IrIncoming(new Var("%v", IrType.I32), "merge")))),
                List.of(),
                new Ret(IrType.I32, new Var("%out", IrType.I32)));

        IrFunction fn = new IrFunction("diamond", IrType.I32,
                List.of(new IrParam(IrType.I32, "%n")),
                List.of(entry, header, thenBlk, elseBlk, merge, exit));
        Method m = HyperLane.class.getDeclaredMethod("tryIfConvertDiamondLoop", IrFunction.class);
        m.setAccessible(true);
        IrFunction converted = (IrFunction) m.invoke(null, fn);
        IrBlock outExit = converted.blocks().stream().filter(b -> b.label().equals("exit")).findFirst().orElseThrow();
        assertEquals("header", outExit.phis().get(0).incomings().get(0).predLabel());
    }

    // Fix 14
    @Test
    void vectorScalarizerFailsClosedOnI1MemoryLoadAndStore() {
        VectorScalarizerPass.VecType vt = new VectorScalarizerPass.VecType(4, IrType.I1);
        VectorScalarizerPass.FunctionState state = new VectorScalarizerPass.FunctionState();
        List<IrInst> out = new java.util.ArrayList<>();
        assertThrows(UnsupportedOperationException.class, () ->
                VectorScalarizerPass.scalarizeLoad("%v", vt, new Var("%p", IrType.PTR), false, AtomicOrdering.NONE, 1, state, out));
        IrOperand[] lanes = new IrOperand[]{
                new IntConst(0L, IrType.I1), new IntConst(1L, IrType.I1),
                new IntConst(0L, IrType.I1), new IntConst(1L, IrType.I1)
        };
        assertThrows(UnsupportedOperationException.class, () ->
                VectorScalarizerPass.scalarizeStore(vt, lanes, new Var("%p", IrType.PTR), false, AtomicOrdering.NONE, 1, state, out));
    }

    // Fix 15
    @Test
    void earlyCseGepValueDistinguishesFlags() {
        IrOperand base = new Var("%p", IrType.PTR);
        IrOperand idx = new IntConst(4L, IrType.I64);
        EarlyCsePass.GEPValue a = new EarlyCsePass.GEPValue(4, base, idx, 0);
        EarlyCsePass.GEPValue b = new EarlyCsePass.GEPValue(4, base, idx, OpFlags.INBOUNDS);
        assertNotEquals(a, b);
    }

    // Fix 16
    @Test
    void vectorScalarizerResolvesLongAliasChainsAndBreaksCycles() {
        VectorScalarizerPass.FunctionState state = new VectorScalarizerPass.FunctionState();
        state.registerScalarAlias("%a0", new IntConst(42L, IrType.I32));
        for (int i = 1; i <= 25; i++) {
            state.registerScalarAlias("%a" + i, new Var("%a" + (i - 1), IrType.I32));
        }
        assertEquals(new IntConst(42L, IrType.I32), state.resolveScalar(new Var("%a25", IrType.I32)));

        state.registerScalarAlias("%c0", new Var("%c1", IrType.I32));
        state.registerScalarAlias("%c1", new Var("%c0", IrType.I32));
        assertNotNull(state.resolveScalar(new Var("%c0", IrType.I32)));
    }

    // Fix 17
    @Test
    void loadFromCacheRejectsMismatchedVectorMethodType() throws Exception {
        Field cacheDirField = LlvmToBytecodeCompiler.class.getDeclaredField("CACHE_DIR");
        cacheDirField.setAccessible(true);
        Path cacheDir = (Path) cacheDirField.get(null);
        Files.createDirectories(cacheDir);
        String key = "audit6-bad-vec-" + System.nanoTime();
        Path cFile = cacheDir.resolve(key + ".class");
        Path sFile = cacheDir.resolve(key + ".sig");
        Path hFile = cacheDir.resolve(key + ".hl");
        try {
            Files.write(cFile, new byte[]{1, 2, 3, 4});
            Files.writeString(sFile, "(III)V");
            Files.writeString(hFile, "addF32");
            Method loadFromCache = LlvmToBytecodeCompiler.class.getDeclaredMethod("loadFromCache", String.class, String.class);
            loadFromCache.setAccessible(true);
            assertNull(loadFromCache.invoke(null, key, "bad"));
        } finally {
            Files.deleteIfExists(cFile);
            Files.deleteIfExists(sFile);
            Files.deleteIfExists(hFile);
        }
    }

    // Fix 18
    @Test
    void llvmIrParserRejects64BitStructGepIndexOverflow() {
        String ir = """
                %S = type { i32, i32 }
                define ptr @bad_struct_gep(ptr %p) {
                entry:
                  %q = getelementptr %S, ptr %p, i64 0, i64 4294967296
                  ret ptr %q
                }
                """;
        assertThrows(IllegalArgumentException.class, () -> LlvmIrParser.parse(ir));
    }

    // Fix 19
    @Test
    void llvmIrPrinterEmitsGepFlagsAndGuardsMultiplyOverflow() {
        Gep gFlags = new Gep("%p1", 4, new Var("%base", IrType.PTR), new Var("%idx", IrType.I64),
                OpFlags.INBOUNDS | OpFlags.NUSW | OpFlags.NUW);
        IrFunction fn1 = new IrFunction("print_flags", IrType.PTR, List.of(),
                List.of(new IrBlock("entry", List.of(), List.of(gFlags), new Ret(IrType.PTR, new Var("%p1", IrType.PTR)))));
        String printed1 = LlvmIrPrinter.print(fn1);
        assertTrue(printed1.contains("inbounds "), printed1);
        assertTrue(printed1.contains("nusw "), printed1);
        assertTrue(printed1.contains("nuw "), printed1);

        Gep gOverflow = new Gep("%p2", 8, new Var("%base", IrType.PTR), new IntConst(Long.MAX_VALUE / 2L, IrType.I64), 0);
        IrFunction fn2 = new IrFunction("print_overflow", IrType.PTR, List.of(),
                List.of(new IrBlock("entry", List.of(), List.of(gOverflow), new Ret(IrType.PTR, new Var("%p2", IrType.PTR)))));
        String printed2 = LlvmIrPrinter.print(fn2);
        assertTrue(printed2.contains("i64, ptr %base"), printed2);
    }

    // Fix 20
    @Test
    void stableFloatRejectsNullSupplierResult() {
        StableFloat sf = new StableFloat();
        assertThrows(NullPointerException.class, () -> sf.orElseSet(() -> null));
        StableFloatArray sfa = new StableFloatArray(2);
        assertThrows(NullPointerException.class, () -> sfa.orElseSet(0, () -> null));
    }

    // Fix 21
    static void dummyNoArgs() {}
    static void dummyManyArgs(long a, double b, long c, double d, int e) {}

    @Test
    void jvmciNativeInstallerFrameSizeAndTempCleanup() throws Exception {
        Method frameSize = JvmciNativeInstaller.class.getDeclaredMethod("computeTotalFrameSize", Method.class);
        frameSize.setAccessible(true);
        assertEquals(16, (int) frameSize.invoke(null, (Object) null));
        assertEquals(16, (int) frameSize.invoke(null, AuditFixes6RegressionTest.class.getDeclaredMethod("dummyNoArgs")));
        int manySize = (int) frameSize.invoke(null, AuditFixes6RegressionTest.class.getDeclaredMethod("dummyManyArgs",
                long.class, double.class, long.class, double.class, int.class));
        assertTrue(manySize >= 72 && (manySize % 16) == 0, "unexpected frame size: " + manySize);

        boolean hasClang;
        try {
            Process p = new ProcessBuilder("clang", "--version").redirectErrorStream(true).start();
            hasClang = p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0;
            if (!hasClang && p.isAlive()) p.destroyForcibly();
        } catch (Throwable t) {
            hasClang = false;
        }
        org.junit.jupiter.api.Assumptions.assumeTrue(hasClang, "clang not available");

        String cSource = "int audit6_add(int a, int b) { return a + b; }\n";
        JvmciNativeInstaller.BindResult bind = JvmciNativeInstaller.bindSharedLibraryC(
                cSource, "audit6_add", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        try {
            assertEquals(7, (int) bind.handle().invoke(3, 4));
            if (!System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
                assertFalse(Files.exists(bind.libraryFile()));
            }
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    // Fix 22
    @Test
    void compileIrBytesEmitsVecNullGuard() throws Exception {
        String ir = """
                define void @vec_add(ptr noalias %a, ptr noalias %b, ptr noalias %out, i32 %n) {
                entry:
                  %cmp0 = icmp sgt i32 %n, 0
                  br i1 %cmp0, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %inext, %loop ]
                  %pa = getelementptr inbounds float, ptr %a, i32 %i
                  %pb = getelementptr inbounds float, ptr %b, i32 %i
                  %po = getelementptr inbounds float, ptr %out, i32 %i
                  %va = load float, ptr %pa
                  %vb = load float, ptr %pb
                  %s = fadd float %va, %vb
                  store float %s, ptr %po
                  %inext = add nsw i32 %i, 1
                  %cond = icmp slt i32 %inext, %n
                  br i1 %cond, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        byte[] bytes = LlvmToBytecodeCompiler.compileIrBytes(ir, "vec_add");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        Class<?> defined = Intrinsic.defineInJavaBase(bytes).lookupClass();
        Method m = defined.getDeclaredMethod("vec_add", long.class, long.class, long.class, int.class);
        assertThrows(IllegalStateException.class, () -> {
            try {
                m.invoke(null, 0L, 0L, 0L, 16);
            } catch (java.lang.reflect.InvocationTargetException ite) {
                if (ite.getCause() instanceof RuntimeException re) throw re;
                throw new RuntimeException(ite.getCause());
            }
        });
    }

    // Fix 23
    @Test
    void llvmIrParserRejectsMismatchedVectorSelectLanes() {
        String ir = """
                define <4 x float> @bad_vsel(<2 x i1> %c, <4 x float> %a, <4 x float> %b) {
                entry:
                  %r = select <2 x i1> %c, <4 x float> %a, <4 x float> %b
                  ret <4 x float> %r
                }
                """;
        assertThrows(IllegalArgumentException.class, () -> LlvmIrParser.parse(ir));
    }
}

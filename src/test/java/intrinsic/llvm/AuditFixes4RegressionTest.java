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
import intrinsic.internal.misc.Unsafe;
import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.AtomicOrdering;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Call;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FastMath;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.FloatConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrModule;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.OpFlags;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.TailKind;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.IndVarSimplifyPass;
import intrinsic.llvm.pass.InstCombinePass;
import intrinsic.llvm.pass.LicmAndUnswitchPass;
import intrinsic.llvm.pass.LoopIdiomPass;
import intrinsic.llvm.pass.LoopRotatePass;
import intrinsic.llvm.pass.Mem2RegPass;
import intrinsic.llvm.pass.VectorScalarizerPass;
import intrinsic.llvm.pass.CorrelatedValuePropagationPass;
import intrinsic.llvm.pass.DseAndStoreForwardPass;
import intrinsic.llvm.pass.ReassociatePass;
import intrinsic.vector.VectorKernelGenerator;
import intrinsic.vector.VectorSupportAbi;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.classfile.Annotation;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

public class AuditFixes4RegressionTest {

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    // --- 1. InstCombinePass flag propagation ---

    @Test
    void instCombineOrDisjointRequiresBothFlags() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new BinOp("%t", "or", IrType.I32, new Var("%x", IrType.I32), new IntConst(1, IrType.I32), OpFlags.NONE),
                new BinOp("%r1", "or", IrType.I32, new Var("%t", IrType.I32), new IntConst(2, IrType.I32), OpFlags.DISJOINT),
                new BinOp("%u", "or", IrType.I32, new Var("%x", IrType.I32), new IntConst(1, IrType.I32), OpFlags.DISJOINT),
                new BinOp("%r2", "or", IrType.I32, new Var("%u", IrType.I32), new IntConst(2, IrType.I32), OpFlags.DISJOINT)
        ), new Ret(IrType.I32, new Var("%r1", IrType.I32)));
        List<IrBlock> out = InstCombinePass.combine(List.of(entry), new HashMap<>());
        BinOp r1 = findBinOp(out.get(0), "%r1");
        BinOp r2 = findBinOp(out.get(0), "%r2");
        assertNotNull(r1);
        assertNotNull(r2);
        assertFalse(OpFlags.has(r1.flags(), OpFlags.DISJOINT), "or disjoint must not be kept when inner or lacks disjoint");
        assertTrue(OpFlags.has(r2.flags(), OpFlags.DISJOINT), "or disjoint may be kept when both ors are disjoint");
    }

    @Test
    void instCombineClearsExactOnShlLshrToAnd() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new BinOp("%s", "shl", IrType.I32, new Var("%x", IrType.I32), new IntConst(4, IrType.I32), OpFlags.NONE),
                new BinOp("%r", "lshr", IrType.I32, new Var("%s", IrType.I32), new IntConst(4, IrType.I32), OpFlags.EXACT)
        ), new Ret(IrType.I32, new Var("%r", IrType.I32)));
        List<IrBlock> out = InstCombinePass.combine(List.of(entry), new HashMap<>());
        BinOp r = findBinOp(out.get(0), "%r");
        assertNotNull(r);
        assertEquals("and", r.op());
        assertEquals(OpFlags.NONE, r.flags(), "and replacement must not carry EXACT flag");
    }

    @Test
    void instCombineIntersectsShiftFlags() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new BinOp("%s1", "shl", IrType.I32, new Var("%x", IrType.I32), new IntConst(1, IrType.I32), OpFlags.NSW),
                new BinOp("%s2", "shl", IrType.I32, new Var("%s1", IrType.I32), new IntConst(2, IrType.I32), OpFlags.NUW)
        ), new Ret(IrType.I32, new Var("%s2", IrType.I32)));
        List<IrBlock> out = InstCombinePass.combine(List.of(entry), new HashMap<>());
        BinOp s2 = findBinOp(out.get(0), "%s2");
        assertNotNull(s2);
        assertEquals(OpFlags.NONE, s2.flags(), "chained shift must intersect flags");
    }

    @Test
    void instCombineClearsSamesignOnZextIcmpStrip() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Cast("%za", "zext", IrType.I8, new Var("%a", IrType.I8), IrType.I32, OpFlags.NONE),
                new Cast("%zb", "zext", IrType.I8, new Var("%b", IrType.I8), IrType.I32, OpFlags.NONE),
                new ICmp("%c", "ult", IrType.I32, new Var("%za", IrType.I32), new Var("%zb", IrType.I32), OpFlags.SAMESIGN)
        ), new Ret(IrType.I1, new Var("%c", IrType.I1)));
        List<IrBlock> out = InstCombinePass.combine(List.of(entry), new HashMap<>());
        ICmp c = (ICmp) out.get(0).instructions().stream()
                .filter(i -> i instanceof ICmp ic && ic.dest().equals("%c"))
                .findFirst().orElseThrow();
        assertEquals(IrType.I8, c.type());
        assertFalse(OpFlags.has(c.flags(), OpFlags.SAMESIGN), "samesign must be stripped when zext is removed");
    }

    @Test
    void instCombineCastCollapseFlags() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Cast("%z1", "zext", IrType.I8, new Var("%x", IrType.I8), IrType.I16, OpFlags.NONE),
                new Cast("%z2", "zext", IrType.I16, new Var("%z1", IrType.I16), IrType.I32, OpFlags.NNEG),
                new Cast("%tz1", "zext", IrType.I8, new Var("%x", IrType.I8), IrType.I64, OpFlags.NONE),
                new Cast("%tz2", "trunc", IrType.I64, new Var("%tz1", IrType.I64), IrType.I32, OpFlags.NNEG),
                new Cast("%t1", "trunc", IrType.I64, new Var("%y", IrType.I64), IrType.I32, OpFlags.NSW),
                new Cast("%t2", "trunc", IrType.I32, new Var("%t1", IrType.I32), IrType.I16, OpFlags.NUW)
        ), new Ret(IrType.I32, new Var("%z2", IrType.I32)));
        List<IrBlock> out = InstCombinePass.combine(List.of(entry), new HashMap<>());
        Cast z2 = findCast(out.get(0), "%z2");
        Cast tz2 = findCast(out.get(0), "%tz2");
        Cast t2 = findCast(out.get(0), "%t2");
        assertNotNull(z2);
        assertNotNull(tz2);
        assertNotNull(t2);
        assertFalse(OpFlags.has(z2.flags(), OpFlags.NNEG), "zext(zext) must clear NNEG");
        assertFalse(OpFlags.has(tz2.flags(), OpFlags.NNEG), "trunc(zext)->zext must clear NNEG");
        assertEquals(OpFlags.NONE, t2.flags(), "trunc(trunc) must intersect flags");
    }

    // --- 2. LlvmIrParser: multi-index vector GEP, vector phi pred validation, vector typeAlign ---

    @Test
    void parserHandlesMultiIndexVectorGep() throws Throwable {
        String ir = """
                define i64 @vec_lane_off(ptr %p) {
                entry:
                  %g = getelementptr <4 x float>, ptr %p, i64 0, i64 2
                  %v = ptrtoint ptr %g to i64
                  ret i64 %v
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "vec_lane_off");
        long off = (long) mh.invokeExact(0L);
        assertEquals(8L, off, "GEP <4 x float>, ptr %p, i64 0, i64 2 must be +8 bytes");
    }

    @Test
    void parserRejectsVectorPhiPredWithoutPercent() {
        String ir = """
                define float @bad_vphi(i1 %c) {
                entry:
                  br i1 %c, label %then, label %else
                then:
                  br label %merge
                else:
                  br label %merge
                merge:
                  %v = phi <2 x float> [ <float 1.0, float 2.0>, then ], [ <float 3.0, float 4.0>, %else ]
                  %r = extractelement <2 x float> %v, i32 0
                  ret float %r
                }
                """;
        assertThrows(IllegalArgumentException.class, () -> LlvmIrParser.parse(ir));
    }

    @Test
    void parserAlignsVectorStructFieldsToVectorAlignment() throws Throwable {
        String ir = """
                define i64 @vec_field_off(ptr %p) {
                entry:
                  %g = getelementptr { i8, <4 x float> }, ptr %p, i64 0, i32 1
                  %v = ptrtoint ptr %g to i64
                  ret i64 %v
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "vec_field_off");
        long off = (long) mh.invokeExact(0L);
        assertEquals(16L, off, "<4 x float> field in struct must align to 16 bytes");
    }

    // --- 3. LoopRotatePass: exit with outside predecessor and header def used outside ---

    @Test
    void loopRotateSkipsWhenExitHasOutsidePredAndHeaderDefUsedOutside() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(),
                new CondBr(new Var("%skip", IrType.I1), "exit", "header"));
        IrBlock header = new IrBlock("header",
                List.of(new IrPhi("%i", IrType.I32, List.of(
                        new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                        new IrIncoming(new Var("%i.next", IrType.I32), "latch")))),
                List.of(new ICmp("%cmp", "slt", IrType.I32, new Var("%i", IrType.I32), new Var("%n", IrType.I32))),
                new CondBr(new Var("%cmp", IrType.I1), "latch", "exit"));
        IrBlock latch = new IrBlock("latch", List.of(),
                List.of(new BinOp("%i.next", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32))),
                new Br("header"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(),
                new Ret(IrType.I32, new Var("%i", IrType.I32)));
        List<IrBlock> in = List.of(entry, header, latch, exit);
        List<IrBlock> out = LoopRotatePass.rotateLoops(in, new HashMap<>());
        // Must not insert a malformed LCSSA phi into exit (which has outside predecessor entry).
        IrBlock outExit = out.stream().filter(b -> b.label().equals("exit")).findFirst().orElseThrow();
        assertTrue(outExit.phis().isEmpty(), "Must not insert LCSSA phi into shared exit block with outside predecessor");
    }

    // --- 4. LicmAndUnswitchPass: trapping div across impure call & shared exit merge phi ---

    @Test
    void licmDoesNotHoistTrappingDivAcrossImpureCall() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(), new Br("loop"));
        IrBlock loop = new IrBlock("loop",
                List.of(new IrPhi("%i", IrType.I32, List.of(
                        new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                        new IrIncoming(new Var("%i.next", IrType.I32), "loop")))),
                List.of(
                        new Call(null, IrType.VOID, "@may_exit", List.of(), FastMath.NONE, TailKind.NONE),
                        new BinOp("%q", "sdiv", IrType.I32, new Var("%a", IrType.I32), new Var("%b", IrType.I32)),
                        new BinOp("%i.next", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32)),
                        new ICmp("%c", "slt", IrType.I32, new Var("%i.next", IrType.I32), new Var("%n", IrType.I32))),
                new CondBr(new Var("%c", IrType.I1), "loop", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new Var("%q", IrType.I32)));
        List<IrBlock> out = LicmAndUnswitchPass.hoistLoopInvariants(
                List.of(entry, loop, exit),
                List.of(new IrParam(IrType.I32, "%a"), new IrParam(IrType.I32, "%b"), new IrParam(IrType.I32, "%n")),
                new HashMap<>());
        IrBlock outLoop = out.stream().filter(b -> b.label().equals("loop")).findFirst().orElseThrow();
        assertTrue(outLoop.instructions().stream().anyMatch(i -> i instanceof BinOp b && b.dest().equals("%q")),
                "trapping sdiv must not be hoisted past impure call");
    }

    @Test
    void unswitchSkipsWhenExitHasOutsidePredAndLoopDefUsedOutside() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(),
                new CondBr(new Var("%skip", IrType.I1), "exit", "header"));
        IrBlock header = new IrBlock("header",
                List.of(new IrPhi("%i", IrType.I32, List.of(
                        new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                        new IrIncoming(new Var("%i.next", IrType.I32), "latch")))),
                List.of(),
                new CondBr(new Var("%inv", IrType.I1), "then", "else"));
        IrBlock thenBlk = new IrBlock("then", List.of(),
                List.of(new BinOp("%v1", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32))),
                new Br("latch"));
        IrBlock elseBlk = new IrBlock("else", List.of(),
                List.of(new BinOp("%v2", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(2, IrType.I32))),
                new Br("latch"));
        IrBlock latch = new IrBlock("latch",
                List.of(new IrPhi("%v", IrType.I32, List.of(
                        new IrIncoming(new Var("%v1", IrType.I32), "then"),
                        new IrIncoming(new Var("%v2", IrType.I32), "else")))),
                List.of(
                        new BinOp("%i.next", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32)),
                        new ICmp("%c", "slt", IrType.I32, new Var("%i.next", IrType.I32), new Var("%n", IrType.I32))),
                new CondBr(new Var("%c", IrType.I1), "header", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new Var("%i", IrType.I32)));
        List<IrBlock> out = LicmAndUnswitchPass.unswitchLoops(
                List.of(entry, header, thenBlk, elseBlk, latch, exit), new HashMap<>());
        IrBlock outExit = out.stream().filter(b -> b.label().equals("exit")).findFirst().orElseThrow();
        assertTrue(outExit.phis().isEmpty(), "unswitch must not add merge phi to exit with outside predecessor");
    }

    // --- 5. IndVarSimplifyPass: terminator uses, self-loop guard, or disjoint ---

    @Test
    void indVarSimplifyRejectsDisjointOrInReorderableCountdown() {
        IrBlock pre = new IrBlock("pre", List.of(), List.of(), new Br("loop"));
        IrBlock loop = new IrBlock("loop",
                List.of(
                        new IrPhi("%i", IrType.I32, List.of(
                                new IrIncoming(new IntConst(4, IrType.I32), "pre"),
                                new IrIncoming(new Var("%i.dec", IrType.I32), "loop"))),
                        new IrPhi("%acc", IrType.I32, List.of(
                                new IrIncoming(new IntConst(0, IrType.I32), "pre"),
                                new IrIncoming(new Var("%acc.next", IrType.I32), "loop")))),
                List.of(
                        new BinOp("%acc.next", "or", IrType.I32, new Var("%acc", IrType.I32), new Var("%i", IrType.I32), OpFlags.DISJOINT),
                        new BinOp("%i.dec", "sub", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32)),
                        new ICmp("%c", "sgt", IrType.I32, new Var("%i.dec", IrType.I32), new IntConst(0, IrType.I32))),
                new CondBr(new Var("%c", IrType.I1), "loop", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new Var("%acc.next", IrType.I32)));
        List<IrBlock> out = IndVarSimplifyPass.simplify(List.of(pre, loop, exit), List.of(), new HashMap<>());
        IrBlock outLoop = out.stream().filter(b -> b.label().equals("loop")).findFirst().orElseThrow();
        // Order must be preserved via sub (init - iv), never reversed to add (iv + 1).
        boolean hasRemSub = outLoop.instructions().stream()
                .anyMatch(i -> i instanceof BinOp b && b.op().equals("sub")
                        && b.lhs() instanceof IntConst ic && ic.value() == 4L);
        boolean hasReversedAdd = outLoop.instructions().stream()
                .anyMatch(i -> i instanceof BinOp b && b.dest().contains("iv.p1"));
        assertTrue(hasRemSub && !hasReversedAdd,
                "countdown loop with disjoint or must preserve iteration order (sub from init, not iv+1)");
    }

    @Test
    void indVarSimplifyRejectsSelfBranchGuardAsPositiveBound() {
        IrBlock entry = new IrBlock("entry", List.of(),
                List.of(new ICmp("%g", "sgt", IrType.I32, new Var("%n", IrType.I32), new IntConst(0, IrType.I32))),
                new CondBr(new Var("%g", IrType.I1), "loop", "loop"));
        IrBlock loop = new IrBlock("loop",
                List.of(
                        new IrPhi("%i", IrType.I32, List.of(
                                new IrIncoming(new Var("%n", IrType.I32), "entry"),
                                new IrIncoming(new Var("%i.dec", IrType.I32), "loop")))),
                List.of(
                        new BinOp("%i.dec", "sub", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32)),
                        new ICmp("%c", "sgt", IrType.I32, new Var("%i.dec", IrType.I32), new IntConst(0, IrType.I32))),
                new CondBr(new Var("%c", IrType.I1), "loop", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new IntConst(0, IrType.I32)));
        List<IrBlock> out = IndVarSimplifyPass.simplify(
                List.of(entry, loop, exit), List.of(new IrParam(IrType.I32, "%n")), new HashMap<>());
        IrBlock outLoop = out.stream().filter(b -> b.label().equals("loop")).findFirst().orElseThrow();
        assertTrue(outLoop.instructions().stream().anyMatch(i -> i instanceof BinOp b && b.dest().equals("%i.dec") && b.op().equals("sub")),
                "guard branching to loop on both targets must not prove positive bound");
    }

    @Test
    void indVarSimplifyDoesNotWidenIvUsedInTerminator() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(), new Br("loop"));
        IrBlock loop = new IrBlock("loop",
                List.of(new IrPhi("%i", IrType.I32, List.of(
                        new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                        new IrIncoming(new Var("%i.next", IrType.I32), "loop")))),
                List.of(
                        new Cast("%i64", "sext", IrType.I32, new Var("%i", IrType.I32), IrType.I64),
                        new Gep("%p", 4, new Var("%arr", IrType.PTR), new Var("%i64", IrType.I64)),
                        new Load("%v", IrType.I32, new Var("%p", IrType.PTR)),
                        new BinOp("%i.next", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32), OpFlags.NSW),
                        new ICmp("%c", "slt", IrType.I32, new Var("%i.next", IrType.I32), new Var("%n", IrType.I32))),
                new Switch(IrType.I32, new Var("%i", IrType.I32), "loop",
                        List.of(new SwitchCase(99, "exit"))));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new IntConst(0, IrType.I32)));
        List<IrBlock> out = IndVarSimplifyPass.simplify(
                List.of(entry, loop, exit),
                List.of(new IrParam(IrType.PTR, "%arr"), new IrParam(IrType.I32, "%n")),
                new HashMap<>());
        IrBlock outLoop = out.stream().filter(b -> b.label().equals("loop")).findFirst().orElseThrow();
        assertEquals(IrType.I32, outLoop.phis().get(0).type(), "IV used in switch terminator must not be widened");
    }

    // --- 6. VectorScalarizerPass: sequential sub and non-reassoc fadd/fmul reductions ---

    @Test
    void scalarizerUsesSequentialFoldingForNonReassocFaddAndSub() {
        VectorScalarizerPass.FunctionState st = new VectorScalarizerPass.FunctionState();
        List<IrInst> insts = new ArrayList<>();
        LlvmIr.IrOperand[] lanes = {
                new Var("%a", IrType.F32),
                new Var("%b", IrType.F32),
                new Var("%c", IrType.F32)
        };
        VectorScalarizerPass.scalarizeReductionCall(
                "%r", IrType.F32, "llvm.vector.reduce.fadd.v3f32",
                lanes, new LlvmIr.FloatConst(0.0f, IrType.F32), FastMath.NONE, st, insts);
        assertEquals(3, insts.size(), "non-reassoc fadd with +0.0 start must fold sequentially");
        BinOp first = (BinOp) insts.get(0);
        assertEquals(new LlvmIr.FloatConst(0.0f, IrType.F32), first.lhs());
        assertEquals(new Var("%a", IrType.F32), first.rhs());
        BinOp second = (BinOp) insts.get(1);
        assertEquals(new Var(first.dest(), IrType.F32), second.lhs());
        assertEquals(new Var("%b", IrType.F32), second.rhs());
        BinOp third = (BinOp) insts.get(2);
        assertEquals("%r", third.dest());
        assertEquals(new Var(second.dest(), IrType.F32), third.lhs());
        assertEquals(new Var("%c", IrType.F32), third.rhs());
    }

    // --- 7. Mem2RegPass: float memset bit pattern, align, non-entry alloca ---

    @Test
    void mem2RegMemsetUsesIntegerBitCarrierForNonZeroFloatPattern() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Alloca("%buf", IrType.F32, 1, 1),
                new Call(null, IrType.VOID, "llvm.memset.p0.i64",
                        List.of(new Var("%buf", IrType.PTR), new IntConst(0xFF, IrType.I8), new IntConst(4, IrType.I64), new IntConst(0, IrType.I1)),
                        FastMath.NONE, TailKind.NONE),
                new Load("%v", IrType.I32, new Var("%buf", IrType.PTR), true, AtomicOrdering.NONE, 1)
        ), new Ret(IrType.I32, new Var("%v", IrType.I32)));
        List<IrBlock> out = Mem2RegPass.promoteMemoryToRegister(List.of(entry), new HashMap<>());
        Store st = out.get(0).instructions().stream()
                .filter(i -> i instanceof Store)
                .map(i -> (Store) i)
                .findFirst().orElseThrow();
        assertEquals(IrType.I32, st.type(), "non-zero memset on float alloca must use integer bit carrier");
        assertEquals(1, st.align(), "memset store must respect alloca alignment");
        assertEquals(-1L, ((IntConst) st.value()).value());
    }

    @Test
    void mem2RegDoesNotPromoteNonEntryAlloca() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(), new Br("body"));
        IrBlock body = new IrBlock("body", List.of(), List.of(
                new Alloca("%x", IrType.I32, 1, 4),
                new Store(IrType.I32, new IntConst(42, IrType.I32), new Var("%x", IrType.PTR), false, AtomicOrdering.NONE, 4),
                new Load("%v", IrType.I32, new Var("%x", IrType.PTR), false, AtomicOrdering.NONE, 4)
        ), new Ret(IrType.I32, new Var("%v", IrType.I32)));
        List<IrBlock> out = Mem2RegPass.promoteMemoryToRegister(List.of(entry, body), new HashMap<>());
        IrBlock outBody = out.stream().filter(b -> b.label().equals("body")).findFirst().orElseThrow();
        assertTrue(outBody.instructions().stream().anyMatch(i -> i instanceof Alloca a && a.dest().equals("%x")),
                "non-entry alloca must not be promoted by Mem2RegPass.promoteScalars");
    }

    // --- 8. HyperLane: diamond with conditional Load & self-read out[i - 1] ---

    @Test
    void hyperLaneRejectsSelfReadWithDifferentOffset() {
        String ir = """
                define void @self_dep(ptr %out, i32 %n) {
                entry:
                  %g = icmp sgt i32 %n, 1
                  br i1 %g, label %loop, label %exit
                loop:
                  %i = phi i32 [ 1, %entry ], [ %i.next, %loop ]
                  %im1 = sub i32 %i, 1
                  %im164 = sext i32 %im1 to i64
                  %i64 = sext i32 %i to i64
                  %p_prev = getelementptr float, ptr %out, i64 %im164
                  %v_prev = load float, ptr %p_prev, align 4
                  %v_new = fadd float %v_prev, 1.0
                  %p_cur = getelementptr float, ptr %out, i64 %i64
                  store float %v_new, ptr %p_cur, align 4
                  %i.next = add i32 %i, 1
                  %c = icmp slt i32 %i.next, %n
                  br i1 %c, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        IrModule mod = LlvmIrParser.parse(ir);
        HyperLane.Result res = HyperLane.tryVectorize(mod.functions().get(0));
        assertFalse(res.report().vectorized(), "out[i] = out[i - 1] + 1 must not be vectorized");
    }

    @Test
    void hyperLaneDoesNotIfConvertDiamondWithConditionalLoad() {
        String ir = """
                define i32 @cond_load(ptr %p, i32 %n) {
                entry:
                  br label %header
                header:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %merge ]
                  %acc = phi i32 [ 0, %entry ], [ %acc.next, %merge ]
                  %valid = icmp ne ptr %p, null
                  br i1 %valid, label %then, label %merge
                then:
                  %i64 = sext i32 %i to i64
                  %gep = getelementptr i32, ptr %p, i64 %i64
                  %lv = load i32, ptr %gep, align 4
                  %sum = add i32 %acc, %lv
                  br label %merge
                merge:
                  %acc.next = phi i32 [ %sum, %then ], [ %acc, %header ]
                  %i.next = add i32 %i, 1
                  %c = icmp slt i32 %i.next, %n
                  br i1 %c, label %header, label %exit
                exit:
                  ret i32 %acc.next
                }
                """;
        IrModule mod = LlvmIrParser.parse(ir);
        HyperLane.Result res = HyperLane.tryVectorize(mod.functions().get(0));
        assertFalse(res.report().vectorized(), "diamond loop with conditional Load must not be if-converted/vectorized");
    }

    // --- 9. SlpVectorizer: unused volatile/atomic load ---

    @Test
    void slpRejectsBlockWithUnusedVolatileLoad() {
        String ir = """
                define void @slp_vol(ptr %a, ptr %b, ptr %flag) {
                entry:
                  %ignored = load volatile i32, ptr %flag, align 4
                  %p0 = getelementptr float, ptr %a, i64 0
                  %p1 = getelementptr float, ptr %a, i64 1
                  %p2 = getelementptr float, ptr %a, i64 2
                  %p3 = getelementptr float, ptr %a, i64 3
                  %v0 = load float, ptr %p0, align 4
                  %v1 = load float, ptr %p1, align 4
                  %v2 = load float, ptr %p2, align 4
                  %v3 = load float, ptr %p3, align 4
                  %q0 = getelementptr float, ptr %b, i64 0
                  %q1 = getelementptr float, ptr %b, i64 1
                  %q2 = getelementptr float, ptr %b, i64 2
                  %q3 = getelementptr float, ptr %b, i64 3
                  store float %v0, ptr %q0, align 4
                  store float %v1, ptr %q1, align 4
                  store float %v2, ptr %q2, align 4
                  store float %v3, ptr %q3, align 4
                  ret void
                }
                """;
        IrModule mod = LlvmIrParser.parse(ir);
        assertNull(SlpVectorizer.tryVectorize(mod.functions().get(0)),
                "SLP vectorizer must reject block containing a volatile load");
    }

    // --- 10. LoopNestVectorizer: Switch edge into middle of inner loop ---

    @Test
    void loopNestRejectsSwitchJumpingIntoInnerLoop() {
        String ir = """
                define void @switch_into_loop(ptr %a, ptr %c, i32 %n, i32 %mode) {
                entry:
                  switch i32 %mode, label %outer.cond [ i32 1, label %inner.body ]
                outer.cond:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %outer.latch ]
                  %ic = icmp slt i32 %i, %n
                  br i1 %ic, label %inner.cond, label %exit
                inner.cond:
                  %j = phi i32 [ 0, %outer.cond ], [ %j.next, %inner.body ]
                  %jc = icmp slt i32 %j, %n
                  br i1 %jc, label %inner.body, label %outer.latch
                inner.body:
                  %jv = phi i32 [ %j, %inner.cond ], [ 0, %entry ]
                  %iv = phi i32 [ %i, %inner.cond ], [ 0, %entry ]
                  %row = mul i32 %iv, %n
                  %off = add i32 %row, %jv
                  %off64 = sext i32 %off to i64
                  %pa = getelementptr float, ptr %a, i64 %off64
                  %va = load float, ptr %pa, align 4
                  %pc = getelementptr float, ptr %c, i64 %off64
                  store float %va, ptr %pc, align 4
                  %j.next = add i32 %jv, 1
                  br label %inner.cond
                outer.latch:
                  %i.next = add i32 %i, 1
                  br label %outer.cond
                exit:
                  ret void
                }
                """;
        IrModule mod = LlvmIrParser.parse(ir);
        assertNull(LoopNestVectorizer.tryVectorize(mod.functions().get(0)),
                "LoopNestVectorizer must account for Switch edges entering the middle of a loop");
    }

    // --- 11. VectorKernelGenerator: negative/zero stride returns early ---

    @Test
    void elem2DNegativeStrideReturnsWithoutWriting() throws Throwable {
        String ir = """
                define void @copy2d(ptr %a, i32 %lda, ptr %c, i32 %ldc, i32 %rows, i32 %cols) {
                entry:
                  br label %outer.cond
                outer.cond:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %outer.latch ]
                  %ic = icmp slt i32 %i, %rows
                  br i1 %ic, label %inner.cond, label %exit
                inner.cond:
                  %j = phi i32 [ 0, %outer.cond ], [ %j.next, %inner.body ]
                  %jc = icmp slt i32 %j, %cols
                  br i1 %jc, label %inner.body, label %outer.latch
                inner.body:
                  %ia = mul i32 %i, %lda
                  %oa = add i32 %ia, %j
                  %oa64 = sext i32 %oa to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %oa64
                  %va = load float, ptr %pa, align 4
                  %icm = mul i32 %i, %ldc
                  %oc = add i32 %icm, %j
                  %oc64 = sext i32 %oc to i64
                  %pc = getelementptr inbounds float, ptr %c, i64 %oc64
                  store float %va, ptr %pc, align 4
                  %j.next = add i32 %j, 1
                  br label %inner.cond
                outer.latch:
                  %i.next = add i32 %i, 1
                  br label %outer.cond
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "copy2d");
        int rows = 3, cols = 4;
        long aBuf = Unsafe.allocateMemory((long) rows * cols * 4L);
        long cBuf = Unsafe.allocateMemory((long) rows * cols * 4L);
        try {
            for (int k = 0; k < rows * cols; k++) {
                Unsafe.putFloat(aBuf + k * 4L, k + 1.0f);
                Unsafe.putFloat(cBuf + k * 4L, -1.0f);
            }
            // Start at last row and step backward with lda = -cols, ldc = -cols
            long aLast = aBuf + (long) (rows - 1) * cols * 4L;
            long cLast = cBuf + (long) (rows - 1) * cols * 4L;
            mh.invokeExact(aLast, -cols, cLast, -cols, rows, cols);
            for (int k = 0; k < rows * cols; k++) {
                assertEquals(-1.0f, Unsafe.getFloat(cBuf + k * 4L), 0.0f,
                        "negative stride must not overwrite output");
            }
        } finally {
            Unsafe.freeMemory(aBuf);
            Unsafe.freeMemory(cBuf);
        }
    }

    // --- 12. LlvmToBytecodeCompiler: mixed heap ref vs derived GEP icmp, over-aligned alloca ---

    @Test
    void compilerHandlesHeapRefVsDerivedGepICmp() throws Throwable {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Gep("%g", 4, new Var("%arr", IrType.PTR), new Var("%idx", IrType.I64)),
                new ICmp("%eq", "eq", IrType.PTR, new Var("%arr", IrType.PTR), new Var("%g", IrType.PTR))
        ), new Ret(IrType.I1, new Var("%eq", IrType.I1)));
        IrFunction fn = new IrFunction("cmp_raw_gep", IrType.I1,
                List.of(new IrParam(IrType.PTR, "%arr", false, "[I"), new IrParam(IrType.I64, "%idx")),
                List.of(entry));
        MethodHandle mh = LlvmToBytecodeCompiler.compileIrModule(new IrModule(List.of(fn)), "cmp_raw_gep");
        int[] arr = new int[4];
        assertEquals(1, (int) mh.invokeExact(arr, 0L));
        assertEquals(0, (int) mh.invokeExact(arr, 1L));
    }

    @Test
    void compilerHonorsOverAlignedAlloca() throws Throwable {
        String ir = """
                define i64 @aligned64() {
                entry:
                  %p = alloca i8, i32 32, align 64
                  %v = ptrtoint ptr %p to i64
                  ret i64 %v
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "aligned64");
        long addr = (long) mh.invokeExact();
        assertEquals(0L, addr & 63L, "alloca align 64 must return a 64-byte aligned pointer");
    }

    // --- 13. ContendedPass: RuntimeInvisibleAnnotationsAttribute rewriting ---

    @Test
    void contendedPassRewritesRuntimeInvisibleContendedAnnotation() {
        ClassDesc testCd = ClassDesc.of("intrinsic.test.InvisibleContendedSample");
        ClassDesc contendedCd = ClassDesc.of("intrinsic.annotation.Contended");
        byte[] bytes = ClassFile.of().build(testCd, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER);
            cb.withField("x", ConstantDescs.CD_int, fb -> {
                fb.withFlags(ClassFile.ACC_PUBLIC);
                fb.with(RuntimeInvisibleAnnotationsAttribute.of(List.of(Annotation.of(contendedCd))));
            });
            cb.withField("y", ConstantDescs.CD_int, fb -> fb.withFlags(ClassFile.ACC_PUBLIC));
        });
        assertTrue(ContendedPass.needsPadding(bytes), "must detect RuntimeInvisible @Contended");
        Optional<byte[]> transformed = ContendedPass.transform(bytes);
        assertTrue(transformed.isPresent(), "must rewrite RuntimeInvisible @Contended");
        ClassModel model = ClassFile.of().parse(transformed.get());
        boolean sawVisibleJdkContended = model.fields().stream()
                .filter(f -> f.fieldName().stringValue().equals("x"))
                .flatMap(f -> f.findAttributes(java.lang.classfile.Attributes.runtimeVisibleAnnotations()).stream())
                .flatMap(a -> a.annotations().stream())
                .anyMatch(a -> a.classSymbol().descriptorString().equals("Ljdk/internal/vm/annotation/Contended;"));
        boolean sawInvisibleJdkContended = model.fields().stream()
                .filter(f -> f.fieldName().stringValue().equals("x"))
                .flatMap(f -> f.findAttributes(java.lang.classfile.Attributes.runtimeInvisibleAnnotations()).stream())
                .flatMap(a -> a.annotations().stream())
                .anyMatch(a -> a.classSymbol().descriptorString().equals("Ljdk/internal/vm/annotation/Contended;"));
        assertTrue(sawVisibleJdkContended, "field x must promote rewritten jdk.internal.vm.annotation.Contended to RuntimeVisibleAnnotations");
        assertFalse(sawInvisibleJdkContended, "field x must not retain jdk.internal.vm.annotation.Contended in RuntimeInvisibleAnnotations");
    }

    // --- 14. NativeBootstrap: copyForLoader fallback on read-only directory ---

    @Test
    void nativeBootstrapCopyForLoaderFallsBackOnReadOnlyDir(@TempDir Path tempDir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                tempDir.getFileSystem().supportedFileAttributeViews().contains("posix"),
                "POSIX file permissions required");
        Path roDir = tempDir.resolve("ro");
        Files.createDirectories(roDir);
        Path src = roDir.resolve("libtest.so");
        Files.writeString(src, "dummy-so");
        Files.setPosixFilePermissions(roDir, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            Class<?> nbClass = Class.forName("intrinsic.NativeBootstrap");
            Method m = nbClass.getDeclaredMethod("copyForLoader", Path.class);
            m.setAccessible(true);
            Path copy = (Path) m.invoke(null, src);
            assertNotNull(copy);
            assertTrue(Files.exists(copy));
            assertEquals("dummy-so", Files.readString(copy));
            assertNotEquals(roDir.toAbsolutePath().normalize(), copy.getParent().toAbsolutePath().normalize(),
                    "read-only dir fallback should copy into cache dir");
            Files.deleteIfExists(copy);
        } finally {
            Files.setPosixFilePermissions(roDir, PosixFilePermissions.fromString("rwx------"));
        }
    }


    // --- 15. VectorScalarizerPass: out-of-range constant index must not map to lane 0 ---

    @Test
    void vectorScalarizerRejectsOutOfRangeConstantIndex() {
        VectorScalarizerPass.FunctionState state = new VectorScalarizerPass.FunctionState();
        VectorScalarizerPass.VecType vt = new VectorScalarizerPass.VecType(4, IrType.F32);
        IrOperand[] lanes = new IrOperand[] {
                new Var("%v.lane0", IrType.F32),
                new Var("%v.lane1", IrType.F32),
                new Var("%v.lane2", IrType.F32),
                new Var("%v.lane3", IrType.F32)
        };
        List<IrInst> out = new ArrayList<>();
        // 0x1_0000_0000L used to truncate to lane 0, it must now be treated as out of range.
        VectorScalarizerPass.scalarizeExtractElement("%bad", vt, lanes, new IntConst(0x1_0000_0000L, IrType.I64), state, out);
        IrOperand resolved = state.resolveScalar(new Var("%bad", IrType.F32));
        assertTrue(resolved instanceof FloatConst fc && Float.floatToRawIntBits(fc.floatValue()) == 0,
                "out-of-range extract index must not select lane 0");

        state = new VectorScalarizerPass.FunctionState();
        List<IrInst> outIns = new ArrayList<>();
        VectorScalarizerPass.scalarizeInsertElement("%dst", vt, lanes, new FloatConst(7.0f, IrType.F32), new IntConst(-1L, IrType.I64), state, outIns);
        IrOperand[] ref = state.resolveVecRef("%dst", vt, false);
        assertNotNull(ref);
        for (int k = 0; k < 4; k++) {
            assertEquals(lanes[k], ref[k], "negative insert index must leave all lanes unchanged");
        }
    }

    // --- 16. VectorScalarizerPass: derived GEP names must be fresh ---

    @Test
    void vectorScalarizerLoadUsesFreshDerivedNames() {
        VectorScalarizerPass.FunctionState state = new VectorScalarizerPass.FunctionState();
        VectorScalarizerPass.VecType vt = new VectorScalarizerPass.VecType(4, IrType.F32);
        // Predefine a conflicting name so a naive "dest + .addr1" would collide.
        state.registerScalarAlias("%v.addr1", new Var("%v.addr1", IrType.PTR));
        List<IrInst> out = new ArrayList<>();
        VectorScalarizerPass.scalarizeLoad("%v", vt, new Var("%p", IrType.PTR), false, AtomicOrdering.NONE, 0, state, out);
        long gepCount = out.stream().filter(i -> i instanceof Gep).count();
        assertEquals(3, gepCount);
        java.util.Set<String> names = new java.util.HashSet<>();
        for (IrInst inst : out) {
            if (inst instanceof Gep g) {
                assertTrue(names.add(g.dest()), "GEP dest names must be unique, duplicate: " + g.dest());
                assertNotEquals("%v.addr1", g.dest(), "must not reuse conflicting derived name");
            }
        }
    }

    // --- 17. ReassociatePass: null subst is tolerated when a chain folds to one leaf ---

    @Test
    void reassociateToleratesNullSubst() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new BinOp("%t1", "add", IrType.I32, new Var("%x", IrType.I32), new IntConst(1, IrType.I32), OpFlags.NONE),
                new BinOp("%t2", "add", IrType.I32, new Var("%t1", IrType.I32), new IntConst(-1, IrType.I32), OpFlags.NONE)
        ), new Ret(IrType.I32, new Var("%t2", IrType.I32)));
        assertDoesNotThrow(() -> ReassociatePass.reassociate(List.of(entry), List.of(new IrParam(IrType.I32, "%x")), null));
    }

    // --- 18. DseAndStoreForwardPass: no forwarding across mismatched widths ---

    @Test
    void dseDoesNotForwardAcrossWidthMismatch() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Alloca("%a", IrType.I64, 1, 8),
                new Store(IrType.I32, new IntConst(42, IrType.I32), new Var("%a", IrType.PTR)),
                new Load("%v", IrType.I64, new Var("%a", IrType.PTR), false, AtomicOrdering.NONE, 8)
        ), new Ret(IrType.I64, new Var("%v", IrType.I64)));
        List<IrBlock> out = DseAndStoreForwardPass.run(List.of(entry), new HashMap<>(), List.of());
        boolean hasStore = out.get(0).instructions().stream().anyMatch(i -> i instanceof Store);
        boolean hasLoad = out.get(0).instructions().stream().anyMatch(i -> i instanceof Load);
        assertTrue(hasStore, "store must not be eliminated when a wider load observes it");
        assertTrue(hasLoad, "load must remain when widths do not match");
    }

    // --- 19. DseAndStoreForwardPass: forwards across distinct GEP vars with same address ---

    @Test
    void dseForwardsAcrossDistinctGepsSameAddress() {
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new Alloca("%base", IrType.I8, 4, 4),
                new Gep("%p1", 4, new Var("%base", IrType.PTR), new IntConst(0, IrType.I64), OpFlags.NONE),
                new Gep("%p2", 4, new Var("%base", IrType.PTR), new IntConst(0, IrType.I64), OpFlags.NONE),
                new Store(IrType.I32, new IntConst(99, IrType.I32), new Var("%p1", IrType.PTR)),
                new Load("%v", IrType.I32, new Var("%p2", IrType.PTR), false, AtomicOrdering.NONE, 4)
        ), new Ret(IrType.I32, new Var("%v", IrType.I32)));
        List<IrBlock> out = DseAndStoreForwardPass.run(List.of(entry), new HashMap<>(), List.of());
        boolean hasLoad = out.get(0).instructions().stream().anyMatch(i -> i instanceof Load);
        assertFalse(hasLoad, "load from same address via distinct GEP should be forwarded");
        assertTrue(out.get(0).terminator() instanceof Ret r && r.value() instanceof IntConst ic && ic.value() == 99,
                "forwarded value should be the stored constant");
    }

    // --- 20. CorrelatedValuePropagationPass: backedge fact must not rewrite entry ---

    @Test
    void cvpDoesNotApplyBackedgeFactToEntry() {
        // Entry branches to loop, loop branches back to loop and to exit. Edge fact from loop->loop must not affect entry.
        IrBlock entry = new IrBlock("entry", List.of(), List.of(
                new ICmp("%c", "slt", IrType.I32, new Var("%n", IrType.I32), new IntConst(0, IrType.I32))
        ), new CondBr(new Var("%c", IrType.I1), "loop", "exit"));
        IrPhi phi = new IrPhi("%i", IrType.I32, List.of(
                new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                new IrIncoming(new Var("%i.next", IrType.I32), "loop")
        ));
        IrBlock loop = new IrBlock("loop", List.of(phi), List.of(
                new BinOp("%i.next", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32), OpFlags.NONE),
                new ICmp("%c2", "slt", IrType.I32, new Var("%i.next", IrType.I32), new Var("%n", IrType.I32))
        ), new CondBr(new Var("%c2", IrType.I1), "loop", "exit"));
        IrBlock exit = new IrBlock("exit", List.of(), List.of(),
                new Ret(IrType.I32, new IntConst(0, IrType.I32)));
        List<IrBlock> out = CorrelatedValuePropagationPass.run(List.of(entry, loop, exit), new HashMap<>(), List.of(new IrParam(IrType.I32, "%n")));
        // Entry terminator must remain a conditional branch (not rewritten to unconditional by a loop backedge fact).
        assertTrue(out.get(0).terminator() instanceof CondBr, "entry branch must not be rewritten using backedge facts");
    }

    // --- 21. VectorSupportAbi exposes indexVector and rearrangeOp entries ---

    @Test
    void vectorSupportAbiHasIndexAndRearrangeEntries() {
        if (VectorSupportAbi.hasOp("indexVector")) {
            assertNotNull(VectorSupportAbi.methodTypeDesc("indexVector"));
            // lane type for indexVector is Class on JDK 25, but int basicType on JDK 27+
            assertEquals(Runtime.version().feature() < 27, VectorSupportAbi.laneTypeIsClass("indexVector"));
        }
        if (VectorSupportAbi.hasOp("rearrangeOp")) {
            assertNotNull(VectorSupportAbi.methodTypeDesc("rearrangeOp"));
            // lane type for rearrangeOp is Class on JDK 25, but int basicType on JDK 27+
            assertEquals(Runtime.version().feature() < 27, VectorSupportAbi.laneTypeIsClass("rearrangeOp"));
        }
        // shuffleToVector may not exist on JDK 25, so hasOp is allowed to be false
        // but calling hasOp must not throw
        assertDoesNotThrow(() -> VectorSupportAbi.hasOp("shuffleToVector"));
    }

    // --- 22. IntrinsicEmitter compare/blend guard on real emitter copy ---

    @Test
    void intrinsicEmitterCompareBlendGuard() throws Exception {
        // A real Vs* emitter copy with null compareDesc must report unsupported and throw on emit.
        Object emitter = intrinsic.vector.IntrinsicFloat8.emitter();
        Class<?> rec = emitter.getClass();
        java.lang.reflect.RecordComponent[] comps = rec.getRecordComponents();
        Object[] args = new Object[comps.length];
        for (int i = 0; i < comps.length; i++) {
            java.lang.reflect.Method acc = comps[i].getAccessor();
            acc.setAccessible(true);
            args[i] = acc.invoke(emitter);
            if (comps[i].getName().equals("compareDesc")) args[i] = null;
        }
        java.lang.reflect.Constructor<?> ctor = rec.getDeclaredConstructors()[0];
        ctor.setAccessible(true);
        Object broken = ctor.newInstance(args);
        VectorKernelGenerator.IntrinsicEmitter ie = (VectorKernelGenerator.IntrinsicEmitter) broken;
        assertFalse(ie.hasCompareBlend());
        java.lang.classfile.CodeBuilder cb = null;
        assertThrows(UnsupportedOperationException.class, () -> ie.emitCompareF32Vec(cb, 0, 0, 1, 2));
    }

    // --- 23. LlvmToBytecodeCompiler accepts LLVM 20 minimumnum/maximumnum names ---

    @Test
    void compilerAcceptsLlvm20MinMaxNumNames() throws Throwable {
        String ir = """
                define float @f(float %a, float %b) {
                entry:
                  %r = call float @llvm.minimumnum.f32(float %a, float %b)
                  ret float %r
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        float out = (float) mh.invokeExact(3.0f, 2.0f);
        assertEquals(2.0f, out);
        String ir2 = """
                define double @g(double %a, double %b) {
                entry:
                  %r = call double @llvm.maximumnum.f64(double %a, double %b)
                  ret double %r
                }
                """;
        MethodHandle mh2 = LlvmToBytecodeCompiler.compileIr(ir2, "g");
        double out2 = (double) mh2.invokeExact(3.0d, 2.0d);
        assertEquals(3.0d, out2);
    }

    // --- 24. Min/max intrinsic arg guard rejects bad arity ---

    @Test
    void compilerRejectsBadMinMaxArity() {
        String ir = """
                define float @bad(float %a) {
                entry:
                  %r = call float @llvm.minnum.f32(float %a)
                  ret float %r
                }
                """;
        assertThrows(Throwable.class, () -> LlvmToBytecodeCompiler.compileIr(ir, "bad"));
    }
    // --- Helpers ---

    private static BinOp findBinOp(IrBlock block, String dest) {
        return block.instructions().stream()
                .filter(i -> i instanceof BinOp b && b.dest().equals(dest))
                .map(i -> (BinOp) i)
                .findFirst().orElse(null);
    }

    private static Cast findCast(IrBlock block, String dest) {
        return block.instructions().stream()
                .filter(i -> i instanceof Cast c && c.dest().equals(dest))
                .map(i -> (Cast) i)
                .findFirst().orElse(null);
    }
}

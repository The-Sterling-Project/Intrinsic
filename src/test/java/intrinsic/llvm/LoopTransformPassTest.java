package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.pass.BasicAA;
import intrinsic.llvm.pass.BasicAA.AliasResult;
import intrinsic.llvm.pass.LicmAndUnswitchPass;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LoopTransformPassTest {

    @Test
    void basicAAClassifiesAllocasOffsetsAndNoAliasParams() {
        String ir = """
                define void @aa_probe(ptr noalias %a, ptr noalias %b, ptr %c, ptr %d) {
                entry:
                  %x = alloca [4 x float], align 4
                  %y = alloca [4 x float], align 4
                  %x0 = getelementptr inbounds float, ptr %x, i64 0
                  %x1 = getelementptr inbounds float, ptr %x, i64 1
                  %x0_dup = getelementptr inbounds i8, ptr %x, i64 0
                  %a_cast = bitcast ptr %a to ptr
                  %a4 = getelementptr inbounds float, ptr %a_cast, i64 1
                  ret void
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        BasicAA aa = new BasicAA(fn.blocks(), fn.params(), Map.of());

        Var x0 = new Var("%x0", IrType.PTR);
        Var x1 = new Var("%x1", IrType.PTR);
        Var x0Dup = new Var("%x0_dup", IrType.PTR);
        Var y = new Var("%y", IrType.PTR);
        Var a = new Var("%a", IrType.PTR);
        Var a4 = new Var("%a4", IrType.PTR);
        Var b = new Var("%b", IrType.PTR);
        Var c = new Var("%c", IrType.PTR);
        Var d = new Var("%d", IrType.PTR);

        assertEquals(AliasResult.MUST_ALIAS, aa.alias(x0, 4, x0Dup, 4));
        assertEquals(AliasResult.NO_ALIAS, aa.alias(x0, 4, x1, 4));
        assertEquals(AliasResult.NO_ALIAS, aa.alias(x0, 4, y, 4));
        assertEquals(AliasResult.NO_ALIAS, aa.alias(x0, 4, a, 4));
        assertEquals(AliasResult.NO_ALIAS, aa.alias(a, 4, a4, 4));
        assertEquals(AliasResult.NO_ALIAS, aa.alias(a, 4, b, 4));
        assertEquals(AliasResult.MAY_ALIAS, aa.alias(c, 4, d, 4));
    }

    @Test
    void unrotatedO0WhileLoopRotatedAndVectorized() throws Throwable {
        String ir = """
                define float @while_sum_o0(ptr noalias %a, i32 %n) {
                entry:
                  %a.addr = alloca ptr, align 8
                  %n.addr = alloca i32, align 4
                  %sum.addr = alloca float, align 4
                  %i.addr = alloca i32, align 4
                  store ptr %a, ptr %a.addr, align 8
                  store i32 %n, ptr %n.addr, align 4
                  store float 0.0, ptr %sum.addr, align 4
                  store i32 0, ptr %i.addr, align 4
                  br label %while.cond

                while.cond:
                  %i0 = load i32, ptr %i.addr, align 4
                  %n0 = load i32, ptr %n.addr, align 4
                  %cmp = icmp slt i32 %i0, %n0
                  br i1 %cmp, label %while.body, label %while.end

                while.body:
                  %base = load ptr, ptr %a.addr, align 8
                  %i1 = load i32, ptr %i.addr, align 4
                  %idx = sext i32 %i1 to i64
                  %gep = getelementptr inbounds float, ptr %base, i64 %idx
                  %val = load float, ptr %gep, align 4
                  %s = load float, ptr %sum.addr, align 4
                  %add = fadd fast float %s, %val
                  store float %add, ptr %sum.addr, align 4
                  %inc = add nsw i32 %i1, 1
                  store i32 %inc, ptr %i.addr, align 4
                  br label %while.cond

                while.end:
                  %res = load float, ptr %sum.addr, align 4
                  ret float %res
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        long selfLoops = opt.blocks().stream()
                .filter(b -> b.terminator() instanceof LlvmIr.CondBr cbr
                        && (cbr.trueTarget().equals(b.label()) || cbr.falseTarget().equals(b.label())))
                .count();
        assertEquals(1, selfLoops, "Expected LoopRotatePass + CfgSimplifyPass to collapse loop to one self-loop block");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "while_sum_o0");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), "Expected HyperLane to vectorize rotated while loop, got: " + report);

        int n = 1024;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            float expected = 0.0f;
            for (int i = 0; i < n; i++) {
                float v = (i % 17) * 0.25f;
                a.setAtIndex(ValueLayout.JAVA_FLOAT, i, v);
                expected += v;
            }
            assertEquals(expected, (float) mh.invokeExact(a.address(), n), 1e-2f);
            assertEquals(0.0f, (float) mh.invokeExact(a.address(), 0), 0.0f);
        }
    }

    @Test
    void licmHoistsInvariantDivisionAndNoAliasLoad() throws Throwable {
        String ir = """
                define void @scale_inv(ptr noalias %dst, ptr noalias %src, ptr noalias %gainPtr, float %norm, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %exit

                loop:
                  %i = phi i32 [ 0, %entry ], [ %inc, %loop ]
                  %idx = sext i32 %i to i64
                  %inv = fdiv float 1.0, %norm
                  %g = load float, ptr %gainPtr, align 4
                  %scale = fmul float %inv, %g
                  %sp = getelementptr inbounds float, ptr %src, i64 %idx
                  %x = load float, ptr %sp, align 4
                  %y = fmul float %x, %scale
                  %dp = getelementptr inbounds float, ptr %dst, i64 %idx
                  store float %y, ptr %dp, align 4
                  %inc = add nsw i32 %i, 1
                  %cmp = icmp slt i32 %inc, %n
                  br i1 %cmp, label %loop, label %exit

                exit:
                  ret void
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        IrBlock loopBlock = opt.blocks().stream()
                .filter(b -> b.label().equals("loop"))
                .findFirst()
                .orElseThrow();
        assertTrue(loopBlock.instructions().stream().noneMatch(inst -> inst instanceof BinOp b && "fdiv".equals(b.op())),
                "Expected loop-invariant fdiv to be hoisted out of loop");
        assertTrue(loopBlock.instructions().stream().noneMatch(inst -> inst instanceof Load ld && ld.addr().equals(new Var("%gainPtr", IrType.PTR))),
                "Expected noalias invariant load *gainPtr to be hoisted out of loop");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "scale_inv");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), "Expected HyperLane to vectorize LICM-hoisted scale_inv loop, got: " + report);

        int n = 256;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment dst = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            MemorySegment src = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            MemorySegment gain = arena.allocate(ValueLayout.JAVA_FLOAT, 1);
            gain.set(ValueLayout.JAVA_FLOAT, 0, 3.0f);
            float norm = 2.0f;
            for (int i = 0; i < n; i++) {
                src.setAtIndex(ValueLayout.JAVA_FLOAT, i, i + 1.0f);
            }
            mh.invokeExact(dst.address(), src.address(), gain.address(), norm, n);
            for (int i = 0; i < n; i++) {
                assertEquals((i + 1.0f) * 1.5f, dst.getAtIndex(ValueLayout.JAVA_FLOAT, i), 1e-5f);
            }
        }
    }

    @Test
    void licmDoesNotHoistMayAliasLoad() {
        String ir = """
                define void @may_alias_loop(ptr %dst, ptr %gainPtr, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %exit

                loop:
                  %i = phi i32 [ 0, %entry ], [ %inc, %loop ]
                  %idx = sext i32 %i to i64
                  %g = load float, ptr %gainPtr, align 4
                  %dp = getelementptr inbounds float, ptr %dst, i64 %idx
                  store float %g, ptr %dp, align 4
                  %inc = add nsw i32 %i, 1
                  %cmp = icmp slt i32 %inc, %n
                  br i1 %cmp, label %loop, label %exit

                exit:
                  ret void
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> hoisted = LicmAndUnswitchPass.hoistLoopInvariants(fn.blocks(), fn.params(), Map.of());
        IrBlock loopBlock = hoisted.stream()
                .filter(b -> b.label().equals("loop"))
                .findFirst()
                .orElseThrow();
        boolean stillHasLoad = loopBlock.instructions().stream()
                .anyMatch(inst -> inst instanceof Load ld && ld.addr().equals(new Var("%gainPtr", IrType.PTR)));
        assertTrue(stillHasLoad, "MAY_ALIAS load must stay inside the loop");
    }

    @Test
    void loopUnswitchSpecializesAndVectorizesBothPaths() throws Throwable {
        String ir = """
                define void @conditional_scale(ptr noalias %dst, ptr noalias %src, float %k, float %bias, i1 %useScale, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %exit

                loop:
                  %i = phi i32 [ 0, %entry ], [ %inc, %latch ]
                  %idx = sext i32 %i to i64
                  %sp = getelementptr inbounds float, ptr %src, i64 %idx
                  %x = load float, ptr %sp, align 4
                  br i1 %useScale, label %scaled, label %plain

                scaled:
                  %st = fmul float %x, %k
                  %sx = fsub float %st, %bias
                  br label %latch

                plain:
                  %pt = fadd float %x, %k
                  %px = fmul float %pt, %bias
                  br label %latch

                latch:
                  %val = phi float [ %sx, %scaled ], [ %px, %plain ]
                  %dp = getelementptr inbounds float, ptr %dst, i64 %idx
                  store float %val, ptr %dp, align 4
                  %inc = add nsw i32 %i, 1
                  %cmp = icmp slt i32 %inc, %n
                  br i1 %cmp, label %loop, label %exit

                exit:
                  ret void
                }
                """;
        IrFunction unswitched = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        long selfLoops = unswitched.blocks().stream()
                .filter(b -> b.terminator() instanceof LlvmIr.CondBr cbr
                        && (cbr.trueTarget().equals(b.label()) || cbr.falseTarget().equals(b.label())))
                .count();
        assertEquals(2, selfLoops, "Expected unswitching + CfgSimplifyPass to produce 2 single-block loops");

        MethodHandle mhTrue = LlvmToBytecodeCompiler.compileIrSpecialized(
                ir, "conditional_scale", Map.of("%useScale", new IntConst(1L, IrType.I1)));
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized(),
                "Expected HyperLane to vectorize useScale=true loop");

        MethodHandle mhFalse = LlvmToBytecodeCompiler.compileIrSpecialized(
                ir, "conditional_scale", Map.of("%useScale", new IntConst(0L, IrType.I1)));
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized(),
                "Expected HyperLane to vectorize useScale=false loop");

        MethodHandle mhDyn = LlvmToBytecodeCompiler.compileIr(ir, "conditional_scale");

        int n = 256;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment src = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            MemorySegment dst = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            for (int i = 0; i < n; i++) {
                src.setAtIndex(ValueLayout.JAVA_FLOAT, i, i + 0.5f);
            }
            float k = 2.5f;
            float bias = 1.25f;

            mhTrue.invokeExact(dst.address(), src.address(), k, bias, n);
            for (int i = 0; i < n; i++) {
                assertEquals((i + 0.5f) * k - bias, dst.getAtIndex(ValueLayout.JAVA_FLOAT, i), 1e-5f);
            }

            mhFalse.invokeExact(dst.address(), src.address(), k, bias, n);
            for (int i = 0; i < n; i++) {
                assertEquals(((i + 0.5f) + k) * bias, dst.getAtIndex(ValueLayout.JAVA_FLOAT, i), 1e-5f);
            }

            mhDyn.invokeExact(dst.address(), src.address(), k, bias, 1, n);
            assertEquals(1.5f * k - bias, dst.getAtIndex(ValueLayout.JAVA_FLOAT, 1), 1e-5f);

            mhDyn.invokeExact(dst.address(), src.address(), k, bias, 0, n);
            assertEquals((1.5f + k) * bias, dst.getAtIndex(ValueLayout.JAVA_FLOAT, 1), 1e-5f);
        }
    }
}

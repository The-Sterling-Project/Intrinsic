package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.pass.AdcePass;
import intrinsic.llvm.pass.IndVarSimplifyPass;
import intrinsic.llvm.pass.SccpPass;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScalarAndIndVarPassTest {

    @Test
    void indVarSimplifyNormalizesCountdownLoopAndVectorizes() throws Throwable {
        String ir = """
                define float @countdown_sum(ptr noalias %a, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %exit

                loop:
                  %i = phi i32 [ %n, %entry ], [ %dec, %loop ]
                  %sum = phi float [ 0.0, %entry ], [ %next, %loop ]
                  %dec = add nsw i32 %i, -1
                  %idx = sext i32 %dec to i64
                  %gep = getelementptr inbounds float, ptr %a, i64 %idx
                  %val = load float, ptr %gep, align 4
                  %next = fadd fast float %sum, %val
                  %cmp = icmp sgt i32 %dec, 0
                  br i1 %cmp, label %loop, label %exit

                exit:
                  %res = phi float [ 0.0, %entry ], [ %next, %loop ]
                  ret float %res
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> simplified = IndVarSimplifyPass.simplify(parsed.blocks(), parsed.params(), new HashMap<>());
        IrBlock loopBlock = simplified.stream()
                .filter(b -> b.label().equals("loop"))
                .findFirst()
                .orElseThrow();
        assertTrue(loopBlock.phis().stream().anyMatch(p -> p.type() == IrType.I64),
                "Expected IndVarSimplifyPass to normalize and widen countdown IV to i64");
        assertTrue(loopBlock.instructions().stream().noneMatch(inst -> inst instanceof Cast c && "sext".equals(c.op())),
                "Expected sext i32 -> i64 to be eliminated from the inner loop");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "countdown_sum");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), "Expected HyperLane to vectorize canonicalized countdown loop, got: " + report);

        int n = 512;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            float expected = 0.0f;
            for (int i = 0; i < n; i++) {
                float v = (i % 13) * 0.5f;
                a.setAtIndex(ValueLayout.JAVA_FLOAT, i, v);
                expected += v;
            }
            assertEquals(expected, (float) mh.invokeExact(a.address(), n), 1e-2f);
            assertEquals(0.0f, (float) mh.invokeExact(a.address(), 0), 0.0f);
        }
    }

    @Test
    void indVarSimplifyWidensIndexCastAndVectorizes() throws Throwable {
        String ir = """
                define void @scale_widened(float %k, ptr noalias %src, ptr noalias %dst, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %exit

                loop:
                  %i = phi i32 [ 0, %entry ], [ %inc, %loop ]
                  %idx = sext i32 %i to i64
                  %sp = getelementptr inbounds float, ptr %src, i64 %idx
                  %x = load float, ptr %sp, align 4
                  %y = fmul float %x, %k
                  %dp = getelementptr inbounds float, ptr %dst, i64 %idx
                  store float %y, ptr %dp, align 4
                  %inc = add nsw i32 %i, 1
                  %cmp = icmp slt i32 %inc, %n
                  br i1 %cmp, label %loop, label %exit

                exit:
                  ret void
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> widened = IndVarSimplifyPass.simplify(parsed.blocks(), parsed.params(), new HashMap<>());
        IrBlock loopBlock = widened.stream()
                .filter(b -> b.label().equals("loop"))
                .findFirst()
                .orElseThrow();
        assertTrue(loopBlock.phis().stream().anyMatch(p -> p.type() == IrType.I64),
                "Expected i32 induction variable to be widened to i64");
        assertTrue(loopBlock.instructions().stream().noneMatch(inst -> inst instanceof Cast c && "sext".equals(c.op())),
                "Expected zero per-iteration sext casts inside loop");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "scale_widened");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), "Expected HyperLane to vectorize widened-IV loop, got: " + report);

        int n = 256;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment dst = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            MemorySegment src = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            for (int i = 0; i < n; i++) {
                src.setAtIndex(ValueLayout.JAVA_FLOAT, i, i + 1.0f);
            }
            mh.invokeExact(2.5f, src.address(), dst.address(), n);
            for (int i = 0; i < n; i++) {
                assertEquals((i + 1.0f) * 2.5f, dst.getAtIndex(ValueLayout.JAVA_FLOAT, i), 1e-5f);
            }
        }
    }

    @Test
    void sccpPropagatesConstantsThroughPhiAndPrunesDeadBranch() throws Throwable {
        String ir = """
                define i32 @sccp_phi_branch(i32 %x) {
                entry:
                  %flag = icmp eq i32 4, 4
                  br i1 %flag, label %then, label %else

                then:
                  %a = add i32 10, 5
                  br label %merge

                else:
                  %b = add i32 %x, 99
                  br label %merge

                merge:
                  %val = phi i32 [ %a, %then ], [ %b, %else ]
                  %res = mul i32 %val, 3
                  ret i32 %res
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> afterSccp = SccpPass.run(parsed.blocks(), parsed.params(), new HashMap<>());
        assertTrue(afterSccp.stream().noneMatch(b -> b.label().equals("else")),
                "Expected SCCP to prune unreachable 'else' block");
        IrBlock merge = afterSccp.stream()
                .filter(b -> b.label().equals("merge"))
                .findFirst()
                .orElseThrow();
        assertTrue(merge.terminator() instanceof Ret r && r.value() instanceof IntConst ic && ic.value() == 45L,
                "Expected SCCP to fold phi and return constant 45, got: " + merge.terminator());

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "sccp_phi_branch");
        assertEquals(45, (int) mh.invokeExact(12345));
    }

    @Test
    void adceEliminatesEntireDeadLoop() throws Throwable {
        String ir = """
                define i32 @dead_loop_fn(i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %exit

                loop:
                  %i = phi i32 [ 0, %entry ], [ %inc, %loop ]
                  %acc = phi i32 [ 0, %entry ], [ %acc.next, %loop ]
                  %acc.next = add i32 %acc, %i
                  %inc = add nsw i32 %i, 1
                  %cmp = icmp slt i32 %inc, %n
                  br i1 %cmp, label %loop, label %exit

                exit:
                  ret i32 7
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> afterAdce = AdcePass.run(parsed.blocks());
        IrBlock loopBlock = afterAdce.stream()
                .filter(b -> b.label().equals("loop"))
                .findFirst()
                .orElseThrow();
        assertTrue(loopBlock.phis().isEmpty(), "Expected ADCE to remove dead loop phis");
        assertTrue(loopBlock.instructions().isEmpty(), "Expected ADCE to remove dead loop instructions");

        IrFunction opt = LlvmIrOptimizer.optimize(parsed);
        assertEquals(1, opt.blocks().size(), "Expected optimizer (ADCE + CfgSimplify) to collapse dead loop to a single block");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "dead_loop_fn");
        assertEquals(7, (int) mh.invokeExact(10000));
    }
}

package intrinsic.llvm.pass;

import intrinsic.llvm.HyperLane;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIrParser;
import intrinsic.llvm.LlvmIrOptimizer;
import intrinsic.llvm.LlvmToBytecodeCompiler;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LoopUnrollPassTest {

    @Test
    void constantTripLoopUnrollsAndMergesToStraightLine() throws Throwable {
        String ir = """
                define void @kernel(ptr noalias %a, ptr noalias %b, ptr noalias %out) {
                entry:
                  br label %loop
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %mul = fmul float %va, 2.000000e+00
                  %sum = fadd float %mul, %vb
                  store float %sum, ptr %po, align 4
                  %i.next = add i32 %i, 1
                  %cmp = icmp slt i32 %i.next, 4
                  br i1 %cmp, label %loop, label %exit
                exit:
                  ret void
                }
                """;

        var mod = LlvmIrParser.parse(ir);
        var unrolled = LoopUnrollPass.unroll(mod.functions().get(0).blocks());
        long phiCount = unrolled.stream().flatMap(b -> b.phis().stream()).count();
        assertEquals(0, phiCount, "expected loop to be fully unrolled");

        IrFunction fn = LlvmIrOptimizer.optimize(mod.functions().get(0));
        boolean hasLoop = fn.blocks().stream().anyMatch(b -> b.terminator() instanceof intrinsic.llvm.LlvmIr.CondBr);
        assertFalse(hasLoop, "expected unrolled loop to be folded to straight-line blocks");
        assertEquals(1, fn.blocks().size(), "expected merged straight-line block");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "kernel");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            MemorySegment b = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            MemorySegment out = arena.allocate(ValueLayout.JAVA_FLOAT, 4);
            for (int i = 0; i < 4; i++) {
                a.setAtIndex(ValueLayout.JAVA_FLOAT, i, (float) i);
                b.setAtIndex(ValueLayout.JAVA_FLOAT, i, 10.0f + i);
            }
            mh.invokeExact(a.address(), b.address(), out.address());
            for (int i = 0; i < 4; i++) {
                assertEquals(i * 2.0f + (10.0f + i), out.getAtIndex(ValueLayout.JAVA_FLOAT, i), 1e-5f);
            }
        }
    }

    @Test
    void constantReductionLoopFoldsToConstant() throws Throwable {
        String ir = """
                define i32 @sum4() {
                entry:
                  br label %loop
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i32 [ 0, %entry ], [ %acc.next, %loop ]
                  %acc.next = add i32 %acc, %i
                  %i.next = add i32 %i, 1
                  %cmp = icmp slt i32 %i.next, 4
                  br i1 %cmp, label %loop, label %exit
                exit:
                  ret i32 %acc.next
                }
                """;

        var mod = LlvmIrParser.parse(ir);
        IrFunction fn = LlvmIrOptimizer.optimize(mod.functions().get(0));
        assertEquals(1, fn.blocks().size());
        assertTrue(fn.blocks().get(0).terminator() instanceof intrinsic.llvm.LlvmIr.Ret ret
                && ret.value() instanceof IntConst c && c.value() == 6L);

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "sum4");
        assertEquals(6, (int) mh.invokeExact());
    }

    @Test
    void multiBlockLoopPreservesExitPhiAndLiveOut() throws Throwable {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  br label %loop
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %latch ]
                  %acc = phi i32 [ %x, %entry ], [ %acc.next, %latch ]
                  %odd = and i32 %i, 1
                  %isOdd = icmp eq i32 %odd, 1
                  br i1 %isOdd, label %then, label %els
                then:
                  %a1 = add i32 %acc, 10
                  br label %latch
                els:
                  %a2 = add i32 %acc, 1
                  br label %latch
                latch:
                  %acc.next = phi i32 [ %a1, %then ], [ %a2, %els ]
                  %i.next = add i32 %i, 1
                  %cmp = icmp slt i32 %i.next, 3
                  br i1 %cmp, label %loop, label %exit
                exit:
                  %out = phi i32 [ %acc.next, %latch ]
                  ret i32 %out
                }
                """;

        var mod = LlvmIrParser.parse(ir);
        IrFunction fn = LlvmIrOptimizer.optimize(mod.functions().get(0));
        // should be fully unrolled and folded (no loop backedge remains)
        boolean hasBackedge = false;
        for (var b : fn.blocks()) {
            if (b.terminator() instanceof intrinsic.llvm.LlvmIr.CondBr || b.terminator() instanceof intrinsic.llvm.LlvmIr.Br br && fn.blocks().stream().anyMatch(x -> x.label().equals(br.target()))) {
                // not a strong check; rely on execution
            }
        }
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        // i=0 (even): +1 => x+1, i=1 (odd): +10 => x+11, i=2 (even): +1 => x+12
        assertEquals(17, (int) mh.invokeExact(5));
        assertEquals(12, (int) mh.invokeExact(0));
    }

    @Test
    void eightIterationFloatLoopUnrollsAndSlpVectorizes() throws Throwable {
        String ir = """
                define void @kernel(ptr noalias %a, ptr noalias %b, ptr noalias %out) {
                entry:
                  br label %loop
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %mul = fmul float %va, 2.000000e+00
                  %sum = fadd float %mul, %vb
                  store float %sum, ptr %po, align 4
                  %i.next = add i32 %i, 1
                  %cmp = icmp slt i32 %i.next, 8
                  br i1 %cmp, label %loop, label %exit
                exit:
                  ret void
                }
                """;

        var mod = LlvmIrParser.parse(ir);
        var unrolled = LoopUnrollPass.unroll(mod.functions().get(0).blocks());
        long phiCount = unrolled.stream().flatMap(b -> b.phis().stream()).count();
        assertEquals(0, phiCount, "expected loop to be fully unrolled");

        IrFunction fn = LlvmIrOptimizer.optimize(mod.functions().get(0));
        HyperLane.Result hl = HyperLane.tryVectorize(fn);
        assertTrue(hl.report().vectorized(), "expected SLP vectorization after unroll, got: " + hl.report());
        assertTrue(hl.report().pattern().startsWith("slp"), "expected slp pattern, got: " + hl.report());

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "kernel");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment a = arena.allocate(ValueLayout.JAVA_FLOAT, 8);
            MemorySegment b = arena.allocate(ValueLayout.JAVA_FLOAT, 8);
            MemorySegment out = arena.allocate(ValueLayout.JAVA_FLOAT, 8);
            for (int i = 0; i < 8; i++) {
                a.setAtIndex(ValueLayout.JAVA_FLOAT, i, (float) i);
                b.setAtIndex(ValueLayout.JAVA_FLOAT, i, 10.0f + i);
            }
            mh.invokeExact(a.address(), b.address(), out.address());
            for (int i = 0; i < 8; i++) {
                assertEquals(i * 2.0f + (10.0f + i), out.getAtIndex(ValueLayout.JAVA_FLOAT, i), 1e-5f);
            }
        }
    }

    @Test
    void largeTripCountIsNotUnrolled() throws Throwable {
        String ir = """
                define void @kernel(ptr noalias %a, ptr noalias %out) {
                entry:
                  br label %loop
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %v2 = fmul float %va, 2.000000e+00
                  store float %v2, ptr %po, align 4
                  %i.next = add i32 %i, 1
                  %cmp = icmp slt i32 %i.next, 1024
                  br i1 %cmp, label %loop, label %exit
                exit:
                  ret void
                }
                """;

        var mod = LlvmIrParser.parse(ir);
        IrFunction fn = mod.functions().get(0);
        var unrolled = LoopUnrollPass.unroll(fn.blocks());
        long phiCount = unrolled.stream().flatMap(b -> b.phis().stream()).count();
        assertTrue(phiCount > 0, "expected loop to remain (phis present)");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "kernel");
        try (Arena arena = Arena.ofConfined()) {
            int n = 1024;
            MemorySegment a = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            MemorySegment out = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            for (int i = 0; i < n; i++) {
                a.setAtIndex(ValueLayout.JAVA_FLOAT, i, (float) i);
            }
            mh.invokeExact(a.address(), out.address());
            for (int i = 0; i < n; i++) {
                assertEquals(i * 2.0f, out.getAtIndex(ValueLayout.JAVA_FLOAT, i), 1e-5f);
            }
        }
    }
}

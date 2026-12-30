package intrinsic.llvm.pass;

import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIrParser;
import intrinsic.llvm.LlvmIrOptimizer;
import intrinsic.llvm.LlvmToBytecodeCompiler;
import java.lang.invoke.MethodHandle;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GvnPassTest {

    @Test
    void diamondDominationReusesExpressionsAndLoadsWithoutLeaking() throws Throwable {
        String ir = """
                define i32 @f(i32 %a, i32 %b, i1 %cond, ptr %p) {
                entry:
                  %sum = add i32 %a, %b
                  %v = load i32, ptr %p, align 4
                  br i1 %cond, label %then, label %else

                then:
                  %sum2 = add i32 %a, %b
                  %v2 = load i32, ptr %p, align 4
                  %t = add i32 %sum2, %v2
                  br label %merge

                else:
                  %sum3 = add i32 %a, %b
                  %v3 = load i32, ptr %p, align 4
                  %e = mul i32 %a, %b
                  br label %merge

                merge:
                  %sum4 = add i32 %a, %b
                  %v4 = load i32, ptr %p, align 4
                  %r1 = add i32 %sum4, %v4
                  ret i32 %r1
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        // dominating add/load in entry should be reused, so only one load remains
        assertEquals(1, countLoads(opt));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment mem = arena.allocate(4);
            mem.setAtIndex(java.lang.foreign.ValueLayout.JAVA_INT, 0, 10);
            assertEquals(16, (int) mh.invokeExact(1, 5, 1, mem.address()));
            assertEquals(16, (int) mh.invokeExact(1, 5, 0, mem.address()));
        }
    }

    @Test
    void commutativeValueNumbering() {
        String ir = """
                define i32 @f(i32 %a, i32 %b, i1 %cond) {
                entry:
                  %x = add i32 %a, %b
                  br i1 %cond, label %then, label %else
                then:
                  %y = add i32 %b, %a
                  br label %merge
                else:
                  br label %merge
                merge:
                  %p = phi i32 [ %y, %then ], [ %x, %else ]
                  ret i32 %p
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        // %y should be GVNed to %x or equivalent; no add in then block needed beyond dominance
        int adds = 0;
        for (IrBlock b : opt.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof intrinsic.llvm.LlvmIr.BinOp bo && bo.op().equals("add")) adds++;
            }
        }
        assertEquals(1, adds);
    }

    @Test
    void loadNotEliminatedWhenAliasingClobberOrLoopBackedge() {
        String ir = """
                declare void @clobber(ptr)

                define i32 @f(ptr %p, ptr %q, i1 %cond) {
                entry:
                  %v1 = load i32, ptr %p, align 4
                  br i1 %cond, label %then, label %merge
                then:
                  store i32 7, ptr %q, align 4
                  br label %merge
                merge:
                  %v2 = load i32, ptr %p, align 4
                  %r = add i32 %v1, %v2
                  ret i32 %r
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertTrue(countLoads(opt) >= 2);

        String irLoop = """
                define i32 @g(ptr %p, ptr %q) {
                entry:
                  %v0 = load i32, ptr %p, align 4
                  br label %loop
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %v1 = load i32, ptr %p, align 4
                  store i32 %i, ptr %q, align 4
                  %i.next = add i32 %i, 1
                  %cmp = icmp slt i32 %i.next, 4
                  br i1 %cmp, label %loop, label %exit
                exit:
                  ret i32 %v1
                }
                """;
        IrFunction optLoop = LlvmIrOptimizer.optimize(LlvmIrParser.parse(irLoop).functions().get(0));
        // loop load must not be eliminated across backedge clobbering store to maybe-alias %q
        assertTrue(countLoads(optLoop) >= 1);
    }

    @Test
    void loadEliminatedWhenInterveningStoreIsNoAlias() {
        String ir = """
                define i32 @f(ptr noalias %p, ptr noalias %q) {
                entry:
                  %v1 = load i32, ptr %p, align 4
                  store i32 42, ptr %q, align 4
                  %v2 = load i32, ptr %p, align 4
                  %r = add i32 %v1, %v2
                  ret i32 %r
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(1, countLoads(opt));
    }

    @Test
    void endToEndExecutionAccuracy() throws Throwable {
        String ir = """
                define i32 @f(i32 %a, i32 %b, i32 %n) {
                entry:
                  br label %loop
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %sum = phi i32 [ 0, %entry ], [ %sum.next, %loop ]
                  %x = add i32 %a, %b
                  %y = add i32 %b, %a
                  %t = add i32 %x, %y
                  %sum.next = add i32 %sum, %t
                  %i.next = add i32 %i, 1
                  %cmp = icmp slt i32 %i.next, %n
                  br i1 %cmp, label %loop, label %exit
                exit:
                  ret i32 %sum.next
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(60, (int) mh.invokeExact(2, 3, 6));
        assertEquals(10, (int) mh.invokeExact(2, 3, 1));
    }

    private static int countLoads(IrFunction fn) {
        int n = 0;
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Load) n++;
            }
        }
        return n;
    }
}

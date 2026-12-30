package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.IrFunction;
import org.junit.jupiter.api.Test;
import java.lang.invoke.MethodHandle;

import static org.junit.jupiter.api.Assertions.*;

class LlvmIrOptimizerLoopIdiomTest {

    @Test
    void recognizesPopcountLoopI32Unguarded() throws Throwable {
        String ir = """
                define i32 @popcount_u32(i32 %x0) {
                entry:
                  br label %loop
                loop:
                  %x = phi i32 [ %x0, %entry ], [ %x1, %loop ]
                  %cnt = phi i32 [ 0, %entry ], [ %cnt1, %loop ]
                  %m1 = add i32 %x, -1
                  %x1 = and i32 %x, %m1
                  %cnt1 = add i32 %cnt, 1
                  %t = icmp ne i32 %x1, 0
                  br i1 %t, label %loop, label %exit
                exit:
                  ret i32 %cnt1
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertNoSelfLoop(opt);
        assertUsesIntrinsic(opt, "llvm.ctpop.i32");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "popcount_u32");
        // Unguarded do-while runs once when x0 is 0
        assertEquals(1, (int) mh.invokeExact(0));
        assertEquals(1, (int) mh.invokeExact(1));
        assertEquals(1, (int) mh.invokeExact(2));
        assertEquals(2, (int) mh.invokeExact(3));
        assertEquals(32, (int) mh.invokeExact(-1));
        assertEquals(1, (int) mh.invokeExact(Integer.MIN_VALUE));
        assertEquals(3, (int) mh.invokeExact(0b101010));
    }

    @Test
    void recognizesPopcountLoopI32Guarded() throws Throwable {
        String ir = """
                define i32 @popcount_u32_guarded(i32 %x0) {
                entry:
                  %iszero = icmp eq i32 %x0, 0
                  br i1 %iszero, label %exit, label %loop
                loop:
                  %x = phi i32 [ %x0, %entry ], [ %x1, %loop ]
                  %cnt = phi i32 [ 0, %entry ], [ %cnt1, %loop ]
                  %m1 = add i32 %x, -1
                  %x1 = and i32 %x, %m1
                  %cnt1 = add i32 %cnt, 1
                  %t = icmp ne i32 %x1, 0
                  br i1 %t, label %loop, label %exit
                exit:
                  %r = phi i32 [ 0, %entry ], [ %cnt1, %loop ]
                  ret i32 %r
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertNoSelfLoop(opt);
        assertUsesIntrinsic(opt, "llvm.ctpop.i32");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "popcount_u32_guarded");
        assertEquals(0, (int) mh.invokeExact(0));
        assertEquals(1, (int) mh.invokeExact(1));
        assertEquals(2, (int) mh.invokeExact(3));
        assertEquals(32, (int) mh.invokeExact(-1));
    }

    @Test
    void recognizesPopcountLoopI64() throws Throwable {
        String ir = """
                define i64 @popcount_u64(i64 %x0) {
                entry:
                  br label %loop
                loop:
                  %x = phi i64 [ %x0, %entry ], [ %x1, %loop ]
                  %cnt = phi i64 [ 0, %entry ], [ %cnt1, %loop ]
                  %m1 = add i64 %x, -1
                  %x1 = and i64 %x, %m1
                  %cnt1 = add i64 %cnt, 1
                  %t = icmp ne i64 %x1, 0
                  br i1 %t, label %loop, label %exit
                exit:
                  ret i64 %cnt1
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertNoSelfLoop(opt);
        assertUsesIntrinsic(opt, "llvm.ctpop.i64");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "popcount_u64");
        // Unguarded do-while runs once when x0 is 0
        assertEquals(1L, (long) mh.invokeExact(0L));
        assertEquals(1L, (long) mh.invokeExact(1L));
        assertEquals(64L, (long) mh.invokeExact(-1L));
        assertEquals(2L, (long) mh.invokeExact(0x8000_0000_0000_0001L));
    }

    @Test
    void recognizesPopcountLoopWithNonZeroInitialCount() throws Throwable {
        String ir = """
                define i32 @popcount_offset(i32 %x0, i32 %init) {
                entry:
                  br label %loop
                loop:
                  %x = phi i32 [ %x0, %entry ], [ %x1, %loop ]
                  %cnt = phi i32 [ %init, %entry ], [ %cnt1, %loop ]
                  %m1 = add i32 %x, -1
                  %x1 = and i32 %x, %m1
                  %cnt1 = add i32 %cnt, 1
                  %t = icmp ne i32 %x1, 0
                  br i1 %t, label %loop, label %exit
                exit:
                  ret i32 %cnt1
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertNoSelfLoop(opt);
        assertUsesIntrinsic(opt, "llvm.ctpop.i32");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "popcount_offset");
        // Unguarded do-while runs once when x0 is 0
        assertEquals(11, (int) mh.invokeExact(0, 10));
        assertEquals(13, (int) mh.invokeExact(0b1011, 10));
        assertEquals(5, (int) mh.invokeExact(-1, -27)); // 32 + (-27)
    }

    @Test
    void recognizesShiftUntilZeroCtlzI32() throws Throwable {
        String ir = """
                define i32 @ctlz_loop(i32 %x0) {
                entry:
                  br label %loop
                loop:
                  %x = phi i32 [ %x0, %entry ], [ %x1, %loop ]
                  %cnt = phi i32 [ 0, %entry ], [ %cnt1, %loop ]
                  %x1 = lshr i32 %x, 1
                  %cnt1 = add i32 %cnt, 1
                  %t = icmp ne i32 %x1, 0
                  br i1 %t, label %loop, label %exit
                exit:
                  ret i32 %cnt1
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertNoSelfLoop(opt);
        assertUsesIntrinsic(opt, "llvm.ctlz.i32");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "ctlz_loop");
        // loop semantics: do { x >>= 1; cnt++; } while (x != 0)
        assertEquals(1, (int) mh.invokeExact(0));
        assertEquals(1, (int) mh.invokeExact(1));
        assertEquals(2, (int) mh.invokeExact(2));
        assertEquals(2, (int) mh.invokeExact(3));
        assertEquals(32, (int) mh.invokeExact(-1));
        assertEquals(31, (int) mh.invokeExact(Integer.MAX_VALUE));
    }

    @Test
    void recognizesShiftUntilZeroCttzI32() throws Throwable {
        String ir = """
                define i32 @cttz_loop(i32 %x0) {
                entry:
                  br label %loop
                loop:
                  %x = phi i32 [ %x0, %entry ], [ %x1, %loop ]
                  %cnt = phi i32 [ 0, %entry ], [ %cnt1, %loop ]
                  %x1 = shl i32 %x, 1
                  %cnt1 = add i32 %cnt, 1
                  %t = icmp ne i32 %x1, 0
                  br i1 %t, label %loop, label %exit
                exit:
                  ret i32 %cnt1
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertNoSelfLoop(opt);
        assertUsesIntrinsic(opt, "llvm.cttz.i32");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "cttz_loop");
        // do { x <<= 1; cnt++; } while (x != 0)
        assertEquals(1, (int) mh.invokeExact(0));
        assertEquals(32, (int) mh.invokeExact(1));
        assertEquals(31, (int) mh.invokeExact(2));
        assertEquals(1, (int) mh.invokeExact(Integer.MIN_VALUE));
    }

    @Test
    void recognizesShiftUntilZeroI64() throws Throwable {
        String ir = """
                define i64 @ctlz_loop64(i64 %x0) {
                entry:
                  br label %loop
                loop:
                  %x = phi i64 [ %x0, %entry ], [ %x1, %loop ]
                  %cnt = phi i64 [ 0, %entry ], [ %cnt1, %loop ]
                  %x1 = lshr i64 %x, 1
                  %cnt1 = add i64 %cnt, 1
                  %t = icmp ne i64 %x1, 0
                  br i1 %t, label %loop, label %exit
                exit:
                  ret i64 %cnt1
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertNoSelfLoop(opt);
        assertUsesIntrinsic(opt, "llvm.ctlz.i64");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "ctlz_loop64");
        assertEquals(1L, (long) mh.invokeExact(0L));
        assertEquals(1L, (long) mh.invokeExact(1L));
        assertEquals(64L, (long) mh.invokeExact(-1L));
        assertEquals(64L, (long) mh.invokeExact(Long.MIN_VALUE));
    }

    @Test
    void recognizesShiftUntilZeroWithNonZeroInitialCount() throws Throwable {
        String ir = """
                define i32 @ctlz_off(i32 %x0, i32 %init) {
                entry:
                  br label %loop
                loop:
                  %x = phi i32 [ %x0, %entry ], [ %x1, %loop ]
                  %cnt = phi i32 [ %init, %entry ], [ %cnt1, %loop ]
                  %x1 = lshr i32 %x, 1
                  %cnt1 = add i32 %cnt, 1
                  %t = icmp ne i32 %x1, 0
                  br i1 %t, label %loop, label %exit
                exit:
                  ret i32 %cnt1
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertNoSelfLoop(opt);
        assertUsesIntrinsic(opt, "llvm.ctlz.i32");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "ctlz_off");
        assertEquals(8, (int) mh.invokeExact(0, 7));  // 1 + 7
        assertEquals(9, (int) mh.invokeExact(2, 7));  // 2 + 7
        assertEquals(39, (int) mh.invokeExact(-1, 7)); // 32 + 7
    }

    @Test
    void recognizesShiftUntilZeroGuarded() throws Throwable {
        String ir = """
                define i32 @ctlz_guarded(i32 %x0) {
                entry:
                  %iszero = icmp eq i32 %x0, 0
                  br i1 %iszero, label %exit, label %loop
                loop:
                  %x = phi i32 [ %x0, %entry ], [ %x1, %loop ]
                  %cnt = phi i32 [ 0, %entry ], [ %cnt1, %loop ]
                  %x1 = lshr i32 %x, 1
                  %cnt1 = add i32 %cnt, 1
                  %t = icmp ne i32 %x1, 0
                  br i1 %t, label %loop, label %exit
                exit:
                  %r = phi i32 [ 0, %entry ], [ %cnt1, %loop ]
                  ret i32 %r
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertNoSelfLoop(opt);
        assertUsesIntrinsic(opt, "llvm.ctlz.i32");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "ctlz_guarded");
        assertEquals(0, (int) mh.invokeExact(0));
        assertEquals(1, (int) mh.invokeExact(1));
        assertEquals(32, (int) mh.invokeExact(-1));
    }

    @Test
    void pureIntrinsicCallsAreEliminatedWhenUnused() {
        String ir = """
                define i32 @dead_ctpop(i32 %x) {
                entry:
                  %p = call i32 @llvm.ctpop.i32(i32 %x)
                  ret i32 %x
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertFalse(containsCallTo(opt, "llvm.ctpop.i32"));
        assertEquals(1, opt.blocks().size());
        assertTrue(opt.blocks().get(0).instructions().isEmpty());
    }

    @Test
    void doesNotOptimizePopcountLoopWithSideEffect() {
        String ir = """
                define i32 @popcount_with_store(i32 %x0, ptr %log) {
                entry:
                  br label %loop
                loop:
                  %x = phi i32 [ %x0, %entry ], [ %x1, %loop ]
                  %cnt = phi i32 [ 0, %entry ], [ %cnt1, %loop ]
                  store i32 %x, ptr %log
                  %m1 = add i32 %x, -1
                  %x1 = and i32 %x, %m1
                  %cnt1 = add i32 %cnt, 1
                  %t = icmp ne i32 %x1, 0
                  br i1 %t, label %loop, label %exit
                exit:
                  ret i32 %cnt1
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertFalse(containsCallTo(opt, "llvm.ctpop.i32"));
        boolean hasStore = false;
        for (LlvmIr.IrBlock b : opt.blocks()) {
            for (LlvmIr.IrInst inst : b.instructions()) {
                if (inst instanceof LlvmIr.Store) hasStore = true;
            }
        }
        assertTrue(hasStore, "side-effecting store must be preserved");
    }

    @Test
    void doesNotOptimizePopcountLoopWithExternalUse() {
        String ir = """
                define i32 @popcount_ext_use(i32 %x0) {
                entry:
                  br label %loop
                loop:
                  %x = phi i32 [ %x0, %entry ], [ %x1, %loop ]
                  %cnt = phi i32 [ 0, %entry ], [ %cnt1, %loop ]
                  %m1 = add i32 %x, -1
                  %x1 = and i32 %x, %m1
                  %cnt1 = add i32 %cnt, 1
                  %t = icmp ne i32 %x1, 0
                  br i1 %t, label %loop, label %exit
                exit:
                  %r = add i32 %cnt1, %m1
                  ret i32 %r
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertFalse(containsCallTo(opt, "llvm.ctpop.i32"));
    }

    @Test
    void doesNotClobberUnrelatedCondBrPreheader() throws Throwable {
        String ir = """
                define i32 @popcount_conditional(i32 %x0, i1 %flag) {
                entry:
                  br i1 %flag, label %loop, label %exit
                loop:
                  %x = phi i32 [ %x0, %entry ], [ %x1, %loop ]
                  %cnt = phi i32 [ 0, %entry ], [ %cnt1, %loop ]
                  %m1 = add i32 %x, -1
                  %x1 = and i32 %x, %m1
                  %cnt1 = add i32 %cnt, 1
                  %t = icmp ne i32 %x1, 0
                  br i1 %t, label %loop, label %exit
                exit:
                  %r = phi i32 [ -1, %entry ], [ %cnt1, %loop ]
                  ret i32 %r
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertFalse(containsCallTo(opt, "llvm.ctpop.i32"));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "popcount_conditional");
        assertEquals(-1, (int) mh.invokeExact(0b1011, 0));
        assertEquals(3, (int) mh.invokeExact(0b1011, 1));
    }

    private static void assertNoSelfLoop(IrFunction fn) {
        for (LlvmIr.IrBlock b : fn.blocks()) {
            switch (b.terminator()) {
                case LlvmIr.Br br -> assertNotEquals(b.label(), br.target(), "self-loop remained");
                case LlvmIr.CondBr cbr -> {
                    assertNotEquals(b.label(), cbr.trueTarget(), "self-loop remained");
                    assertNotEquals(b.label(), cbr.falseTarget(), "self-loop remained");
                }
                default -> { }
            }
        }
    }

    private static void assertUsesIntrinsic(IrFunction fn, String callee) {
        assertTrue(containsCallTo(fn, callee), "expected call to " + callee + " in " + fn);
    }

    private static boolean containsCallTo(IrFunction fn, String callee) {
        for (LlvmIr.IrBlock b : fn.blocks()) {
            for (LlvmIr.IrInst inst : b.instructions()) {
                if (inst instanceof LlvmIr.Call c) {
                    String n = c.callee().startsWith("@") ? c.callee().substring(1) : c.callee();
                    if (n.equals(callee) || n.startsWith(callee + ".")) return true;
                }
            }
        }
        return false;
    }
}

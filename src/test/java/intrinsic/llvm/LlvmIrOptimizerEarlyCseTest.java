package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.IrFunction;
import org.junit.jupiter.api.Test;
import java.lang.invoke.MethodHandle;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class LlvmIrOptimizerEarlyCseTest {

    @Test
    void cseCommutativeAdd() throws Throwable {
        String ir = """
                define i32 @f(i32 %a, i32 %b) {
                entry:
                  %x = add i32 %a, %b
                  %y = add i32 %b, %a
                  %r = add i32 %x, %y
                  ret i32 %r
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(2, countBinOps(opt, "add")); // %x and %r remain and %y is removed
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(10, (int) mh.invokeExact(2, 3));
    }

    @Test
    void cseSwappedIcmp() throws Throwable {
        String ir = """
                define i32 @f(i32 %a, i32 %b) {
                entry:
                  %c1 = icmp slt i32 %a, %b
                  %c2 = icmp sgt i32 %b, %a
                  br i1 %c1, label %t, label %f
                t:
                  %v1 = zext i1 %c2 to i32
                  ret i32 %v1
                f:
                  ret i32 0
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(1, countIcmps(opt, "slt") + countIcmps(opt, "sgt"));
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(1, (int) mh.invokeExact(1, 2));
        assertEquals(0, (int) mh.invokeExact(2, 1));
    }

    @Test
    void cseDuplicateGep() throws Throwable {
        String ir = """
                define i64 @f(ptr %p) {
                entry:
                  %g1 = getelementptr i8, ptr %p, i64 16
                  %g2 = getelementptr i8, ptr %p, i64 16
                  %v1 = ptrtoint ptr %g1 to i64
                  %v2 = ptrtoint ptr %g2 to i64
                  %r = add i64 %v1, %v2
                  ret i64 %r
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(1, countGeps(opt));
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        long base = 1000L;
        assertEquals((base + 16) + (base + 16), (long) mh.invokeExact(base));
    }

    @Test
    void eliminatesRedundantLoadButNotAcrossStore() throws Throwable {
        String ir = """
                define i64 @f(ptr %p, i64 %v) {
                entry:
                  %a = load i64, ptr %p
                  %b = add i64 %a, 1
                  %c = load i64, ptr %p
                  store i64 %v, ptr %p
                  %d = load i64, ptr %p
                  %r1 = add i64 %b, %c
                  %r2 = add i64 %r1, %d
                  ret i64 %r2
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        // The second load is redundant and the store forwards to the third load.
        assertEquals(1, countLoads(opt));

        long addr = intrinsic.internal.misc.Unsafe.allocateMemory(8);
        try {
            intrinsic.internal.misc.Unsafe.putLong(addr, 10L);
            MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
            long res = (long) mh.invokeExact(addr, 77L);
            // a=10, b=11, c=10, store 77, d=77 => 11+10+77 = 98
            assertEquals(98L, res);
            assertEquals(77L, intrinsic.internal.misc.Unsafe.getLong(addr));
        } finally {
            intrinsic.internal.misc.Unsafe.freeMemory(addr);
        }
    }

    @Test
    void compileIrSpecializedCollapsesExpressionsAfterConstantBinding() throws Throwable {
        String ir = """
                define i32 @f(i32 %x, i32 %y) {
                entry:
                  %a = mul i32 %x, %y
                  %b = mul i32 %y, %x
                  %r = add i32 %a, %b
                  ret i32 %r
                }
                """;
        IrFunction specialized = LlvmIrOptimizer.specializeAndOptimize(
                LlvmIrParser.parse(ir).functions().get(0),
                Map.of("%y", new intrinsic.llvm.LlvmIr.IntConst(7L, intrinsic.llvm.LlvmIr.IrType.I32)));
        // After binding y=7, both multiplies become identical and CSE to one.
        long muls = countBinOps(specialized, "mul");
        assertEquals(1, muls);

        MethodHandle mh = LlvmToBytecodeCompiler.compileIrSpecialized(ir, "f",
                Map.of("%y", new intrinsic.llvm.LlvmIr.IntConst(7L, intrinsic.llvm.LlvmIr.IrType.I32)));
        assertEquals(42, (int) mh.invokeExact(3));
    }

    private static long countBinOps(IrFunction fn, String op) {
        long n = 0;
        for (LlvmIr.IrBlock b : fn.blocks()) for (LlvmIr.IrInst i : b.instructions()) if (i instanceof LlvmIr.BinOp bo && bo.op().equals(op)) n++;
        return n;
    }

    private static long countIcmps(IrFunction fn, String pred) {
        long n = 0;
        for (LlvmIr.IrBlock b : fn.blocks()) for (LlvmIr.IrInst i : b.instructions()) if (i instanceof LlvmIr.ICmp c && c.pred().equals(pred)) n++;
        return n;
    }

    private static long countGeps(IrFunction fn) {
        long n = 0;
        for (LlvmIr.IrBlock b : fn.blocks()) for (LlvmIr.IrInst i : b.instructions()) if (i instanceof LlvmIr.Gep) n++;
        return n;
    }

    private static long countLoads(IrFunction fn) {
        long n = 0;
        for (LlvmIr.IrBlock b : fn.blocks()) for (LlvmIr.IrInst i : b.instructions()) if (i instanceof LlvmIr.Load) n++;
        return n;
    }
}

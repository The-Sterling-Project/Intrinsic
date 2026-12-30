package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.IrFunction;
import org.junit.jupiter.api.Test;
import java.lang.invoke.MethodHandle;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class LlvmIrOptimizerReassociateTest {

    @Test
    void reassociatesAddConstants() throws Throwable {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  %a = add i32 %x, 4
                  %b = add i32 %a, 5
                  ret i32 %b
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(1, countBinOps(opt, "add"));
        assertTrue(containsIntConst(opt, 9));
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(19, (int) mh.invokeExact(10));
    }

    @Test
    void reassociatesSubThenAdd() throws Throwable {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  %a = sub i32 %x, 3
                  %b = add i32 %a, 10
                  ret i32 %b
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(1, countBinOps(opt, "add"));
        assertEquals(0, countBinOps(opt, "sub"));
        assertTrue(containsIntConst(opt, 7));
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(17, (int) mh.invokeExact(10));
    }

    @Test
    void cancelsXorPair() throws Throwable {
        String ir = """
                define i32 @f(i32 %x, i32 %y) {
                entry:
                  %a = xor i32 %x, %y
                  %b = xor i32 %a, %x
                  ret i32 %b
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(0, countBinOps(opt, "xor"));
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(7, (int) mh.invokeExact(3, 7));
        assertEquals(0, (int) mh.invokeExact(5, 0));
    }

    @Test
    void dedupesAnd() throws Throwable {
        String ir = """
                define i32 @f(i32 %x, i32 %y) {
                entry:
                  %a = and i32 %x, %y
                  %b = and i32 %a, %x
                  ret i32 %b
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(1, countBinOps(opt, "and"));
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(2, (int) mh.invokeExact(6, 3));
    }

    @Test
    void strictFaddNotReassociated() throws Throwable {
        String ir = """
                define float @f(float %x) {
                entry:
                  %a = fadd float %x, 1.0
                  %b = fadd float %a, 2.0
                  ret float %b
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(2, countBinOps(opt, "fadd"));
    }

    @Test
    void reassocNszFaddReassociated() throws Throwable {
        String ir = """
                define float @f(float %x) {
                entry:
                  %a = fadd reassoc nsz float %x, 1.0
                  %b = fadd reassoc nsz float %a, 2.0
                  ret float %b
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(1, countBinOps(opt, "fadd"));
        assertTrue(containsFloatConst(opt, 3.0f));
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(8.0f, (float) mh.invokeExact(5.0f), 0.0001f);
    }

    @Test
    void compileIrSpecializedFoldsBoundConstants() throws Throwable {
        String ir = """
                define i32 @f(i32 %x, i32 %a, i32 %b) {
                entry:
                  %t = add i32 %x, %a
                  %r = add i32 %t, %b
                  ret i32 %r
                }
                """;
        Map<String, intrinsic.llvm.LlvmIr.IrOperand> bindings = Map.of(
                "%a", new intrinsic.llvm.LlvmIr.IntConst(4L, intrinsic.llvm.LlvmIr.IrType.I32),
                "%b", new intrinsic.llvm.LlvmIr.IntConst(5L, intrinsic.llvm.LlvmIr.IrType.I32));
        IrFunction opt = LlvmIrOptimizer.specializeAndOptimize(
                LlvmIrParser.parse(ir).functions().get(0), bindings);
        assertEquals(1, countBinOps(opt, "add"));
        assertTrue(containsIntConst(opt, 9));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIrSpecialized(ir, "f", bindings);
        assertEquals(19, (int) mh.invokeExact(10));
    }

    @Test
    void distinctRootsWithCollidingStemsGetUniqueNames() {
        String ir = """
                define i32 @collide(i32 %x, i32 %y) {
                entry:
                  %a.1 = add i32 %x, 1
                  %a$1 = add i32 %a.1, %y
                  %r1 = add i32 %a$1, 2
                  %b.1 = add i32 %x, 3
                  %b$1 = add i32 %b.1, %y
                  %r2 = add i32 %b$1, 4
                  %sum = add i32 %r1, %r2
                  ret i32 %sum
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (var b : opt.blocks()) {
            for (var inst : b.instructions()) {
                String d = intrinsic.llvm.pass.IrPassContext.destOf(inst);
                if (d != null) {
                    assertTrue(seen.add(d), "duplicate SSA def name: " + d);
                }
            }
        }
    }

    private static int countBinOps(IrFunction fn, String op) {
        int count = 0;
        for (var b : fn.blocks()) {
            for (var inst : b.instructions()) {
                if (inst instanceof LlvmIr.BinOp bo && bo.op().equals(op)) count++;
            }
        }
        return count;
    }

    private static boolean containsIntConst(IrFunction fn, long value) {
        for (var b : fn.blocks()) {
            for (var inst : b.instructions()) {
                if (inst instanceof LlvmIr.BinOp bo) {
                    if (bo.lhs() instanceof LlvmIr.IntConst ic && ic.value() == value) return true;
                    if (bo.rhs() instanceof LlvmIr.IntConst ic && ic.value() == value) return true;
                }
            }
            if (b.terminator() instanceof LlvmIr.Ret r && r.value() instanceof LlvmIr.IntConst ic && ic.value() == value) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsFloatConst(IrFunction fn, float value) {
        for (var b : fn.blocks()) {
            for (var inst : b.instructions()) {
                if (inst instanceof LlvmIr.BinOp bo) {
                    if (bo.lhs() instanceof LlvmIr.FloatConst fc && (float) fc.value() == value) return true;
                    if (bo.rhs() instanceof LlvmIr.FloatConst fc && (float) fc.value() == value) return true;
                }
            }
        }
        return false;
    }
}

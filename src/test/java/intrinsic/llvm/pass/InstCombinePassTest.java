package intrinsic.llvm.pass;

import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIrParser;
import intrinsic.llvm.LlvmIrOptimizer;
import intrinsic.llvm.LlvmToBytecodeCompiler;
import java.lang.invoke.MethodHandle;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InstCombinePassTest {

    @Test
    void combinesCastChainsAndArithmeticIdentities() {
        String ir = """
                define i16 @f(i16 %x) {
                entry:
                  %a = zext i16 %x to i32
                  %b = trunc i32 %a to i16
                  %c = add i16 %b, 0
                  %d = mul i16 %c, 1
                  ret i16 %d
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertFalse(containsCastOp(opt, "trunc"));
        assertFalse(containsCastOp(opt, "zext"));
        assertFalse(containsBinOp(opt, "add"));
        assertFalse(containsBinOp(opt, "mul"));
        assertTrue(opt.blocks().get(0).terminator() instanceof Ret);
    }

    @Test
    void simplifiesSelectAndIcmpPatterns() {
        String ir = """
                define i1 @f(i1 %cond, i32 %x) {
                entry:
                  %s = select i1 %cond, i1 true, i1 false
                  %cmp = icmp eq i32 %x, %x
                  %r = and i1 %s, %cmp
                  ret i1 %r
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertFalse(containsSelect(opt));
        // icmp eq %x,%x folds to true and then and simplifies away
        assertFalse(containsICmp(opt));
        Ret ret = (Ret) opt.blocks().get(0).terminator();
        assertNotNull(ret.value());
    }

    @Test
    void combinesMulPowerOfTwoAndShiftChain() {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  %a = mul i32 %x, 8
                  %b = shl i32 %a, 2
                  %c = lshr i32 %b, 2
                  ret i32 %c
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertFalse(containsBinOp(opt, "mul"));
        assertTrue(containsBinOp(opt, "shl"));
    }

    @Test
    void endToEndExecutionAfterCombines() throws Throwable {
        String ir = """
                define i32 @f(i32 %x, i32 %y, i1 %cond) {
                entry:
                  %a = add i32 %x, 0
                  %b = mul i32 %y, 4
                  %c = select i1 %cond, i32 %a, i32 %a
                  %d = add i32 %c, %b
                  %e = zext i32 %d to i64
                  %f = trunc i64 %e to i32
                  ret i32 %f
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(23, (int) mh.invokeExact(7, 4, 1));
        assertEquals(23, (int) mh.invokeExact(7, 4, 0));

        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertFalse(containsCastOp(opt, "zext"));
        assertFalse(containsCastOp(opt, "trunc"));
        assertFalse(containsSelect(opt));
    }

    @Test
    void canonicalizesIcmpConstantOperand() {
        String ir = """
                define i1 @f(i32 %x) {
                entry:
                  %cmp = icmp slt i32 5, %x
                  ret i1 %cmp
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        ICmp cmp = findFirstICmp(opt);
        assertNotNull(cmp);
        assertEquals("sgt", cmp.pred());
        assertTrue(cmp.rhs() instanceof intrinsic.llvm.LlvmIr.IntConst);
    }

    private static boolean containsCastOp(IrFunction fn, String op) {
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Cast c && c.op().equals(op)) return true;
            }
        }
        return false;
    }

    private static boolean containsBinOp(IrFunction fn, String op) {
        for (IrBlock block : fn.blocks()) {
            for (IrInst inst : block.instructions()) {
                if (inst instanceof BinOp bin && bin.op().equals(op)) return true;
            }
        }
        return false;
    }

    private static boolean containsSelect(IrFunction fn) {
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Select) return true;
            }
        }
        return false;
    }

    private static boolean containsICmp(IrFunction fn) {
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof ICmp) return true;
            }
        }
        return false;
    }

    @Test
    void combinesDoubleIntegerNegation() {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  %n1 = sub i32 0, %x
                  %n2 = sub i32 0, %n1
                  ret i32 %n2
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertFalse(containsBinOp(opt, "sub"));
        Ret ret = (Ret) opt.blocks().get(0).terminator();
        assertEquals("%x", ((intrinsic.llvm.LlvmIr.Var) ret.value()).name());
    }

    @Test
    void combinesShiftLeftThenLogicalShiftRight() {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  %shl = shl i32 %x, 8
                  %shr = lshr i32 %shl, 8
                  ret i32 %shr
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertFalse(containsBinOp(opt, "shl"));
        assertFalse(containsBinOp(opt, "lshr"));
        BinOp and = findFirstBinOp(opt, "and");
        assertNotNull(and);
        intrinsic.llvm.LlvmIr.IntConst mask = (intrinsic.llvm.LlvmIr.IntConst) and.rhs();
        assertEquals(0x00FFFFFFL, Integer.toUnsignedLong((int) mask.value()));
    }

    @Test
    void combinesBooleanI1Comparisons() {
        String ir = """
                define i1 @f(i1 %x) {
                entry:
                  %a = icmp eq i1 %x, 1
                  %b = icmp ne i1 %x, 0
                  %c = and i1 %a, %b
                  ret i1 %c
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertFalse(containsICmp(opt));
        Ret ret = (Ret) opt.blocks().get(0).terminator();
        assertEquals("%x", ((intrinsic.llvm.LlvmIr.Var) ret.value()).name());

        String ir2 = """
                define i1 @g(i1 %x) {
                entry:
                  %a = icmp eq i1 %x, 0
                  ret i1 %a
                }
                """;
        IrFunction opt2 = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir2).functions().get(0));
        BinOp xor = findFirstBinOp(opt2, "xor");
        assertNotNull(xor);
        assertEquals("%x", ((intrinsic.llvm.LlvmIr.Var) xor.lhs()).name());
    }

    @Test
    void combinesWidenedZextComparisons() {
        String ir = """
                define i1 @f(i8 %a, i8 %b) {
                entry:
                  %az = zext i8 %a to i32
                  %bz = zext i8 %b to i32
                  %cmp = icmp ult i32 %az, %bz
                  ret i1 %cmp
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertFalse(containsCastOp(opt, "zext"));
        ICmp cmp = findFirstICmp(opt);
        assertNotNull(cmp);
        assertEquals("ult", cmp.pred());
        assertEquals(intrinsic.llvm.LlvmIr.IrType.I8, cmp.type());
    }

    @Test
    void combinesFNegOfFSubWithNsz() {
        String ir = """
                define float @f(float %a, float %b) {
                entry:
                  %sub = fsub nsz float %a, %b
                  %neg = fneg nsz float %sub
                  ret float %neg
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertFalse(containsFNeg(opt));
        BinOp sub = findFirstBinOp(opt, "fsub");
        assertNotNull(sub);
        assertEquals("%b", ((intrinsic.llvm.LlvmIr.Var) sub.lhs()).name());
        assertEquals("%a", ((intrinsic.llvm.LlvmIr.Var) sub.rhs()).name());
    }

    @Test
    void endToEndExecutionAfterNewCombines() throws Throwable {
        String ir = """
                define i32 @f(i32 %x, i1 %flag) {
                entry:
                  %n1 = sub i32 0, %x
                  %n2 = sub i32 0, %n1
                  %shl = shl i32 %n2, 8
                  %shr = lshr i32 %shl, 8
                  %sel = select i1 %flag, i32 %shr, i32 0
                  ret i32 %sel
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(0x00345634, (int) mh.invokeExact(0x12345634, 1));
        assertEquals(0, (int) mh.invokeExact(0x12345634, 0));

        String ir2 = """
                define float @g(float %a, float %b) {
                entry:
                  %sub = fsub nsz float %a, %b
                  %neg = fneg nsz float %sub
                  ret float %neg
                }
                """;
        MethodHandle mh2 = LlvmToBytecodeCompiler.compileIr(ir2, "g");
        assertEquals(2.5f, (float) mh2.invokeExact(1.0f, 3.5f), 1e-6f);
    }

    private static ICmp findFirstICmp(IrFunction fn) {
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof ICmp c) return c;
            }
        }
        return null;
    }

    private static BinOp findFirstBinOp(IrFunction fn, String op) {
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof BinOp bin && bin.op().equals(op)) return bin;
            }
        }
        return null;
    }

    private static boolean containsFNeg(IrFunction fn) {
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof intrinsic.llvm.LlvmIr.FNeg) return true;
            }
        }
        return false;
    }
}

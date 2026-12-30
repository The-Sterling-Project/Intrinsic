package intrinsic.llvm.pass;

import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.LlvmIrOptimizer;
import intrinsic.llvm.LlvmIrParser;
import intrinsic.llvm.LlvmToBytecodeCompiler;
import java.lang.invoke.MethodHandle;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CorrelatedValuePropagationPassTest {

    private static IrFunction parse(String ir) {
        return LlvmIrParser.parse(ir).functions().get(0);
    }

    private static List<IrBlock> propagate(IrFunction fn, Map<String, IrOperand> subst) {
        return CorrelatedValuePropagationPass.run(fn.blocks(), subst, fn.params());
    }

    private static IrBlock block(List<IrBlock> blocks, String label) {
        for (IrBlock b : blocks) {
            if (b.label().equals(label)) return b;
        }
        fail("Missing block " + label);
        return null;
    }

    private static boolean hasBinOp(List<IrBlock> blocks, String label, String op) {
        for (IrInst inst : block(blocks, label).instructions()) {
            if (inst instanceof BinOp b && b.op().equals(op)) return true;
        }
        return false;
    }

    private static boolean hasCast(List<IrBlock> blocks, String label, String op) {
        for (IrInst inst : block(blocks, label).instructions()) {
            if (inst instanceof Cast c && c.op().equals(op)) return true;
        }
        return false;
    }

    private static boolean hasIcmp(List<IrBlock> blocks, String label, String pred) {
        for (IrInst inst : block(blocks, label).instructions()) {
            if (inst instanceof ICmp c && c.pred().equals(pred)) return true;
        }
        return false;
    }

    private static boolean hasSelect(List<IrBlock> blocks, String label) {
        for (IrInst inst : block(blocks, label).instructions()) {
            if (inst instanceof Select) return true;
        }
        return false;
    }

    private static void assertSubstConst(Map<String, IrOperand> subst, String name, long value) {
        IrOperand op = subst.get(name);
        assertNotNull(op, "Expected substitution for " + name);
        assertTrue(op instanceof IntConst ic && ic.value() == value,
                () -> "Expected " + name + " = " + value + ", got " + op);
    }

    @Test
    void nonNegativeGuardRewritesSignedDivRemToShiftAndMask() throws Throwable {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  %c = icmp sge i32 %x, 0
                  br i1 %c, label %then, label %else
                then:
                  %q = sdiv i32 %x, 8
                  %r = srem i32 %x, 8
                  %s = add i32 %q, %r
                  ret i32 %s
                else:
                  ret i32 0
                }
                """;
        IrFunction parsed = parse(ir);
        Map<String, IrOperand> subst = new HashMap<>();
        List<IrBlock> propagated = propagate(parsed, subst);
        assertTrue(hasBinOp(propagated, "then", "udiv"));
        assertTrue(hasBinOp(propagated, "then", "urem"));
        assertFalse(hasBinOp(propagated, "then", "sdiv"));
        assertFalse(hasBinOp(propagated, "then", "srem"));
        assertFalse(hasBinOp(propagated, "entry", "udiv"));

        List<IrBlock> combined = InstCombinePass.combine(propagated, subst);
        assertTrue(hasBinOp(combined, "then", "lshr"));
        assertTrue(hasBinOp(combined, "then", "and"));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(4, (int) mh.invokeExact(25));
        assertEquals(0, (int) mh.invokeExact(0));
        assertEquals(0, (int) mh.invokeExact(-8));
        assertEquals(268435462, (int) mh.invokeExact(Integer.MAX_VALUE));
    }

    @Test
    void nonNegativeLoopGuardNarrowsSextToZext() throws Throwable {
        String ir = """
                define i64 @f(i32 %n) {
                entry:
                  br label %loop
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %body ]
                  %acc = phi i64 [ 0, %entry ], [ %acc.next, %body ]
                  %guard = icmp sge i32 %i, 0
                  br i1 %guard, label %body, label %exit
                body:
                  %wide = sext i32 %i to i64
                  %acc.next = add i64 %acc, %wide
                  %i.next = add i32 %i, 1
                  %done = icmp slt i32 %i.next, %n
                  br i1 %done, label %loop, label %exit
                exit:
                  %res = phi i64 [ %acc, %loop ], [ %acc.next, %body ]
                  ret i64 %res
                }
                """;
        IrFunction parsed = parse(ir);
        List<IrBlock> propagated = propagate(parsed, new HashMap<>());
        assertTrue(hasCast(propagated, "body", "zext"));
        assertFalse(hasCast(propagated, "body", "sext"));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(6L, (long) mh.invokeExact(4));
        assertEquals(0L, (long) mh.invokeExact(0));
        assertEquals(0L, (long) mh.invokeExact(-3));
    }

    @Test
    void dominatedIcmpAndSelectFoldWithI64SignedAndUnsignedBounds() throws Throwable {
        String ir = """
                define i64 @f(i64 %x) {
                entry:
                  %c = icmp sgt i64 %x, 10
                  br i1 %c, label %then, label %else
                then:
                  %a = icmp sgt i64 %x, 0
                  %b = icmp eq i64 %x, 5
                  %u = icmp ult i64 %x, 5
                  %s = select i1 %a, i64 100, i64 200
                  %t = add i64 %s, 1
                  ret i64 %t
                else:
                  ret i64 0
                }
                """;
        IrFunction parsed = parse(ir);
        Map<String, IrOperand> subst = new HashMap<>();
        List<IrBlock> propagated = propagate(parsed, subst);
        assertSubstConst(subst, "%a", 1L);
        assertSubstConst(subst, "%b", 0L);
        assertSubstConst(subst, "%u", 0L);
        assertSubstConst(subst, "%s", 100L);
        for (IrInst inst : block(propagated, "then").instructions()) {
            assertFalse(inst instanceof ICmp || inst instanceof Select);
        }
        assertTrue(hasIcmp(propagated, "entry", "sgt"));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(101L, (long) mh.invokeExact(11L));
        assertEquals(101L, (long) mh.invokeExact(Long.MAX_VALUE));
        assertEquals(0L, (long) mh.invokeExact(10L));
    }

    @Test
    void i64UnsignedMaxBoundsAvoidOverflow() throws Throwable {
        String ir = """
                define i32 @f(i64 %x) {
                entry:
                  %c = icmp ult i64 %x, 18446744073709551615
                  br i1 %c, label %then, label %else
                then:
                  %big = icmp uge i64 %x, 18446744073709551615
                  %eq = icmp eq i64 %x, -1
                  %s = select i1 %big, i32 7, i32 9
                  ret i32 %s
                else:
                  ret i32 0
                }
                """;
        IrFunction parsed = parse(ir);
        Map<String, IrOperand> subst = new HashMap<>();
        propagate(parsed, subst);
        assertSubstConst(subst, "%big", 0L);
        assertSubstConst(subst, "%eq", 0L);
        assertSubstConst(subst, "%s", 9L);

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(9, (int) mh.invokeExact(0L));
        assertEquals(9, (int) mh.invokeExact(-2L));
        assertEquals(0, (int) mh.invokeExact(-1L));
    }

    @Test
    void neEndpointTrimmingAndNormalizeFoldEquality() throws Throwable {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  %c = icmp ne i32 %x, 0
                  br i1 %c, label %then, label %else
                then:
                  %z = icmp eq i32 %x, 0
                  %nz = icmp ne i32 %x, 0
                  %s = select i1 %z, i32 10, i32 20
                  %t = add i32 %s, 1
                  ret i32 %t
                else:
                  ret i32 0
                }
                """;
        IrFunction parsed = parse(ir);
        Map<String, IrOperand> subst = new HashMap<>();
        propagate(parsed, subst);
        assertSubstConst(subst, "%z", 0L);
        assertSubstConst(subst, "%nz", 1L);
        assertSubstConst(subst, "%s", 20L);

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(21, (int) mh.invokeExact(7));
        assertEquals(21, (int) mh.invokeExact(-7));
        assertEquals(0, (int) mh.invokeExact(0));
    }

    @Test
    void nonDominatedMergeBlockIsUntouched() {
        String ir = """
                define i32 @f(i64 %x, i1 %flag) {
                entry:
                  %c = icmp sgt i64 %x, 10
                  br i1 %c, label %then, label %else
                then:
                  br label %merge
                else:
                  br label %merge
                merge:
                  %a = icmp sgt i64 %x, 0
                  %s = select i1 %a, i32 100, i32 200
                  ret i32 %s
                }
                """;
        IrFunction parsed = parse(ir);
        Map<String, IrOperand> subst = new HashMap<>();
        List<IrBlock> propagated = propagate(parsed, subst);
        assertTrue(subst.isEmpty());
        assertTrue(hasIcmp(propagated, "merge", "sgt"));
        assertTrue(hasSelect(propagated, "merge"));
    }

    @Test
    void compoundAndOrGuardConstraints() throws Throwable {
        String andIr = """
                define i32 @f(i32 %x) {
                entry:
                  %a = icmp sge i32 %x, 0
                  %b = icmp slt i32 %x, 100
                  %c = and i1 %a, %b
                  br i1 %c, label %then, label %else
                then:
                  %q = sdiv i32 %x, 4
                  %big = icmp sge i32 %x, 100
                  %s = select i1 %big, i32 1, i32 2
                  %out = add i32 %q, %s
                  ret i32 %out
                else:
                  ret i32 0
                }
                """;
        IrFunction andFn = parse(andIr);
        Map<String, IrOperand> subst = new HashMap<>();
        List<IrBlock> propagated = propagate(andFn, subst);
        assertTrue(hasBinOp(propagated, "then", "udiv"));
        assertSubstConst(subst, "%big", 0L);
        assertSubstConst(subst, "%s", 2L);
        assertTrue(hasBinOp(InstCombinePass.combine(propagated, subst), "then", "lshr"));

        String orIr = """
                define i32 @f(i32 %x) {
                entry:
                  %a = icmp slt i32 %x, 0
                  %b = icmp sge i32 %x, 100
                  %c = or i1 %a, %b
                  br i1 %c, label %else, label %then
                then:
                  %q = sdiv i32 %x, 4
                  %big = icmp sge i32 %x, 100
                  %r = select i1 %big, i32 1, i32 2
                  %out = add i32 %q, %r
                  ret i32 %out
                else:
                  ret i32 0
                }
                """;
        IrFunction orFn = parse(orIr);
        Map<String, IrOperand> orSubst = new HashMap<>();
        List<IrBlock> orPropagated = propagate(orFn, orSubst);
        assertTrue(hasBinOp(orPropagated, "then", "udiv"));
        assertSubstConst(orSubst, "%big", 0L);
        assertSubstConst(orSubst, "%r", 2L);

        MethodHandle andMh = LlvmToBytecodeCompiler.compileIr(andIr, "f");
        MethodHandle orMh = LlvmToBytecodeCompiler.compileIr(orIr, "f");
        for (int x : new int[] {0, 12, 99, 100, -4, Integer.MIN_VALUE}) {
            int expected = (x >= 0 && x < 100) ? (x / 4 + 2) : 0;
            assertEquals(expected, (int) andMh.invokeExact(x));
            assertEquals(expected, (int) orMh.invokeExact(x));
        }
    }

    @Test
    void canonicalizesNonNegativeSignedComparisonsToUnsigned() {
        String ir = """
                define i1 @f(i32 %x) {
                entry:
                  %z = zext i32 %x to i64
                  %c = icmp slt i64 %z, 100
                  ret i1 %c
                }
                """;
        List<IrBlock> propagated = propagate(parse(ir), new HashMap<>());
        assertTrue(hasIcmp(propagated, "entry", "ult"));
        assertFalse(hasIcmp(propagated, "entry", "slt"));

        String guarded = """
                define i1 @g(i32 %x) {
                entry:
                  %guard = icmp sge i32 %x, 0
                  br i1 %guard, label %then, label %else
                then:
                  %c = icmp sle i32 %x, 100
                  ret i1 %c
                else:
                  ret i1 0
                }
                """;
        List<IrBlock> guardedPropagated = propagate(parse(guarded), new HashMap<>());
        assertTrue(hasIcmp(guardedPropagated, "then", "ule"));
        assertFalse(hasIcmp(guardedPropagated, "then", "sle"));
    }

    @Test
    void resolvesSubstitutedOperandsAndIntegratesWithOptimizer() throws Throwable {
        String ir = """
                define i32 @f(i32 %x, i32 %y) {
                entry:
                  %c = icmp sge i32 %x, 0
                  br i1 %c, label %then, label %else
                then:
                  %q = sdiv i32 %x, 4
                  %r = srem i32 %x, 4
                  %s = add i32 %q, %r
                  %t = add i32 %s, %y
                  ret i32 %t
                else:
                  ret i32 %y
                }
                """;
        IrFunction parsed = parse(ir);
        Map<String, IrOperand> subst = new HashMap<>();
        subst.put("%y", new IntConst(5L, intrinsic.llvm.LlvmIr.IrType.I32));
        List<IrBlock> propagated = new CorrelatedValuePropagationPass()
                .run(parsed.blocks(), new IrPassContext(subst, parsed.params()));
        assertTrue(hasBinOp(propagated, "then", "udiv"));
        assertTrue(hasBinOp(propagated, "then", "urem"));
        for (IrInst inst : propagated.get(1).instructions()) {
            if (inst instanceof BinOp b) {
                assertNotEquals(new Var("%y", intrinsic.llvm.LlvmIr.IrType.I32), b.rhs());
                assertNotEquals(new Var("%y", intrinsic.llvm.LlvmIr.IrType.I32), b.lhs());
            }
        }

        IrFunction opt = LlvmIrOptimizer.optimize(parsed);
        assertFalse(containsOp(opt, "sdiv"));
        assertFalse(containsOp(opt, "srem"));
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(8, (int) mh.invokeExact(12, 5));
        assertEquals(5, (int) mh.invokeExact(-12, 5));
    }

    @Test
    void handlesSwappedComparisonOperands() {
        String ir = """
                define i32 @f(i64 %x) {
                entry:
                  %c = icmp sgt i64 10, %x
                  br i1 %c, label %else, label %then
                then:
                  %a = icmp sgt i64 %x, 0
                  %s = select i1 %a, i32 1, i32 2
                  ret i32 %s
                else:
                  ret i32 0
                }
                """;
        Map<String, IrOperand> subst = new HashMap<>();
        propagate(parse(ir), subst);
        assertSubstConst(subst, "%a", 1L);
        assertSubstConst(subst, "%s", 1L);
    }

    @Test
    void doesNotNarrowLoopHeaderFromBackedge() {
        String ir = """
                define i32 @f(i32 %n) {
                entry:
                  %e = icmp sge i32 %n, 0
                  br i1 %e, label %loop, label %exit
                loop:
                  %i = phi i32 [ -1, %entry ], [ %i.next, %latch ]
                  %q = sdiv i32 %i, 4
                  %c = icmp slt i32 %i, %n
                  br i1 %c, label %latch, label %exit
                latch:
                  %i.next = add i32 %i, 1
                  %l = icmp sge i32 %i.next, 0
                  br i1 %l, label %loop, label %exit
                exit:
                  ret i32 0
                }
                """;
        List<IrBlock> propagated = propagate(parse(ir), new HashMap<>());
        assertTrue(hasBinOp(propagated, "loop", "sdiv"));
        assertFalse(hasBinOp(propagated, "loop", "udiv"));
    }

    private static boolean containsOp(IrFunction fn, String op) {
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof BinOp bin && bin.op().equals(op)) return true;
            }
        }
        return false;
    }
}

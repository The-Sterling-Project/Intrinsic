package intrinsic.llvm.pass;

import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.LlvmIrOptimizer;
import intrinsic.llvm.LlvmIrParser;
import intrinsic.llvm.LlvmToBytecodeCompiler;
import java.lang.invoke.MethodHandle;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JumpThreadingPassTest {

    @Test
    void threadsFlagPhiDiamondDirectlyToBothArms() throws Throwable {
        String ir = """
                define i32 @f(i1 %cond) {
                entry:
                  br i1 %cond, label %then, label %else
                then:
                  br label %merge
                else:
                  br label %merge
                merge:
                  %flag = phi i1 [ 1, %then ], [ 0, %else ]
                  br i1 %flag, label %fast, label %slow
                fast:
                  %a = add i32 10, 1
                  ret i32 %a
                slow:
                  %b = add i32 20, 2
                  ret i32 %b
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> threaded = CfgSimplifyPass.pruneUnreachableBlocks(
                JumpThreadingPass.threadJumps(parsed.blocks(), new HashMap<>()));
        assertNull(findBlock(threaded, "merge"));
        assertEquals("fast", successorOf(findBlock(threaded, "then")));
        assertEquals("slow", successorOf(findBlock(threaded, "else")));
        assertEquals(0, countPhis(threaded));

        IrFunction opt = LlvmIrOptimizer.optimize(parsed);
        assertFalse(containsCondBrOn(opt, "%flag"));
        assertEquals(0, countPhis(opt.blocks()));
        assertEquals(3, opt.blocks().size());

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(11, (int) mh.invokeExact(1));
        assertEquals(22, (int) mh.invokeExact(0));
    }

    @Test
    void shortCircuitUsesThreadCloneWhenTargetPhiConflicts() throws Throwable {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  %c = icmp eq i32 %x, 0
                  br i1 %c, label %check, label %target
                check:
                  %d = icmp ne i32 %x, 0
                  br i1 %d, label %other, label %target
                target:
                  %p = phi i32 [ 10, %entry ], [ 20, %check ]
                  ret i32 %p
                other:
                  ret i32 30
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> threaded = CfgSimplifyPass.pruneUnreachableBlocks(
                JumpThreadingPass.threadJumps(parsed.blocks(), new HashMap<>()));
        assertNotNull(findBlock(threaded, "check.thread"));
        IrBlock target = findBlock(threaded, "target");
        assertNotNull(target);
        assertEquals(2, target.phis().get(0).incomings().size());
        assertEquals(Set.of("entry", "check.thread"), phiPredecessors(target.phis().get(0)));
        assertTrue(findBlock(threaded, "entry").terminator() instanceof CondBr cbr
                && cbr.trueTarget().equals("check.thread") && cbr.falseTarget().equals("target"));

        IrFunction opt = LlvmIrOptimizer.optimize(parsed);
        assertFalse(hasDuplicatePhiPredecessors(opt));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(20, (int) mh.invokeExact(0));
        assertEquals(10, (int) mh.invokeExact(7));
    }

    @Test
    void shortCircuitThreadsDirectlyWhenTargetPhiValuesAgree() throws Throwable {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  %c = icmp eq i32 %x, 0
                  br i1 %c, label %check, label %target
                check:
                  %flag = phi i1 [ 0, %entry ]
                  br i1 %flag, label %other, label %target
                target:
                  %p = phi i32 [ 10, %entry ], [ 10, %check ]
                  ret i32 %p
                other:
                  ret i32 30
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> threaded = CfgSimplifyPass.pruneUnreachableBlocks(
                JumpThreadingPass.threadJumps(parsed.blocks(), new HashMap<>()));
        assertNull(findBlock(threaded, "check.thread"));
        assertNull(findBlock(threaded, "check"));
        IrBlock entry = findBlock(threaded, "entry");
        assertNotNull(entry);
        assertTrue(entry.terminator() instanceof CondBr cbr
                && cbr.trueTarget().equals("target") && cbr.falseTarget().equals("target"));
        assertEquals(Set.of("entry"), phiPredecessors(findBlock(threaded, "target").phis().get(0)));

        IrFunction opt = LlvmIrOptimizer.optimize(parsed);
        assertEquals(0, countPhis(opt.blocks()));
        assertFalse(containsCondBrOn(opt, "%c"));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(10, (int) mh.invokeExact(0));
        assertEquals(10, (int) mh.invokeExact(7));
    }

    @Test
    void correlatesPredIcmpEqWithBlockIcmpNe() throws Throwable {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  %c = icmp eq i32 %x, 0
                  br i1 %c, label %B, label %other
                B:
                  %d = icmp ne i32 %x, 0
                  br i1 %d, label %T, label %F
                T:
                  ret i32 1
                F:
                  ret i32 2
                other:
                  ret i32 3
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> threaded = JumpThreadingPass.threadJumps(parsed.blocks(), new HashMap<>());
        IrBlock entry = findBlock(threaded, "entry");
        assertNotNull(entry);
        assertTrue(entry.terminator() instanceof CondBr cbr && cbr.trueTarget().equals("B.thread"));
        IrBlock clone = findBlock(threaded, "B.thread");
        assertNotNull(clone);
        assertTrue(clone.terminator() instanceof Br br && br.target().equals("F"));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(2, (int) mh.invokeExact(0));
        assertEquals(3, (int) mh.invokeExact(5));
    }

    @Test
    void correlatesIdenticalBranchCondition() throws Throwable {
        String ir = """
                define i32 @f(i1 %c) {
                entry:
                  br i1 %c, label %B, label %other
                B:
                  br i1 %c, label %T, label %F
                T:
                  ret i32 11
                F:
                  ret i32 22
                other:
                  ret i32 33
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> threaded = JumpThreadingPass.threadJumps(parsed.blocks(), new HashMap<>());
        IrBlock entry = findBlock(threaded, "entry");
        assertNotNull(entry);
        assertTrue(entry.terminator() instanceof CondBr cbr && cbr.trueTarget().equals("T"));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(11, (int) mh.invokeExact(1));
        assertEquals(33, (int) mh.invokeExact(0));
    }

    @Test
    void skipsThreadingWhenBlockPhiIsUsedDownstreamOutsideTargetPhi() throws Throwable {
        String ir = """
                define i32 @f(i1 %cond) {
                entry:
                  br i1 %cond, label %then, label %else
                then:
                  br label %merge
                else:
                  br label %merge
                merge:
                  %flag = phi i1 [ 1, %then ], [ 0, %else ]
                  %v = phi i32 [ 10, %then ], [ 20, %else ]
                  br i1 %flag, label %fast, label %slow
                fast:
                  ret i32 %v
                slow:
                  ret i32 0
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> threaded = JumpThreadingPass.threadJumps(parsed.blocks(), new HashMap<>());
        assertEquals(parsed.blocks(), threaded);

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(10, (int) mh.invokeExact(1));
        assertEquals(0, (int) mh.invokeExact(0));
    }

    @Test
    void skipsThreadingWhenBlockInstructionIsUsedDownstreamOutsideTargetPhi() throws Throwable {
        String ir = """
                define i32 @f(i32 %x, i1 %cond) {
                entry:
                  br i1 %cond, label %B, label %other
                B:
                  %c = icmp eq i32 %x, 0
                  %k = add i32 %x, 1
                  br i1 %c, label %T, label %F
                T:
                  ret i32 %k
                F:
                  ret i32 0
                other:
                  ret i32 99
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> threaded = JumpThreadingPass.threadJumps(parsed.blocks(), new HashMap<>());
        assertEquals(parsed.blocks(), threaded);

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(0, (int) mh.invokeExact(5, 1));
        assertEquals(1, (int) mh.invokeExact(0, 1));
        assertEquals(99, (int) mh.invokeExact(5, 0));
    }

    @Test
    void remapsBlockPhiUsedOnlyInTargetPhiIncoming() throws Throwable {
        String ir = """
                define i32 @f(i1 %cond, i1 %extra) {
                entry:
                  br i1 %extra, label %arm, label %bypass
                arm:
                  br i1 %cond, label %t2, label %e2
                t2:
                  br label %merge
                e2:
                  br label %merge
                merge:
                  %flag = phi i1 [ 1, %t2 ], [ 0, %e2 ]
                  %val = phi i32 [ 11, %t2 ], [ 22, %e2 ]
                  br i1 %flag, label %fast, label %slow
                fast:
                  %r = phi i32 [ %val, %merge ], [ 42, %bypass ]
                  ret i32 %r
                slow:
                  ret i32 0
                bypass:
                  br label %fast
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> threaded = CfgSimplifyPass.pruneUnreachableBlocks(
                JumpThreadingPass.threadJumps(parsed.blocks(), new HashMap<>()));
        assertEquals("fast", successorOf(findBlock(threaded, "t2")));
        assertNotNull(findBlock(threaded, "merge"));
        assertEquals(Set.of("e2"), phiPredecessors(findBlock(threaded, "merge").phis().get(0)));
        IrBlock fast = findBlock(threaded, "fast");
        assertEquals(3, fast.phis().get(0).incomings().size());
        var mapped = fast.phis().get(0).incomings().stream()
                .filter(i -> i.predLabel().equals("t2")).findFirst().orElseThrow().value();
        assertTrue(mapped instanceof intrinsic.llvm.LlvmIr.IntConst ic && ic.value() == 11L,
                "expected 11, got " + mapped);

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(42, (int) mh.invokeExact(1, 0));
        assertEquals(11, (int) mh.invokeExact(1, 1));
        assertEquals(0, (int) mh.invokeExact(0, 1));
    }

    @Test
    void clonesBlockInstructionUsedOnlyInTargetPhiIncoming() throws Throwable {
        String ir = """
                define i32 @f(i1 %cond, i1 %extra) {
                entry:
                  br i1 %extra, label %arm, label %bypass
                arm:
                  br i1 %cond, label %then, label %else
                then:
                  br label %merge
                else:
                  br label %merge
                merge:
                  %flag = phi i1 [ 1, %then ], [ 0, %else ]
                  %k = add i32 5, 3
                  br i1 %flag, label %fast, label %slow
                fast:
                  %r = phi i32 [ %k, %merge ], [ 99, %bypass ]
                  ret i32 %r
                slow:
                  ret i32 0
                bypass:
                  br label %fast
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> threaded = CfgSimplifyPass.pruneUnreachableBlocks(
                JumpThreadingPass.threadJumps(parsed.blocks(), new HashMap<>()));
        IrBlock clone = findBlock(threaded, "merge.thread");
        assertNotNull(clone);
        assertEquals(1, clone.instructions().size());
        assertTrue(clone.terminator() instanceof Br br && br.target().equals("fast"));
        IrBlock fast = findBlock(threaded, "fast");
        var mapped = fast.phis().get(0).incomings().stream()
                .filter(i -> i.predLabel().equals("merge.thread")).findFirst().orElseThrow().value();
        assertTrue(mapped instanceof Var v && v.name().startsWith("%k"),
                "expected cloned value, got " + mapped);

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(99, (int) mh.invokeExact(1, 0));
        assertEquals(8, (int) mh.invokeExact(1, 1));
        assertEquals(0, (int) mh.invokeExact(0, 1));
    }

    @Test
    void neverThreadsBackedgeIntoLoopHeader() throws Throwable {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  br label %loop
                loop:
                  %go = phi i1 [ 1, %entry ], [ 0, %loop ]
                  br i1 %go, label %loop, label %exit
                exit:
                  ret i32 %x
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        assertEquals(parsed.blocks(), JumpThreadingPass.threadJumps(parsed.blocks(), new HashMap<>()));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(17, (int) mh.invokeExact(17));
    }

    @Test
    void preservesCanonicalLoopShape() throws Throwable {
        String ir = """
                define i32 @f(i32 %n) {
                entry:
                  br label %header
                header:
                  %i = phi i32 [ 0, %entry ], [ %next, %latch ]
                  %c = icmp slt i32 %i, %n
                  br i1 %c, label %body, label %exit
                body:
                  %next = add i32 %i, 1
                  br label %latch
                latch:
                  br label %header
                exit:
                  ret i32 %i
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> threaded = JumpThreadingPass.threadJumps(parsed.blocks(), new HashMap<>());
        assertEquals(parsed.blocks(), threaded);
        assertEquals(2, threaded.stream()
                .filter(b -> terminatorTargets(b.terminator(), "header")).count());

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(5, (int) mh.invokeExact(5));
        assertEquals(0, (int) mh.invokeExact(0));
    }

    @Test
    void skipsBlocksWithAllocaOrTooManyInstructions() {
        String allocaIr = """
                define i32 @f(i1 %cond) {
                entry:
                  br i1 %cond, label %then, label %else
                then:
                  br label %B
                else:
                  br label %B
                B:
                  %a = alloca i32
                  %flag = phi i1 [ 1, %then ], [ 0, %else ]
                  br i1 %flag, label %T, label %F
                T:
                  ret i32 1
                F:
                  ret i32 0
                }
                """;
        IrFunction allocaFn = LlvmIrParser.parse(allocaIr).functions().get(0);
        assertEquals(allocaFn.blocks(),
                JumpThreadingPass.threadJumps(allocaFn.blocks(), new HashMap<>()));

        StringBuilder big = new StringBuilder("""
                define i32 @g(i1 %cond) {
                entry:
                  br i1 %cond, label %then, label %else
                then:
                  br label %B
                else:
                  br label %B
                B:
                  %flag = phi i1 [ 1, %then ], [ 0, %else ]
                """);
        for (int i = 0; i < 13; i++) {
            big.append("  %x").append(i).append(" = add i32 ").append(i).append(", 1\n");
        }
        big.append("""
                  br i1 %flag, label %T, label %F
                T:
                  ret i32 1
                F:
                  ret i32 0
                }
                """);
        IrFunction bigFn = LlvmIrParser.parse(big.toString()).functions().get(0);
        assertEquals(bigFn.blocks(), JumpThreadingPass.threadJumps(bigFn.blocks(), new HashMap<>()));
    }

    @Test
    void threadsSwitchOnPhiConstant() throws Throwable {
        String ir = """
                define i32 @f(i1 %cond) {
                entry:
                  br i1 %cond, label %t, label %e
                t:
                  br label %sw
                e:
                  br label %sw
                sw:
                  %v = phi i32 [ 0, %t ], [ 2, %e ]
                  switch i32 %v, label %def [ i32 0, label %a  i32 1, label %b ]
                a:
                  ret i32 11
                b:
                  ret i32 22
                def:
                  ret i32 33
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> threaded = CfgSimplifyPass.pruneUnreachableBlocks(
                JumpThreadingPass.threadJumps(parsed.blocks(), new HashMap<>()));
        assertNull(findBlock(threaded, "sw"));
        assertEquals("a", successorOf(findBlock(threaded, "t")));
        assertEquals("def", successorOf(findBlock(threaded, "e")));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(11, (int) mh.invokeExact(1));
        assertEquals(33, (int) mh.invokeExact(0));
    }

    @Test
    void threadsMultipleInstructionKindsThroughClonedBlock() throws Throwable {
        String ir = """
                define i32 @f(i32 %x, i1 %cond) {
                entry:
                  %c = icmp eq i32 %x, 0
                  br i1 %c, label %B, label %other
                B:
                  %flag = phi i1 [ 1, %entry ]
                  %nz = icmp ne i32 %x, 0
                  %sel = select i1 %nz, i1 0, i1 %flag
                  %fr = freeze i1 %sel
                  br i1 %fr, label %T, label %F
                T:
                  ret i32 1
                F:
                  ret i32 2
                other:
                  ret i32 3
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        List<IrBlock> threaded = JumpThreadingPass.threadJumps(parsed.blocks(), new HashMap<>());
        IrBlock entry = findBlock(threaded, "entry");
        assertNotNull(entry);
        assertTrue(entry.terminator() instanceof CondBr cbr && cbr.trueTarget().equals("B.thread"));
        IrBlock clone = findBlock(threaded, "B.thread");
        assertNotNull(clone);
        assertTrue(clone.terminator() instanceof Br br && br.target().equals("T"));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(1, (int) mh.invokeExact(0, 1));
        assertEquals(3, (int) mh.invokeExact(9, 1));
    }

    private static IrBlock findBlock(List<IrBlock> blocks, String label) {
        for (IrBlock b : blocks) {
            if (b.label().equals(label)) return b;
        }
        return null;
    }

    private static String successorOf(IrBlock b) {
        assertTrue(b.terminator() instanceof Br, "expected unconditional branch in " + b.label());
        return ((Br) b.terminator()).target();
    }

    private static boolean terminatorTargets(IrTerminator term, String target) {
        return switch (term) {
            case Br br -> br.target().equals(target);
            case CondBr cbr -> cbr.trueTarget().equals(target) || cbr.falseTarget().equals(target);
            default -> false;
        };
    }

    private static int countPhis(List<IrBlock> blocks) {
        int n = 0;
        for (IrBlock b : blocks) n += b.phis().size();
        return n;
    }

    private static boolean hasDuplicatePhiPredecessors(IrFunction fn) {
        for (IrBlock b : fn.blocks()) {
            for (IrPhi phi : b.phis()) {
                Set<String> seen = new HashSet<>();
                for (var inc : phi.incomings()) {
                    if (!seen.add(inc.predLabel())) return true;
                }
            }
        }
        return false;
    }

    private static Set<String> phiPredecessors(IrPhi phi) {
        Set<String> preds = new HashSet<>();
        for (var inc : phi.incomings()) preds.add(inc.predLabel());
        return preds;
    }

    private static boolean containsCondBrOn(IrFunction fn, String varName) {
        for (IrBlock b : fn.blocks()) {
            if (b.terminator() instanceof CondBr cbr && cbr.cond() instanceof Var v
                    && v.name().equals(varName)) return true;
        }
        return false;
    }
}

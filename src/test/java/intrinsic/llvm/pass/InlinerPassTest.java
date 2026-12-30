package intrinsic.llvm.pass;

import intrinsic.llvm.HyperLane;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIrParser;
import intrinsic.llvm.LlvmIrOptimizer;
import intrinsic.llvm.LlvmToBytecodeCompiler;
import intrinsic.llvm.pass.InlinerPass;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InlinerPassTest {

    @Test
    void inlinesHelperAndUnlocksLoopVectorization() throws Throwable {
        String ir = """
                define float @scale_add(float %a, float %b) {
                entry:
                  %r = fadd float %a, %b
                  ret float %r
                }

                define void @kernel(ptr noalias %a, ptr noalias %b, ptr noalias %out, i32 %n) {
                entry:
                  %cmp0 = icmp sgt i32 %n, 0
                  br i1 %cmp0, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %vr = call float @scale_add(float %va, float %vb)
                  store float %vr, ptr %po, align 4
                  %i.next = add i32 %i, 1
                  %cmp = icmp slt i32 %i.next, %n
                  br i1 %cmp, label %loop, label %exit
                exit:
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "kernel");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), "expected vectorized after inlining, got: " + report);

        try (Arena arena = Arena.ofConfined()) {
            int n = 16;
            MemorySegment a = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            MemorySegment b = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            MemorySegment out = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            for (int i = 0; i < n; i++) {
                a.setAtIndex(ValueLayout.JAVA_FLOAT, i, i);
                b.setAtIndex(ValueLayout.JAVA_FLOAT, i, 10.0f);
            }
            mh.invokeExact(a.address(), b.address(), out.address(), n);
            for (int i = 0; i < n; i++) {
                assertEquals(i + 10.0f, out.getAtIndex(ValueLayout.JAVA_FLOAT, i), 1e-5f);
            }
        }
    }

    @Test
    void constantSpecializationEnablesInlining() throws Throwable {
        String ir = """
                define i32 @big(i32 %x, i32 %flag) {
                entry:
                  %cmp = icmp eq i32 %flag, 0
                  br i1 %cmp, label %fast, label %slow
                fast:
                  %r0 = add i32 %x, 1
                  ret i32 %r0
                slow:
                  %a = mul i32 %x, 3
                  %b = add i32 %a, 7
                  %c = mul i32 %b, 5
                  %d = add i32 %c, 9
                  %e = mul i32 %d, 11
                  %f = add i32 %e, 13
                  %g = mul i32 %f, 17
                  %h = add i32 %g, 19
                  %j = mul i32 %h, 23
                  %k = add i32 %j, 29
                  ret i32 %k
                }

                define i32 @caller_dyn(i32 %x, i32 %flag) {
                entry:
                  %r = call i32 @big(i32 %x, i32 %flag)
                  ret i32 %r
                }

                define i32 @caller_const(i32 %x) {
                entry:
                  %r = call i32 @big(i32 %x, i32 0)
                  ret i32 %r
                }
                """;

        var mod = LlvmIrParser.parse(ir);
        var inlinedDyn = InlinerPass.inlineModule(mod, "caller_dyn", Map.of());
        IrFunction dyn = find(inlinedDyn, "caller_dyn");
        assertTrue(containsCallTo(dyn, "big"));

        var inlinedConst = InlinerPass.inlineModule(mod, "caller_const", Map.of());
        IrFunction cst = find(inlinedConst, "caller_const");
        assertFalse(containsCallTo(cst, "big"));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "caller_const");
        assertEquals(6, (int) mh.invokeExact(5));
    }

    @Test
    void inlinesMultiReturnHelperWithAllocaAndPhiRewrite() throws Throwable {
        String ir = """
                define i32 @pick(i32 %x, i1 %cond) {
                entry:
                  %tmp = alloca i32, align 4
                  br i1 %cond, label %t, label %f
                t:
                  %a = add i32 %x, 10
                  store i32 %a, ptr %tmp, align 4
                  %la = load i32, ptr %tmp, align 4
                  ret i32 %la
                f:
                  %b = sub i32 0, %x
                  store i32 %b, ptr %tmp, align 4
                  %lb = load i32, ptr %tmp, align 4
                  ret i32 %lb
                }

                define i32 @caller(i32 %x, i1 %cond) {
                entry:
                  br i1 %cond, label %left, label %right
                left:
                  %v1 = call i32 @pick(i32 %x, i1 %cond)
                  br label %merge
                right:
                  %v2 = add i32 %x, 100
                  br label %merge
                merge:
                  %p = phi i32 [ %v1, %left ], [ %v2, %right ]
                  ret i32 %p
                }
                """;
        var mod = LlvmIrParser.parse(ir);
        var inlined = InlinerPass.inlineModule(mod, "caller", Map.of());
        IrFunction caller = find(inlined, "caller");
        assertFalse(containsCallTo(caller, "pick"));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "caller");
        assertEquals(15, (int) mh.invokeExact(5, 1));
        assertEquals(105, (int) mh.invokeExact(5, 0));
    }

    @Test
    void doesNotInlineRecursiveMutualOrNoInline() {
        String ir = """
                define i32 @self(i32 %x) {
                entry:
                  %r = call i32 @self(i32 %x)
                  ret i32 %r
                }

                define i32 @a(i32 %x) {
                entry:
                  %r = call i32 @b(i32 %x)
                  ret i32 %r
                }
                define i32 @b(i32 %x) {
                entry:
                  %r = call i32 @a(i32 %x)
                  ret i32 %r
                }

                define i32 @nope(i32 %x) noinline {
                entry:
                  %r = add i32 %x, 1
                  ret i32 %r
                }
                define i32 @use(i32 %x) {
                entry:
                  %r = call i32 @nope(i32 %x)
                  ret i32 %r
                }
                """;
        var mod = LlvmIrParser.parse(ir);
        var inlined = InlinerPass.inlineModule(mod);
        assertTrue(containsCallTo(find(inlined, "self"), "self"));
        assertTrue(containsCallTo(find(inlined, "a"), "b"));
        assertTrue(containsCallTo(find(inlined, "b"), "a"));
        assertTrue(containsCallTo(find(inlined, "use"), "nope"));
    }

    @Test
    void singleBlockUnreachableCalleeRemovesPhiIncoming() throws Throwable {
        String ir = """
                define void @trap() {
                entry:
                  unreachable
                }

                define i32 @caller(i1 %cond) {
                entry:
                  br i1 %cond, label %a, label %b
                a:
                  call void @trap()
                  br label %merge
                b:
                  br label %merge
                merge:
                  %p = phi i32 [ 1, %a ], [ 2, %b ]
                  ret i32 %p
                }
                """;
        var mod = LlvmIrParser.parse(ir);
        var inlined = InlinerPass.inlineModule(mod, "caller", Map.of());
        IrFunction caller = find(inlined, "caller");
        assertFalse(containsCallTo(caller, "trap"));

        for (var b : caller.blocks()) {
            if (b.label().equals("merge")) {
                for (var phi : b.phis()) {
                    for (var in : phi.incomings()) {
                        assertNotEquals("a", in.predLabel(), "dangling phi incoming from unreachable block");
                    }
                }
            }
        }

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "caller");
        assertEquals(2, (int) mh.invokeExact(0));
    }

    @Test
    void endToEndExecutionAccuracy() throws Throwable {
        String ir = """
                define i32 @inc(i32 %x) {
                entry:
                  %r = add i32 %x, 1
                  ret i32 %r
                }
                define i32 @twice(i32 %x) {
                entry:
                  %a = call i32 @inc(i32 %x)
                  %b = call i32 @inc(i32 %a)
                  ret i32 %b
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "twice");
        assertEquals(7, (int) mh.invokeExact(5));
    }

    private static IrFunction find(intrinsic.llvm.LlvmIr.IrModule mod, String name) {
        for (IrFunction fn : mod.functions()) {
            if (fn.name().equals(name)) return fn;
        }
        throw new IllegalArgumentException("missing " + name);
    }

    private static boolean containsCallTo(IrFunction fn, String callee) {
        for (var b : fn.blocks()) {
            for (var inst : b.instructions()) {
                if (inst instanceof intrinsic.llvm.LlvmIr.Call c) {
                    String n = c.callee().startsWith("@") ? c.callee().substring(1) : c.callee();
                    if (n.equals(callee)) return true;
                }
            }
        }
        return false;
    }
}

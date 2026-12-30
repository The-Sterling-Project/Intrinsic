package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrModule;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.pass.DseAndStoreForwardPass;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class AuditFixesRegressionTest {

    static final class HelperA {
        static int transform(int x) {
            return x + 10;
        }
    }

    static final class HelperB {
        static int transform(int x) {
            return x * 3;
        }
    }

    static final class Kernels {
        static int longBitCount(long x) {
            return Long.bitCount(x);
        }

        static float fmin(float a, float b) {
            return Math.min(a, b);
        }

        static float fmax(float a, float b) {
            return Math.max(a, b);
        }

        static double dmin(double a, double b) {
            return Math.min(a, b);
        }

        static double dmax(double a, double b) {
            return Math.max(a, b);
        }

        static int ternaryStackMerge(int a, int b, boolean flag) {
            return (flag ? a + 1 : b - 1) + 100;
        }

        static int overloadedAndCrossClassHelpers(int x) {
            return HelperA.transform(x) + HelperB.transform(x) + helper(x) + helper(x, 2);
        }

        static int helper(int x) {
            return x + 1;
        }

        static int helper(int x, int y) {
            return x + y;
        }
    }

    @Test
    void longBitCountTruncatesToI32() throws Throwable {
        MethodType mt = MethodType.methodType(int.class, long.class);
        BytecodeToLlvmIrLowerer.LowerResult lr = BytecodeToLlvmIrLowerer.lower(Kernels.class, "longBitCount", mt);
        assertTrue(lr.supported(), () -> lr.reason());
        MethodHandle mh = LlvmToBytecodeCompiler.compileIrModule(lr.irModule(), "longBitCount");
        assertEquals(0, (int) mh.invokeExact(0L));
        assertEquals(64, (int) mh.invokeExact(-1L));
        assertEquals(Long.bitCount(0x1234_5678_9ABC_DEF0L), (int) mh.invokeExact(0x1234_5678_9ABC_DEF0L));
    }

    @Test
    void floatingPointMinMaxPropagateNaN() throws Throwable {
        MethodType ft = MethodType.methodType(float.class, float.class, float.class);
        MethodHandle fmin = LlvmToBytecodeCompiler.compileIrModule(
                BytecodeToLlvmIrLowerer.lower(Kernels.class, "fmin", ft).irModule(), "fmin");
        MethodHandle fmax = LlvmToBytecodeCompiler.compileIrModule(
                BytecodeToLlvmIrLowerer.lower(Kernels.class, "fmax", ft).irModule(), "fmax");
        assertTrue(Float.isNaN((float) fmin.invokeExact(Float.NaN, 1.0f)));
        assertTrue(Float.isNaN((float) fmin.invokeExact(1.0f, Float.NaN)));
        assertTrue(Float.isNaN((float) fmax.invokeExact(Float.NaN, 1.0f)));
        assertTrue(Float.isNaN((float) fmax.invokeExact(1.0f, Float.NaN)));
        assertEquals(1.0f, (float) fmin.invokeExact(1.0f, 2.0f));
        assertEquals(2.0f, (float) fmax.invokeExact(1.0f, 2.0f));

        MethodType dt = MethodType.methodType(double.class, double.class, double.class);
        MethodHandle dmin = LlvmToBytecodeCompiler.compileIrModule(
                BytecodeToLlvmIrLowerer.lower(Kernels.class, "dmin", dt).irModule(), "dmin");
        MethodHandle dmax = LlvmToBytecodeCompiler.compileIrModule(
                BytecodeToLlvmIrLowerer.lower(Kernels.class, "dmax", dt).irModule(), "dmax");
        assertTrue(Double.isNaN((double) dmin.invokeExact(Double.NaN, 1.0)));
        assertTrue(Double.isNaN((double) dmin.invokeExact(1.0, Double.NaN)));
        assertTrue(Double.isNaN((double) dmax.invokeExact(Double.NaN, 1.0)));
        assertTrue(Double.isNaN((double) dmax.invokeExact(1.0, Double.NaN)));
    }

    @Test
    void nonEmptyOperandStackMergeCompilesAndComputesCorrectly() throws Throwable {
        MethodType mt = MethodType.methodType(int.class, int.class, int.class, boolean.class);
        BytecodeToLlvmIrLowerer.LowerResult lr = BytecodeToLlvmIrLowerer.lower(Kernels.class, "ternaryStackMerge", mt);
        assertTrue(lr.supported(), () -> lr.reason());
        MethodHandle mh = LlvmToBytecodeCompiler.compileIrModule(lr.irModule(), "ternaryStackMerge");
        assertEquals(106, (int) mh.invokeExact(5, 20, 1));
        assertEquals(119, (int) mh.invokeExact(5, 20, 0));
    }

    @Test
    void overloadedAndCrossClassHelpersDoNotCollide() throws Throwable {
        MethodType mt = MethodType.methodType(int.class, int.class);
        BytecodeToLlvmIrLowerer.LowerResult lr = BytecodeToLlvmIrLowerer.lower(Kernels.class, "overloadedAndCrossClassHelpers", mt);
        assertTrue(lr.supported(), () -> lr.reason());
        MethodHandle mh = LlvmToBytecodeCompiler.compileIrModule(lr.irModule(), "overloadedAndCrossClassHelpers");
        assertEquals(Kernels.overloadedAndCrossClassHelpers(4), (int) mh.invokeExact(4));
        assertEquals(Kernels.overloadedAndCrossClassHelpers(-2), (int) mh.invokeExact(-2));
    }

    @Test
    void parserResolvesAttributeGroupsAndOptimizerPreservesFlags() {
        String ir = """
                define i32 @callee(i32 %x) #0 {
                entry:
                  %r = add i32 %x, 1
                  ret i32 %r
                }

                define i32 @caller(i32 %x) #1 {
                entry:
                  %r = call i32 @callee(i32 %x)
                  ret i32 %r
                }

                attributes #0 = { alwaysinline nounwind }
                attributes #1 = { noinline }
                """;
        IrModule mod = LlvmIrParser.parse(ir);
        IrFunction callee = mod.functions().get(0);
        IrFunction caller = mod.functions().get(1);
        assertTrue(callee.alwaysInline());
        assertFalse(callee.noInline());
        assertTrue(caller.noInline());
        assertFalse(caller.alwaysInline());

        IrFunction optCaller = LlvmIrOptimizer.optimize(caller);
        assertTrue(optCaller.noInline());
    }

    @Test
    void dseTreatsPtrToIntOfAllocaAsEscape() {
        String ir = """
                define i64 @escape(i32 %x) {
                entry:
                  %p = alloca i32
                  store i32 %x, ptr %p
                  %addr = ptrtoint ptr %p to i64
                  ret i64 %addr
                }
                """;
        IrFunction fn = LlvmIrParser.parse(ir).functions().get(0);
        var blocks = DseAndStoreForwardPass.run(fn.blocks(), Map.of(), fn.params());
        boolean hasStore = blocks.stream()
                .flatMap(b -> b.instructions().stream())
                .anyMatch(i -> i instanceof Store);
        assertTrue(hasStore, "Store to ptrtoint-escaped alloca must not be eliminated");
    }

    @Test
    void directHeapArrayLoadStoreSelectAndMemcpyWork() throws Throwable {
        String ir = """
                define i32 @directLoadStore(ptr %arr, i32 %v) {
                entry:
                  %old = load i32, ptr %arr
                  store i32 %v, ptr %arr
                  ret i32 %old
                }

                define i32 @selectPtr(ptr %arr, i1 %pickSecond) {
                entry:
                  %p1 = getelementptr inbounds i32, ptr %arr, i64 1
                  %p = select i1 %pickSecond, ptr %p1, ptr %arr
                  %v = load i32, ptr %p
                  ret i32 %v
                }

                define void @copyFirstTwo(ptr %dst, ptr %src) {
                entry:
                  call void @llvm.memcpy.p0.p0.i64(ptr %dst, ptr %src, i64 8, i1 false)
                  ret void
                }

                define void @zeroFirstTwo(ptr %dst) {
                entry:
                  call void @llvm.memset.p0.i64(ptr %dst, i8 0, i64 8, i1 false)
                  ret void
                }
                """;
        IrModule parsed = LlvmIrParser.parse(ir);
        // Mark pointer params as heap int[] arrays
        IrModule mod = new IrModule(parsed.functions().stream()
                .map(f -> new IrFunction(f.name(), f.returnType(),
                        f.params().stream()
                                .map(p -> p.type() == LlvmIr.IrType.PTR
                                        ? new LlvmIr.IrParam(p.type(), p.name(), p.noalias(), "[I")
                                        : p)
                                .toList(),
                        f.blocks(), f.alwaysInline(), f.inlineHint(), f.noInline()))
                .toList());

        int[] arr = {42, 99, 7};
        MethodHandle direct = LlvmToBytecodeCompiler.compileIrModule(mod, "directLoadStore");
        assertEquals(42, (int) direct.invokeExact(arr, 123));
        assertEquals(123, arr[0]);

        MethodHandle sel = LlvmToBytecodeCompiler.compileIrModule(mod, "selectPtr");
        assertEquals(123, (int) sel.invokeExact(arr, 0));
        assertEquals(99, (int) sel.invokeExact(arr, 1));

        int[] dst = new int[3];
        int[] src = {11, 22, 33};
        MethodHandle copy = LlvmToBytecodeCompiler.compileIrModule(mod, "copyFirstTwo");
        copy.invokeExact(dst, src);
        assertArrayEquals(new int[]{11, 22, 0}, dst);

        MethodHandle zero = LlvmToBytecodeCompiler.compileIrModule(mod, "zeroFirstTwo");
        zero.invokeExact(dst);
        assertArrayEquals(new int[]{0, 0, 0}, dst);
    }

    @Test
    void explainIrOnlyReportsMissingReassocForFloatingReductionCycles() {
        String nonReductionIr = """
                define float @plainAdd(ptr %a, ptr %b) {
                entry:
                  %va = load float, ptr %a, align 4
                  %vb = load float, ptr %b, align 4
                  %sum = fadd float %va, %vb
                  ret float %sum
                }
                """;
        String plainExplain = LlvmToBytecodeCompiler.explainIr(nonReductionIr, "plainAdd");
        assertFalse(plainExplain.contains("floating-point reduction uses fadd without reassoc"),
                () -> "Unexpected reduction diagnostic for non-reduction fadd:\n" + plainExplain);

        String reductionIr = """
                define float @sumStrict(ptr %a, i32 %n) {
                entry:
                  %cmp0 = icmp sle i32 %n, 0
                  br i1 %cmp0, label %exit, label %loop
                loop:
                  %i = phi i32 [ 0, %entry ], [ %inext, %loop ]
                  %acc = phi float [ 0.0, %entry ], [ %accnext, %loop ]
                  %gep = getelementptr inbounds float, ptr %a, i32 %i
                  %v = load float, ptr %gep, align 4
                  %accnext = fadd float %acc, %v
                  %inext = add nuw nsw i32 %i, 1
                  %done = icmp eq i32 %inext, %n
                  br i1 %done, label %exit, label %loop
                exit:
                  %res = phi float [ 0.0, %entry ], [ %accnext, %loop ]
                  ret float %res
                }
                """;
        String reductionExplain = LlvmToBytecodeCompiler.explainIr(reductionIr, "sumStrict");
        assertTrue(reductionExplain.contains("floating-point reduction uses fadd without reassoc"),
                () -> "Expected reduction diagnostic for strict fadd reduction:\n" + reductionExplain);
    }

    @Test
    void unreachableFreesAllocaAndThrowsIllegalState() throws Throwable {
        String ir = """
                define i32 @boom(i32 %x) {
                entry:
                  %buf = alloca [16 x i32], align 4
                  %p = getelementptr inbounds i32, ptr %buf, i32 0
                  store i32 %x, ptr %p, align 4
                  unreachable
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "boom");
        assertThrows(IllegalStateException.class, () -> {
            int ignored = (int) mh.invokeExact(7);
        });
    }

    private static int privateStaticDouble(int x) {
        return x + x;
    }

    @Test
    void optimizeMethodHandlesPrivateStaticAndOptimizePackageRejectsBlank() throws Throwable {
        assertThrows(NullPointerException.class, () -> intrinsic.Intrinsic.optimizePackage(null));
        assertThrows(IllegalArgumentException.class, () -> intrinsic.Intrinsic.optimizePackage(""));
        assertThrows(IllegalArgumentException.class, () -> intrinsic.Intrinsic.optimizePackage("   "));

        MethodHandle mh = intrinsic.Intrinsic.optimizeMethod(
                java.lang.invoke.MethodHandles.lookup(),
                AuditFixesRegressionTest.class,
                "privateStaticDouble",
                MethodType.methodType(int.class, int.class));
        assertEquals(24, (int) mh.invokeExact(12));
    }
}

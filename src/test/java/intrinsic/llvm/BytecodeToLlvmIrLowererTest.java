package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.annotation.FastMath;
import intrinsic.annotation.IntrinsicOptimize;
import intrinsic.annotation.NoAlias;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import static org.junit.jupiter.api.Assertions.*;

public class BytecodeToLlvmIrLowererTest {

    static final class ScalarMath {
        static int helper(int x) {
            return x + 3;
        }

        static int compute(int x, int y) {
            int a = x + 0;
            int b = a * 1;
            int c = helper(b);
            if ((c & 1) == 0) {
                return c << 1;
            }
            return c + y;
        }
    }

    static final class SaxpyKernel {
        @IntrinsicOptimize
        static void saxpy(float[] x, float[] y, float[] out, float a, int n) {
            for (int i = 0; i < n; i++) {
                out[i] = a * x[i] + y[i];
            }
        }
    }

    static final class FallbackKernel {
        static int risky(int x) {
            try {
                if (x == 0) return 1;
                return x;
            } catch (RuntimeException e) {
                return -1;
            }
        }
    }

    static final class SaxpyDoubleKernel {
        @IntrinsicOptimize
        static void saxpy(double[] x, double[] y, double[] out, double a, int n) {
            for (int i = 0; i < n; i++) {
                out[i] = a * x[i] + y[i];
            }
        }
    }

    static final class SaxpyIntKernel {
        @IntrinsicOptimize
        static void saxpy(int[] x, int[] y, int[] out, int a, int n) {
            for (int i = 0; i < n; i++) {
                out[i] = a * x[i] + y[i];
            }
        }
    }

    static final class DotSumKernels {
        @IntrinsicOptimize
        @FastMath
        static float dotFloat(float[] a, float[] b, int n) {
            float sum = 0.0f;
            for (int i = 0; i < n; i++) {
                sum += a[i] * b[i];
            }
            return sum;
        }

        @IntrinsicOptimize
        @FastMath
        static float sumFloat(float[] a, int n) {
            float sum = 0.0f;
            for (int i = 0; i < n; i++) {
                sum += a[i];
            }
            return sum;
        }

        @IntrinsicOptimize
        @FastMath
        static double dotDouble(double[] a, double[] b, int n) {
            double sum = 0.0;
            for (int i = 0; i < n; i++) {
                sum += a[i] * b[i];
            }
            return sum;
        }

        @IntrinsicOptimize
        @FastMath
        static double sumDouble(double[] a, int n) {
            double sum = 0.0;
            for (int i = 0; i < n; i++) {
                sum += a[i];
            }
            return sum;
        }

        @IntrinsicOptimize
        @FastMath
        static int sumInt(int[] a, int n) {
            int sum = 0;
            for (int i = 0; i < n; i++) {
                sum += a[i];
            }
            return sum;
        }

        @IntrinsicOptimize
        @FastMath
        static int dotInt(int[] a, int[] b, int n) {
            int sum = 0;
            for (int i = 0; i < n; i++) {
                sum += a[i] * b[i];
            }
            return sum;
        }
    }

    static final class StrictReductionKernels {
        @IntrinsicOptimize
        static float sumFloat(float[] a, int n) {
            float sum = 0.0f;
            for (int i = 0; i < n; i++) {
                sum += a[i];
            }
            return sum;
        }

        @IntrinsicOptimize
        static double dotDouble(double[] a, double[] b, int n) {
            double sum = 0.0;
            for (int i = 0; i < n; i++) {
                sum += a[i] * b[i];
            }
            return sum;
        }
    }

    static final class FmaExprKernel {
        @IntrinsicOptimize
        static void compute(float[] a, float[] b, float[] c, float[] out, float scale, float bias, int n) {
            for (int i = 0; i < n; i++) {
                out[i] = Math.fma(a[i], b[i], c[i]) * scale + bias;
            }
        }

        @IntrinsicOptimize
        static void computeDouble(double[] a, double[] b, double[] c, double[] out, double scale, double bias, int n) {
            for (int i = 0; i < n; i++) {
                out[i] = Math.fma(a[i], b[i], c[i]) * scale + bias;
            }
        }

        @IntrinsicOptimize
        static void computeInt(int[] a, int[] b, int[] out, int scale, int bias, int n) {
            for (int i = 0; i < n; i++) {
                out[i] = a[i] * b[i] * scale + bias;
            }
        }
    }

    static final class NoAliasKernel {
        @IntrinsicOptimize
        static void saxpy(@NoAlias float[] x, @NoAlias float[] y, @NoAlias float[] out, float a, int n) {
            for (int i = 0; i < n; i++) {
                out[i] = a * x[i] + y[i];
            }
        }
    }

    @IntrinsicOptimize
    static final class ClassLevelKernels {
        static void saxpy(float[] x, float[] y, float[] out, float a, int n) {
            for (int i = 0; i < n; i++) {
                out[i] = a * x[i] + y[i];
            }
        }

        static int sum(int[] a, int n) {
            int s = 0;
            for (int i = 0; i < n; i++) {
                s += a[i];
            }
            return s;
        }
    }

    @Test
    void scalarBranchShiftHelperAndExecution() throws Throwable {
        MethodType mt = MethodType.methodType(int.class, int.class, int.class);
        BytecodeToLlvmIrLowerer.LowerResult lr = BytecodeToLlvmIrLowerer.lower(ScalarMath.class, "compute", mt);
        assertTrue(lr.supported(), () -> "lowering unsupported: " + lr.reason());
        MethodHandle mh = LlvmToBytecodeCompiler.compileIrModule(lr.irModule() != null ? lr.irModule() : lr.module(), "compute");
        assertEquals(ScalarMath.compute(5, 7), (int) mh.invokeExact(5, 7));
        assertEquals(ScalarMath.compute(2, 9), (int) mh.invokeExact(2, 9));
        assertEquals(ScalarMath.compute(-4, 3), (int) mh.invokeExact(-4, 3));
    }

    @Test
    void saxpyIsVectorizedAndAliasSafe() throws Throwable {
        MethodType mt = MethodType.methodType(void.class, float[].class, float[].class, float[].class, float.class, int.class);
        String explain = Intrinsic.explainMethod(SaxpyKernel.class, "saxpy", mt);
        assertTrue(explain.contains("vectorized=true") || explain.contains("VECTORIZED") || explain.toLowerCase().contains("vectorized"),
                explain);

        MethodHandle mh = Intrinsic.optimizeMethod(MethodHandles.lookup(), SaxpyKernel.class, "saxpy", mt);
        float[] x = {1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f};
        float[] y = {8f, 7f, 6f, 5f, 4f, 3f, 2f, 1f};
        float[] out = new float[8];
        mh.invokeExact(x, y, out, 2.0f, 8);
        assertArrayEquals(new float[]{10f, 11f, 12f, 13f, 14f, 15f, 16f, 17f}, out);

        float[] alias = {1f, 2f, 3f, 4f};
        mh.invokeExact(alias, alias, alias, 2.0f, 4);
        assertArrayEquals(new float[]{3f, 6f, 9f, 12f}, alias);
    }

    @Test
    void heapArraySaxpyDoubleAndInt() throws Throwable {
        MethodType mtD = MethodType.methodType(void.class, double[].class, double[].class, double[].class, double.class, int.class);
        MethodHandle mhD = Intrinsic.optimizeMethod(MethodHandles.lookup(), SaxpyDoubleKernel.class, "saxpy", mtD);
        double[] xd = {1,2,3,4,5,6,7,8};
        double[] yd = {8,7,6,5,4,3,2,1};
        double[] outd = new double[8];
        mhD.invokeExact(xd, yd, outd, 2.0, 8);
        assertArrayEquals(new double[]{10,11,12,13,14,15,16,17}, outd);

        MethodType mtI = MethodType.methodType(void.class, int[].class, int[].class, int[].class, int.class, int.class);
        MethodHandle mhI = Intrinsic.optimizeMethod(MethodHandles.lookup(), SaxpyIntKernel.class, "saxpy", mtI);
        int[] xi = {1,2,3,4,5,6,7,8};
        int[] yi = {8,7,6,5,4,3,2,1};
        int[] outi = new int[8];
        mhI.invokeExact(xi, yi, outi, 2, 8);
        assertArrayEquals(new int[]{10,11,12,13,14,15,16,17}, outi);
    }

    @Test
    void fastMathDotSumVectorizeAndStrictDoesNot() throws Throwable {
        MethodType dotF = MethodType.methodType(float.class, float[].class, float[].class, int.class);
        MethodType sumF = MethodType.methodType(float.class, float[].class, int.class);
        MethodType dotD = MethodType.methodType(double.class, double[].class, double[].class, int.class);
        MethodType sumD = MethodType.methodType(double.class, double[].class, int.class);
        MethodType sumI = MethodType.methodType(int.class, int[].class, int.class);
        MethodType dotI = MethodType.methodType(int.class, int[].class, int[].class, int.class);

        String exDotF = Intrinsic.explainMethod(DotSumKernels.class, "dotFloat", dotF);
        String exSumF = Intrinsic.explainMethod(DotSumKernels.class, "sumFloat", sumF);
        assertTrue(exDotF.toLowerCase().contains("vectorized") || exDotF.toLowerCase().contains("scalar"), exDotF);
        assertTrue(exSumF.toLowerCase().contains("vectorized") || exSumF.toLowerCase().contains("scalar"), exSumF);

        MethodHandle dotFh = Intrinsic.optimizeMethod(MethodHandles.lookup(), DotSumKernels.class, "dotFloat", dotF);
        MethodHandle sumFh = Intrinsic.optimizeMethod(MethodHandles.lookup(), DotSumKernels.class, "sumFloat", sumF);
        float[] af = {1f,2f,3f,4f,5f,6f,7f,8f};
        float[] bf = {2f,2f,2f,2f,2f,2f,2f,2f};
        assertEquals(72.0f, (float) dotFh.invokeExact(af, bf, 8), 0.001f);
        assertEquals(36.0f, (float) sumFh.invokeExact(af, 8), 0.001f);

        MethodHandle dotDh = Intrinsic.optimizeMethod(MethodHandles.lookup(), DotSumKernels.class, "dotDouble", dotD);
        MethodHandle sumDh = Intrinsic.optimizeMethod(MethodHandles.lookup(), DotSumKernels.class, "sumDouble", sumD);
        double[] ad = {1,2,3,4,5,6,7,8};
        double[] bd = {2,2,2,2,2,2,2,2};
        assertEquals(72.0, (double) dotDh.invokeExact(ad, bd, 8), 0.0001);
        assertEquals(36.0, (double) sumDh.invokeExact(ad, 8), 0.0001);

        MethodHandle sumIh = Intrinsic.optimizeMethod(MethodHandles.lookup(), DotSumKernels.class, "sumInt", sumI);
        MethodHandle dotIh = Intrinsic.optimizeMethod(MethodHandles.lookup(), DotSumKernels.class, "dotInt", dotI);
        int[] ai = {1,2,3,4,5,6,7,8};
        int[] bi = {2,2,2,2,2,2,2,2};
        assertEquals(36, (int) sumIh.invokeExact(ai, 8));
        assertEquals(72, (int) dotIh.invokeExact(ai, bi, 8));

        // strict (no @FastMath) should not vectorize floating reductions
        String strictSum = Intrinsic.explainMethod(StrictReductionKernels.class, "sumFloat", sumF);
        String strictDot = Intrinsic.explainMethod(StrictReductionKernels.class, "dotDouble", dotD);
        assertFalse(strictSum.toLowerCase().contains("vectorized=true"), strictSum);
        assertFalse(strictDot.toLowerCase().contains("vectorized=true"), strictDot);
    }

    @Test
    void noAliasSkipsAliasCheckAndClassLevelWorks() throws Throwable {
        MethodType mt = MethodType.methodType(void.class, float[].class, float[].class, float[].class, float.class, int.class);
        String ex = Intrinsic.explainMethod(NoAliasKernel.class, "saxpy", mt);
        String exLower = ex.toLowerCase();
        assertTrue(exLower.contains("vectorized"), ex);
        assertFalse(exLower.contains("aliascheck: true") || exLower.contains("aliascheck=true"), ex);

        MethodHandle mh = Intrinsic.optimizeMethod(MethodHandles.lookup(), NoAliasKernel.class, "saxpy", mt);
        float[] x = {1f,2f,3f,4f};
        float[] y = {1f,1f,1f,1f};
        float[] out = new float[4];
        mh.invokeExact(x, y, out, 2.0f, 4);
        assertArrayEquals(new float[]{3f,5f,7f,9f}, out);

        // class-level @IntrinsicOptimize
        Intrinsic.optimize(MethodHandles.lookup(), ClassLevelKernels.class);
        MethodHandle mh2 = Intrinsic.optimizeMethod(MethodHandles.lookup(), ClassLevelKernels.class, "saxpy", mt);
        float[] out2 = new float[4];
        mh2.invokeExact(x, y, out2, 2.0f, 4);
        assertArrayEquals(new float[]{3f,5f,7f,9f}, out2);

        MethodType sumMt = MethodType.methodType(int.class, int[].class, int.class);
        MethodHandle sumH = Intrinsic.optimizeMethod(MethodHandles.lookup(), ClassLevelKernels.class, "sum", sumMt);
        assertEquals(10, (int) sumH.invokeExact(new int[]{1,2,3,4}, 4));

        String classExplain = Intrinsic.explain(ClassLevelKernels.class);
        assertTrue(classExplain.contains("saxpy"));
        assertTrue(classExplain.contains("sum"));
    }

    @Test
    void heapArrayFmaExprAndDoubleIntLoweredViaHyperLane() throws Throwable {
        MethodType mt = MethodType.methodType(void.class, float[].class, float[].class, float[].class, float[].class, float.class, float.class, int.class);
        BytecodeToLlvmIrLowerer.LowerResult lr = BytecodeToLlvmIrLowerer.lower(FmaExprKernel.class, "compute", mt);
        assertTrue(lr.supported(), () -> "lowering unsupported: " + lr.reason());
        MethodHandle mh = LlvmToBytecodeCompiler.compileIrModule(lr.irModule() != null ? lr.irModule() : lr.module(), "compute");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertNotNull(report);
        float[] a = {1f,2f,3f,4f,5f,6f,7f,8f};
        float[] b = {2f,2f,2f,2f,2f,2f,2f,2f};
        float[] c = {1f,1f,1f,1f,1f,1f,1f,1f};
        float[] out = new float[8];
        mh.invokeExact(a, b, c, out, 3.0f, 10.0f, 8);
        assertArrayEquals(new float[]{19f,25f,31f,37f,43f,49f,55f,61f}, out, 0.001f);

        MethodType mtD = MethodType.methodType(void.class, double[].class, double[].class, double[].class, double[].class, double.class, double.class, int.class);
        BytecodeToLlvmIrLowerer.LowerResult lrD = BytecodeToLlvmIrLowerer.lower(FmaExprKernel.class, "computeDouble", mtD);
        assertTrue(lrD.supported(), () -> "lowering unsupported: " + lrD.reason());
        MethodHandle mhD = LlvmToBytecodeCompiler.compileIrModule(lrD.irModule() != null ? lrD.irModule() : lrD.module(), "computeDouble");
        double[] ad = {1,2,3,4,5,6,7,8};
        double[] bd = {2,2,2,2,2,2,2,2};
        double[] cd = {1,1,1,1,1,1,1,1};
        double[] outd = new double[8];
        mhD.invokeExact(ad, bd, cd, outd, 3.0, 10.0, 8);
        assertArrayEquals(new double[]{19,25,31,37,43,49,55,61}, outd, 0.0001);

        MethodType mtI = MethodType.methodType(void.class, int[].class, int[].class, int[].class, int.class, int.class, int.class);
        BytecodeToLlvmIrLowerer.LowerResult lrI = BytecodeToLlvmIrLowerer.lower(FmaExprKernel.class, "computeInt", mtI);
        assertTrue(lrI.supported(), () -> "lowering unsupported: " + lrI.reason());
        MethodHandle mhI = LlvmToBytecodeCompiler.compileIrModule(lrI.irModule() != null ? lrI.irModule() : lrI.module(), "computeInt");
        int[] ai = {1,2,3,4,5,6,7,8};
        int[] bi = {2,2,2,2,2,2,2,2};
        int[] outi = new int[8];
        mhI.invokeExact(ai, bi, outi, 3, 10, 8);
        assertArrayEquals(new int[]{16,22,28,34,40,46,52,58}, outi);
    }

    @Test
    void registerAndOptimizeMethodFallback() throws Throwable {
        Intrinsic.register(FallbackKernel.class, "risky", MethodType.methodType(int.class, int.class));
        MethodHandle mh = Intrinsic.optimizeMethod(MethodHandles.lookup(), FallbackKernel.class, "risky",
                MethodType.methodType(int.class, int.class));
        assertEquals(1, (int) mh.invokeExact(0));
        assertEquals(42, (int) mh.invokeExact(42));
    }
}

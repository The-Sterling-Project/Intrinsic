package intrinsic.bench;

import intrinsic.Intrinsic;
import intrinsic.annotation.FastMath;
import intrinsic.annotation.IntrinsicOptimize;
import intrinsic.annotation.NoAlias;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

public final class JavaBytecodeLoweringBenchmark {

    private static final int[] SIZES = {64, 1_024, 65_536};
    private static final int WARMUP_ITERS = 6;
    private static final int MEASURE_ITERS = 7;
    private static final long WARMUP_NANOS = 250_000_000L;
    private static final long MEASURE_NANOS = 250_000_000L;

    private static volatile double SINK;

    private interface Task {
        void run() throws Throwable;
    }

    @IntrinsicOptimize
    static final class LoweredKernels {
        static void saxpy(@NoAlias float[] a, @NoAlias float[] b, @NoAlias float[] out, float alpha, int n) {
            for (int i = 0; i < n; i++) {
                out[i] = alpha * a[i] + b[i];
            }
        }

        static void saxpyAlias(float[] a, float[] b, float[] out, float alpha, int n) {
            for (int i = 0; i < n; i++) {
                out[i] = alpha * a[i] + b[i];
            }
        }

        @FastMath
        static float dot(@NoAlias float[] a, @NoAlias float[] b, int n) {
            float sum = 0.0f;
            for (int i = 0; i < n; i++) {
                sum += a[i] * b[i];
            }
            return sum;
        }

        static int scalarChain(int x, int n) {
            int v = x;
            for (int i = 0; i < n; i++) {
                v = step(v, i);
            }
            return v;
        }

        static int step(int v, int i) {
            int a = (v * 3) + (i ^ 0x9E3779B9);
            int b = Integer.rotateLeft(a, 7);
            int c = b ^ (b >>> 13);
            return c + (v & 0xFF);
        }
    }

    static final class PlainKernels {
        static void saxpy(float[] a, float[] b, float[] out, float alpha, int n) {
            for (int i = 0; i < n; i++) {
                out[i] = alpha * a[i] + b[i];
            }
        }

        static float dot(float[] a, float[] b, int n) {
            float sum = 0.0f;
            for (int i = 0; i < n; i++) {
                sum += a[i] * b[i];
            }
            return sum;
        }

        static int scalarChain(int x, int n) {
            int v = x;
            for (int i = 0; i < n; i++) {
                v = step(v, i);
            }
            return v;
        }

        private static int step(int v, int i) {
            int a = (v * 3) + (i ^ 0x9E3779B9);
            int b = Integer.rotateLeft(a, 7);
            int c = b ^ (b >>> 13);
            return c + (v & 0xFF);
        }
    }

    private static final MethodHandle SAXPY_NOALIAS;
    private static final MethodHandle SAXPY_ALIAS;
    private static final MethodHandle DOT_FASTMATH;
    private static final MethodHandle SCALAR_CHAIN;

    static {
        try {
            Intrinsic.initialize();
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            SAXPY_NOALIAS = Intrinsic.optimizeMethod(lookup, LoweredKernels.class, "saxpy",
                    MethodType.methodType(void.class, float[].class, float[].class, float[].class, float.class, int.class));
            SAXPY_ALIAS = Intrinsic.optimizeMethod(lookup, LoweredKernels.class, "saxpyAlias",
                    MethodType.methodType(void.class, float[].class, float[].class, float[].class, float.class, int.class));
            DOT_FASTMATH = Intrinsic.optimizeMethod(lookup, LoweredKernels.class, "dot",
                    MethodType.methodType(float.class, float[].class, float[].class, int.class));
            SCALAR_CHAIN = Intrinsic.optimizeMethod(lookup, LoweredKernels.class, "scalarChain",
                    MethodType.methodType(int.class, int.class, int.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    private JavaBytecodeLoweringBenchmark() {
    }

    public static void main(String[] args) throws Throwable {
        Locale.setDefault(Locale.ROOT);
        System.out.println("=== JavaBytecodeLoweringBenchmark ===");
        System.out.println("JVM         : " + System.getProperty("java.vm.name") + " " + System.getProperty("java.runtime.version"));
        System.out.println("Methodology : " + WARMUP_ITERS + " warmup x " + (WARMUP_NANOS / 1_000_000)
                + "ms, " + MEASURE_ITERS + " measured x " + (MEASURE_NANOS / 1_000_000)
                + "ms, median ns/op");
        System.out.println();

        for (int n : SIZES) {
            runSaxpy(n);
        }
        System.out.println();
        for (int n : SIZES) {
            runDot(n);
        }
        System.out.println();
        for (int n : SIZES) {
            runAliasGuard(n);
        }
        System.out.println();
        runScalarChain();

        System.out.println();
        System.out.println("SINK=" + SINK);
    }

    private static void runSaxpy(int n) throws Throwable {
        float[] a = floats(n, 1L);
        float[] b = floats(n, 2L);
        float[] outPlain = new float[n];
        float[] outLowered = new float[n];
        float alpha = 2.0f;

        // numerical equivalence
        PlainKernels.saxpy(a, b, outPlain, alpha, n);
        invokeSaxpyNoAlias(a, b, outLowered, alpha, n);
        assertArrayClose(outPlain, outLowered, 1e-5f, "saxpy n=" + n);

        // also verify alias case works for lowered kernel
        float[] alias = floats(n, 3L);
        float[] aliasExpected = alias.clone();
        PlainKernels.saxpy(aliasExpected, aliasExpected, aliasExpected, alpha, n);
        float[] aliasActual = alias.clone();
        invokeSaxpyNoAlias(aliasActual, aliasActual, aliasActual, alpha, n);
        // noalias kernel is only safe for non-aliasing calls by contract, so do not call it aliased
        float[] aliasGuardActual = alias.clone();
        invokeSaxpyAlias(aliasGuardActual, aliasGuardActual, aliasGuardActual, alpha, n);
        assertArrayClose(aliasExpected, aliasGuardActual, 1e-5f, "saxpy alias-guard n=" + n);

        Measurement plain = measure(() -> {
            PlainKernels.saxpy(a, b, outPlain, alpha, n);
            SINK += outPlain[(int) ((System.nanoTime() & 0x7fffffffL) % n)];
        });
        Measurement lowered = measure(() -> {
            invokeSaxpyNoAlias(a, b, outLowered, alpha, n);
            SINK += outLowered[(int) ((System.nanoTime() & 0x7fffffffL) % n)];
        });

        double bytes = 3.0 * 4.0 * n;
        double plainGb = bytes / plain.ns;
        double loweredGb = bytes / lowered.ns;
        double speedup = plain.ns / lowered.ns;
        System.out.printf(Locale.ROOT,
                "SAXPY float[] n=%-6d  plain %9.1f ns/op %7.2f GB/s  | lowered @IntrinsicOptimize+@NoAlias+VectorSupport %9.1f ns/op %7.2f GB/s  | speedup %6.2fx%n",
                n, plain.ns, plainGb, lowered.ns, loweredGb, speedup);
    }

    private static void runDot(int n) throws Throwable {
        float[] a = floats(n, 11L);
        float[] b = floats(n, 12L);

        float plainVal = PlainKernels.dot(a, b, n);
        float loweredVal = invokeDot(a, b, n);
        assertClose(plainVal, loweredVal, Math.max(1e-3f, Math.abs(plainVal) * 1e-4f), "dot n=" + n);

        Measurement plain = measure(() -> SINK += PlainKernels.dot(a, b, n));
        Measurement lowered = measure(() -> SINK += invokeDot(a, b, n));

        double bytes = 2.0 * 4.0 * n;
        double ops = 2.0 * n;
        System.out.printf(Locale.ROOT,
                "DOT   float[] n=%-6d  plain %9.1f ns/op %7.2f GFLOP/s %7.2f GB/s  | lowered @IntrinsicOptimize+@FastMath+@NoAlias+VectorSupport %9.1f ns/op %7.2f GFLOP/s %7.2f GB/s  | speedup %6.2fx%n",
                n, plain.ns, ops / plain.ns, bytes / plain.ns,
                lowered.ns, ops / lowered.ns, bytes / lowered.ns,
                plain.ns / lowered.ns);
    }

    private static void runAliasGuard(int n) throws Throwable {
        float[] a = floats(n, 21L);
        float[] b = floats(n, 22L);
        float[] outNoAlias = new float[n];
        float[] outGuard = new float[n];
        float alpha = 1.5f;

        invokeSaxpyNoAlias(a, b, outNoAlias, alpha, n);
        invokeSaxpyAlias(a, b, outGuard, alpha, n);
        assertArrayClose(outNoAlias, outGuard, 1e-5f, "alias-guard equivalence n=" + n);

        Measurement noAlias = measure(() -> {
            invokeSaxpyNoAlias(a, b, outNoAlias, alpha, n);
            SINK += outNoAlias[(int) ((System.nanoTime() & 0x7fffffffL) % n)];
        });
        Measurement guarded = measure(() -> {
            invokeSaxpyAlias(a, b, outGuard, alpha, n);
            SINK += outGuard[(int) ((System.nanoTime() & 0x7fffffffL) % n)];
        });

        double bytes = 3.0 * 4.0 * n;
        System.out.printf(Locale.ROOT,
                "ALIAS guard n=%-7d  @NoAlias %9.1f ns/op %7.2f GB/s  | unannotated (IF_ACMPNE guard) %9.1f ns/op %7.2f GB/s  | guard overhead %6.2f%%%n",
                n, noAlias.ns, bytes / noAlias.ns, guarded.ns, bytes / guarded.ns,
                ((guarded.ns / noAlias.ns) - 1.0) * 100.0);
    }

    private static void runScalarChain() throws Throwable {
        int n = 4096;
        int x = 123456789;
        int plainVal = PlainKernels.scalarChain(x, n);
        int loweredVal = invokeScalarChain(x, n);
        if (plainVal != loweredVal) {
            throw new AssertionError("scalarChain mismatch: plain=" + plainVal + " lowered=" + loweredVal);
        }

        Measurement plain = measure(() -> SINK += PlainKernels.scalarChain(x, n));
        Measurement lowered = measure(() -> SINK += invokeScalarChain(x, n));

        System.out.printf(Locale.ROOT,
                "SCALAR chain n=%-5d  plain javac/HotSpot C2 %9.1f ns/op  | lowered @IntrinsicOptimize (PassPipeline+Inliner+CVP+InstCombine) %9.1f ns/op  | speedup %6.2fx%n",
                n, plain.ns, lowered.ns, plain.ns / lowered.ns);
    }

    private static void invokeSaxpyNoAlias(float[] a, float[] b, float[] out, float alpha, int n) throws Throwable {
        SAXPY_NOALIAS.invokeExact(a, b, out, alpha, n);
    }

    private static void invokeSaxpyAlias(float[] a, float[] b, float[] out, float alpha, int n) throws Throwable {
        SAXPY_ALIAS.invokeExact(a, b, out, alpha, n);
    }

    private static float invokeDot(float[] a, float[] b, int n) throws Throwable {
        return (float) DOT_FASTMATH.invokeExact(a, b, n);
    }

    private static int invokeScalarChain(int x, int n) throws Throwable {
        return (int) SCALAR_CHAIN.invokeExact(x, n);
    }

    private static Measurement measure(Task task) throws Throwable {
        for (int i = 0; i < WARMUP_ITERS; i++) {
            runFor(task, WARMUP_NANOS);
        }
        double[] samples = new double[MEASURE_ITERS];
        for (int i = 0; i < MEASURE_ITERS; i++) {
            long t0 = System.nanoTime();
            long calls = runFor(task, MEASURE_NANOS);
            long elapsed = System.nanoTime() - t0;
            samples[i] = (double) elapsed / (double) calls;
        }
        double[] sorted = samples.clone();
        Arrays.sort(sorted);
        double median = sorted[sorted.length / 2];
        double variance = 0.0;
        for (double s : samples) {
            double d = s - median;
            variance += d * d;
        }
        return new Measurement(median, Math.sqrt(variance / samples.length));
    }

    private static long runFor(Task task, long targetNanos) throws Throwable {
        long start = System.nanoTime();
        long calls = 0;
        do {
            int batch = calls == 0 ? 64 : (int) Math.min(65_536L, Math.max(64L, calls));
            for (int i = 0; i < batch; i++) {
                task.run();
            }
            calls += batch;
        } while (System.nanoTime() - start < targetNanos);
        return calls;
    }

    private static float[] floats(int n, long seed) {
        Random rng = new Random(seed);
        float[] v = new float[n];
        for (int i = 0; i < n; i++) {
            v[i] = (rng.nextFloat() * 2.0f) - 1.0f;
        }
        return v;
    }

    private static void assertArrayClose(float[] expected, float[] actual, float tol, String name) {
        if (expected.length != actual.length) {
            throw new AssertionError(name + " length mismatch");
        }
        for (int i = 0; i < expected.length; i++) {
            float diff = Math.abs(expected[i] - actual[i]);
            if (diff > tol) {
                throw new AssertionError(name + " mismatch at " + i + ": expected=" + expected[i] + " actual=" + actual[i] + " diff=" + diff);
            }
        }
    }

    private static void assertClose(float expected, float actual, float tol, String name) {
        float diff = Math.abs(expected - actual);
        if (diff > tol) {
            throw new AssertionError(name + " mismatch: expected=" + expected + " actual=" + actual + " diff=" + diff);
        }
    }

    private record Measurement(double ns, double error) {
    }
}

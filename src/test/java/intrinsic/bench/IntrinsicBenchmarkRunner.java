package intrinsic.bench;

import intrinsic.Intrinsic;
import intrinsic.eval.AdaptiveDispatch;
import intrinsic.eval.ProfitabilityModel;
import intrinsic.internal.misc.Unsafe;
import intrinsic.llvm.HyperLane;
import intrinsic.llvm.LlvmToBytecodeCompiler;
import intrinsic.vector.IntrinsicDouble4;
import intrinsic.vector.IntrinsicFloat8;
import intrinsic.vector.IntrinsicInt16;
import intrinsic.vector.IntrinsicInt8;
import intrinsic.vector.IntrinsicLong4;
import java.lang.foreign.Arena;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

public final class IntrinsicBenchmarkRunner {

    private static final int N = 16_384;
    private static final int SLP_BATCH = 10_000;
    private static final int GEMM_N = 128;
    private static final int BLUR_N = 256;

    private static int warmupIters = 6;
    private static int measureIters = 7;
    private static long warmupNanos = 250_000_000L;
    private static long measureNanos = 250_000_000L;

    private static final Blackhole BLACKHOLE = new Blackhole();
    private static final List<Result> ALL = new ArrayList<>();

    private interface Task {
        void run() throws Throwable;
    }

    private static final class Blackhole {
        volatile long sink;
        float accF;
        double accD;
        int accI;
        long accL;

        void consume(float v) {
            accF += v;
        }

        void consume(double v) {
            accD += v;
        }

        void consume(int v) {
            accI += v;
        }

        void consume(long v) {
            accL += v;
        }

        void flush() {
            sink = Float.floatToRawIntBits(accF) ^ Double.doubleToRawLongBits(accD) ^ accL ^ accI;
        }
    }

    private record Result(
            String category,
            String kernel,
            double nsPerOp,
            double errorNs,
            double bytesPerOp,
            double opsPerOp,
            String opUnit,
            double baselineNs,
            double speedup
    ) {
        double gbps() {
            return bytesPerOp / nsPerOp;
        }

        double gops() {
            return opsPerOp / nsPerOp;
        }
    }

    private IntrinsicBenchmarkRunner() {
    }

    public static void main(String[] args) throws Throwable {
        parseArgs(args);
        Intrinsic.initialize();
        Locale.setDefault(Locale.ROOT);
        printEnvironment();

        try (Arena arena = Arena.ofConfined()) {
            runVectorKernels(arena);
            runScansAndEma(arena);
            runHyperLane(arena);
            runSlp(arena);
            runLoopNests(arena);
            runAdaptiveDispatch(arena);
        }

        System.out.println("\nFINAL BLACKHOLE = " + BLACKHOLE.sink);
    }

    private static void parseArgs(String[] args) {
        for (String arg : args) {
            String[] kv = arg.split("=", 2);
            if (kv.length != 2) {
                continue;
            }
            switch (kv[0]) {
                case "--warmupIters" -> warmupIters = Integer.parseInt(kv[1]);
                case "--measureIters" -> measureIters = Integer.parseInt(kv[1]);
                case "--warmupMs" -> warmupNanos = Long.parseLong(kv[1]) * 1_000_000L;
                case "--measureMs" -> measureNanos = Long.parseLong(kv[1]) * 1_000_000L;
                default -> throw new IllegalArgumentException("Unknown argument: " + arg);
            }
        }
    }

    private static void printEnvironment() {
        String cpu = firstLine("/proc/cpuinfo", "model name");
        String flags = firstLine("/proc/cpuinfo", "flags");
        String avx2 = flags.contains("avx2") ? "AVX2+FMA" : "no AVX2";
        ProfitabilityModel.HardwareProfile profile = ProfitabilityModel.HardwareProfile.detect();
        System.out.println("=== Intrinsic 0.4.0 Throughput Benchmark Suite ===");
        System.out.println("CPU         : " + cpu);
        System.out.println("ISA         : " + avx2);
        System.out.println("Logical CPUs: " + Runtime.getRuntime().availableProcessors());
        System.out.println("JVM         : " + System.getProperty("java.vm.name") + " " + System.getProperty("java.runtime.version"));
        System.out.println("Roofline    : " + profile.arch() + " l1=" + profile.l1Bytes() / 1024
                + "K l2=" + profile.l2Bytes() / (1024 * 1024) + "M l3=" + profile.l3Bytes() / (1024 * 1024)
                + "M regs=" + profile.physicalVecRegs() + " ports=" + profile.executionPorts());
        System.out.println("Methodology : " + warmupIters + " warmup rounds x " + (warmupNanos / 1_000_000)
                + "ms, " + measureIters + " timed rounds x " + (measureNanos / 1_000_000)
                + "ms, median ns/op, off-heap Arena, blackhole accumulation");
        System.out.println("VectorSupport: Float8=" + IntrinsicFloat8.isVectorSupportAvailable()
                + " Double4=" + IntrinsicDouble4.isVectorSupportAvailable()
                + " Int8=" + IntrinsicInt8.isVectorSupportAvailable()
                + " Int16=" + IntrinsicInt16.isVectorSupportAvailable()
                + " Long4=" + IntrinsicLong4.isVectorSupportAvailable());
    }

    private static String firstLine(String file, String prefix) {
        try {
            for (String line : Files.readAllLines(Path.of(file))) {
                if (line.startsWith(prefix)) {
                    return line.substring(line.indexOf(':') + 1).trim();
                }
            }
        } catch (Exception ignored) {
        }
        return "unknown";
    }

    private static long alloc(Arena arena, long bytes, long seed) {
        long addr = arena.allocate(bytes, 64).address();
        Random rng = new Random(seed);
        for (long i = 0; i < bytes; i++) {
            Unsafe.putByte(null, addr + i, (byte) rng.nextInt(256));
        }
        return addr;
    }

    private static long allocFloats(Arena arena, int count, long seed) {
        long addr = alloc(arena, (long) count * Float.BYTES, seed);
        Random rng = new Random(seed);
        for (int i = 0; i < count; i++) {
            Unsafe.putFloat(null, addr + (long) i * Float.BYTES, rng.nextFloat() * 2.0f - 1.0f);
        }
        return addr;
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            throw new IllegalStateException(message);
        }
    }

    private static void verify(String kernel, boolean ok) {
        System.out.println("  [verify] " + kernel + " = " + (ok ? "OK" : "MISMATCH under C2"));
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

    private static Measurement measure(Task task) throws Throwable {
        for (int i = 0; i < warmupIters; i++) {
            runFor(task, warmupNanos);
            BLACKHOLE.flush();
        }
        double[] samples = new double[measureIters];
        for (int i = 0; i < measureIters; i++) {
            long t0 = System.nanoTime();
            long calls = runFor(task, measureNanos);
            long elapsed = System.nanoTime() - t0;
            BLACKHOLE.flush();
            samples[i] = (double) elapsed / (double) calls;
        }
        double[] sorted = samples.clone();
        java.util.Arrays.sort(sorted);
        double median = sorted[sorted.length / 2];
        double variance = 0.0;
        for (double s : samples) {
            double d = s - median;
            variance += d * d;
        }
        return new Measurement(median, Math.sqrt(variance / samples.length), 1);
    }

    private record Measurement(double ns, double error, int batch) {
    }

    private static double addResult(
            String category, String kernel, Measurement m,
            double bytesPerOp, double opsPerOp, String opUnit, double baselineNs) {
        double speedup = baselineNs > 0.0 ? baselineNs / m.ns() : 1.0;
        Result r = new Result(category, kernel, m.ns(), m.error(), bytesPerOp, opsPerOp, opUnit, baselineNs, speedup);
        ALL.add(r);
        System.out.printf(Locale.ROOT, "  %-38s %9.1f ± %6.1f ns  %8.2f GB/s  %8.2f %s  %6.2fx%s%n",
                kernel, m.ns(), m.error(), r.gbps(), r.gops(), opUnit, speedup,
                baselineNs > 0.0 ? "" : "  (baseline)");
        return m.ns();
    }

    private static void section(String title) {
        System.out.println("\n--- " + title + " ---");
    }

    private static void runVectorKernels(Arena arena) throws Throwable {
        section("1D Vector Kernels (n=16384, off-heap Arena)");
        long fa = allocFloats(arena, N, 1L);
        long fb = allocFloats(arena, N, 2L);
        long fc = allocFloats(arena, N, 3L);
        long fo = alloc(arena, (long) N * Float.BYTES, 4L);

        long da = alloc(arena, (long) N * Double.BYTES, 5L);
        long db = alloc(arena, (long) N * Double.BYTES, 6L);
        long dc = alloc(arena, (long) N * Double.BYTES, 7L);
        long dout = alloc(arena, (long) N * Double.BYTES, 8L);
        Random rng = new Random(9L);
        for (int i = 0; i < N; i++) {
            Unsafe.putDouble(null, da + (long) i * Double.BYTES, rng.nextDouble() * 2.0 - 1.0);
            Unsafe.putDouble(null, db + (long) i * Double.BYTES, rng.nextDouble() * 2.0 - 1.0);
            Unsafe.putDouble(null, dc + (long) i * Double.BYTES, rng.nextDouble() * 2.0 - 1.0);
        }

        long ba = alloc(arena, N, 10L);
        long bb = alloc(arena, N, 11L);
        long sa = alloc(arena, (long) N * Short.BYTES, 12L);
        long sb = alloc(arena, (long) N * Short.BYTES, 13L);
        long la = alloc(arena, (long) N * Long.BYTES, 14L);
        for (int i = 0; i < N; i++) {
            Unsafe.putShort(null, sa + (long) i * Short.BYTES, (short) rng.nextInt(32767));
            Unsafe.putShort(null, sb + (long) i * Short.BYTES, (short) rng.nextInt(32767));
            Unsafe.putLong(null, la + (long) i * Long.BYTES, rng.nextLong() >>> 33);
        }

        double sFma = addResult("1D", "scalarOffHeap_fmaF32", measure(() -> {
            for (int i = 0; i < N; i++) {
                long off = (long) i * Float.BYTES;
                float v = Unsafe.getFloat(null, fa + off) * Unsafe.getFloat(null, fb + off)
                        + Unsafe.getFloat(null, fc + off);
                Unsafe.putFloat(null, fo + off, v);
            }
            BLACKHOLE.consume(Unsafe.getFloat(null, fo + (long) (N - 1) * Float.BYTES));
        }), 16.0 * N, 2.0 * N, "GFLOP/s", -1.0);
        addResult("1D", "IntrinsicFloat8.fmaLoop", measure(() -> {
            IntrinsicFloat8.fmaLoop(fa, fb, fc, fo, N);
            BLACKHOLE.consume(Unsafe.getFloat(null, fo + (long) (N - 1) * Float.BYTES));
        }), 16.0 * N, 2.0 * N, "GFLOP/s", sFma);

        double sDotF32 = addResult("1D", "scalarOffHeap_dotF32", measure(() -> {
            BLACKHOLE.consume(IntrinsicFloat8.scalarDotF32(fa, fb, N));
        }), 8.0 * N, 2.0 * N, "GFLOP/s", -1.0);
        addResult("1D", "IntrinsicFloat8.dotF32", measure(() -> {
            BLACKHOLE.consume(IntrinsicFloat8.dotF32(fa, fb, N));
        }), 8.0 * N, 2.0 * N, "GFLOP/s", sDotF32);

        double sSumF32 = addResult("1D", "scalarOffHeap_sumF32", measure(() -> {
            BLACKHOLE.consume(IntrinsicFloat8.scalarSum(fa, N));
        }), 4.0 * N, 1.0 * N, "GFLOP/s", -1.0);
        addResult("1D", "IntrinsicFloat8.sum", measure(() -> {
            BLACKHOLE.consume(IntrinsicFloat8.sum(fa, N));
        }), 4.0 * N, 1.0 * N, "GFLOP/s", sSumF32);

        double sFmaF64 = addResult("1D", "scalarOffHeap_fmaF64", measure(() -> {
            IntrinsicDouble4.scalarFma(da, db, dc, dout, N);
            BLACKHOLE.consume(Unsafe.getDouble(null, dout + (long) (N - 1) * Double.BYTES));
        }), 32.0 * N, 2.0 * N, "GFLOP/s", -1.0);
        addResult("1D", "IntrinsicDouble4.fmaLoop", measure(() -> {
            IntrinsicDouble4.fmaLoop(da, db, dc, dout, N);
            BLACKHOLE.consume(Unsafe.getDouble(null, dout + (long) (N - 1) * Double.BYTES));
        }), 32.0 * N, 2.0 * N, "GFLOP/s", sFmaF64);

        double sDotF64 = addResult("1D", "scalarOffHeap_dotF64", measure(() -> {
            BLACKHOLE.consume(IntrinsicDouble4.scalarDot(da, db, N));
        }), 16.0 * N, 2.0 * N, "GFLOP/s", -1.0);
        addResult("1D", "IntrinsicDouble4.dot", measure(() -> {
            BLACKHOLE.consume(IntrinsicDouble4.dot(da, db, N));
        }), 16.0 * N, 2.0 * N, "GFLOP/s", sDotF64);

        double sDotI8 = addResult("1D", "scalarOffHeap_dotI8I8", measure(() -> {
            BLACKHOLE.consume(IntrinsicInt8.scalarDotI8I8(ba, bb, N));
        }), 2.0 * N, 2.0 * N, "GOPS", -1.0);
        addResult("1D", "IntrinsicInt8.dotI8I8", measure(() -> {
            BLACKHOLE.consume(IntrinsicInt8.dotI8I8(ba, bb, N));
        }), 2.0 * N, 2.0 * N, "GOPS", sDotI8);

        double sDotU8I8 = addResult("1D", "scalarOffHeap_dotU8I8", measure(() -> {
            BLACKHOLE.consume(IntrinsicInt8.scalarDotU8I8(ba, bb, N));
        }), 2.0 * N, 2.0 * N, "GOPS", -1.0);
        addResult("1D", "IntrinsicInt8.dotU8I8", measure(() -> {
            BLACKHOLE.consume(IntrinsicInt8.dotU8I8(ba, bb, N));
        }), 2.0 * N, 2.0 * N, "GOPS", sDotU8I8);

        double sDotI16 = addResult("1D", "scalarOffHeap_dotI16I16", measure(() -> {
            BLACKHOLE.consume(IntrinsicInt16.scalarDotI16I16(sa, sb, N));
        }), 4.0 * N, 2.0 * N, "GOPS", -1.0);
        addResult("1D", "IntrinsicInt16.dotI16I16", measure(() -> {
            BLACKHOLE.consume(IntrinsicInt16.dotI16I16(sa, sb, N));
        }), 4.0 * N, 2.0 * N, "GOPS", sDotI16);

        double sSumI64 = addResult("1D", "scalarOffHeap_sumI64", measure(() -> {
            BLACKHOLE.consume(IntrinsicLong4.scalarSumI64(la, N));
        }), 8.0 * N, 1.0 * N, "GOPS", -1.0);
        addResult("1D", "IntrinsicLong4.sumI64", measure(() -> {
            BLACKHOLE.consume(IntrinsicLong4.sumI64(la, N));
        }), 8.0 * N, 1.0 * N, "GOPS", sSumI64);

        verify("dotF32", Math.abs(IntrinsicFloat8.dotF32(fa, fb, N) - IntrinsicFloat8.scalarDotF32(fa, fb, N)) < 1.0f);
        verify("dotI8I8", IntrinsicInt8.dotI8I8(ba, bb, N) == IntrinsicInt8.scalarDotI8I8(ba, bb, N));
        verify("dotU8I8", IntrinsicInt8.dotU8I8(ba, bb, N) == IntrinsicInt8.scalarDotU8I8(ba, bb, N));
        verify("dotI16I16", IntrinsicInt16.dotI16I16(sa, sb, N) == IntrinsicInt16.scalarDotI16I16(sa, sb, N));
        verify("sumI64", IntrinsicLong4.sumI64(la, N) == IntrinsicLong4.scalarSumI64(la, N));
    }

    private static void runScansAndEma(Arena arena) throws Throwable {
        section("Parallel Prefix Scan & EMA (n=16384, Hillis-Steele)");
        long in = allocFloats(arena, N, 21L);
        long out = alloc(arena, (long) N * Float.BYTES, 22L);
        float alpha = 0.05f;
        float initState = 0.0f;

        double sPrefix = addResult("Scan/EMA", "scalarOffHeap_prefixSumF32", measure(() -> {
            IntrinsicFloat8.scalarPrefixSumF32(in, out, N);
            BLACKHOLE.consume(Unsafe.getFloat(null, out + (long) (N - 1) * Float.BYTES));
        }), 8.0 * N, 2.0 * N, "GFLOP/s", -1.0);
        addResult("Scan/EMA", "IntrinsicFloat8.prefixSumF32", measure(() -> {
            IntrinsicFloat8.prefixSumF32(in, out, N);
            BLACKHOLE.consume(Unsafe.getFloat(null, out + (long) (N - 1) * Float.BYTES));
        }), 8.0 * N, 2.0 * N, "GFLOP/s", sPrefix);

        double sEma = addResult("Scan/EMA", "scalarOffHeap_emaF32", measure(() -> {
            IntrinsicFloat8.scalarEmaF32(in, out, N, alpha, initState);
            BLACKHOLE.consume(Unsafe.getFloat(null, out + (long) (N - 1) * Float.BYTES));
        }), 8.0 * N, 2.0 * N, "GFLOP/s", -1.0);
        addResult("Scan/EMA", "IntrinsicFloat8.emaF32", measure(() -> {
            IntrinsicFloat8.emaF32(in, out, N, alpha, initState);
            BLACKHOLE.consume(Unsafe.getFloat(null, out + (long) (N - 1) * Float.BYTES));
        }), 8.0 * N, 2.0 * N, "GFLOP/s", sEma);

        IntrinsicFloat8.prefixSumF32(in, out, N);
        long ref = alloc(arena, (long) N * Float.BYTES, 23L);
        IntrinsicFloat8.scalarPrefixSumF32(in, ref, N);
        check(Math.abs(Unsafe.getFloat(null, out + (long) (N - 1) * Float.BYTES)
                - Unsafe.getFloat(null, ref + (long) (N - 1) * Float.BYTES)) < 0.5f, "prefixSumF32 correctness");
    }

    private static void reportHyperLaneOptional(String label) {
        HyperLane.Report rep = LlvmToBytecodeCompiler.lastHyperLaneReport();
        System.out.println("  [" + label + "] vectorized=" + rep.vectorized()
                + " pattern=" + rep.pattern() + " lanes=" + rep.lanes()
                + " note=" + rep.reason());
    }

    private static void reportHyperLane(String label, MethodHandle mh) {
        HyperLane.Report rep = LlvmToBytecodeCompiler.lastHyperLaneReport();
        check(rep.vectorized(), label + " did not auto-vectorize: " + rep);
        System.out.println("  [" + label + "] pattern=" + rep.pattern() + " lanes=" + rep.lanes()
                + " breakEvenN=" + rep.breakEvenN() + " note=" + rep.reason());
    }

    private static String getvPolyIr() {
        return """
                define void @hl_poly_f32(ptr %a, ptr %b, ptr %c, float %alpha, float %beta, ptr %out, i32 %n) {
                entry:
                  %cmp = icmp sgt i32 %n, 0
                  br i1 %cmp, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds float, ptr %a, i64 %idx
                  %pb = getelementptr inbounds float, ptr %b, i64 %idx
                  %pc = getelementptr inbounds float, ptr %c, i64 %idx
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  %va = load float, ptr %pa, align 4
                  %vb = load float, ptr %pb, align 4
                  %vc = load float, ptr %pc, align 4
                  %m = fmul float %va, %vb
                  %s = fadd float %m, %vc
                  %s2 = fmul float %s, %alpha
                  %r = fsub float %s2, %beta
                  store float %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
    }

    private static String leakyReluIr() {
        return """
                define void @hl_leaky_relu(ptr %x, ptr %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %merge ]
                  %idx = sext i32 %i to i64
                  %px = getelementptr inbounds float, ptr %x, i64 %idx
                  %vx = load float, ptr %px, align 4
                  %gt = fcmp ogt float %vx, 0.0
                  br i1 %gt, label %then, label %else
                then:
                  br label %merge
                else:
                  %scaled = fmul float %vx, 0.01
                  br label %merge
                merge:
                  %r = phi float [ %vx, %then ], [ %scaled, %else ]
                  %po = getelementptr inbounds float, ptr %out, i64 %idx
                  store float %r, ptr %po, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
    }

    private static String aosUpdateIr() {
        return """
                define void @hl_aos_update(ptr %p, float %dt, i32 %stride, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %exit
                loop:
                  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
                  %base = mul i32 %i, %stride
                  %ivx = add i32 %base, 2
                  %iax = add i32 %base, 5
                  %ivx64 = sext i32 %ivx to i64
                  %iax64 = sext i32 %iax to i64
                  %pvx = getelementptr inbounds float, ptr %p, i64 %ivx64
                  %pax = getelementptr inbounds float, ptr %p, i64 %iax64
                  %vx = load float, ptr %pvx, align 4
                  %ax = load float, ptr %pax, align 4
                  %dv = fmul float %ax, %dt
                  %nvx = fadd float %vx, %dv
                  store float %nvx, ptr %pvx, align 4
                  %next = add i32 %i, 1
                  %cont = icmp slt i32 %next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret void
                }
                """;
    }

    private static String clangO0NormalizeIr() {
        return """
                define void @hl_raw_o0_normalize(ptr %x, ptr %out, float %norm, float %bias, i32 %n) {
                entry:
                  %x.addr = alloca ptr, align 8
                  %out.addr = alloca ptr, align 8
                  %norm.addr = alloca float, align 4
                  %bias.addr = alloca float, align 4
                  %n.addr = alloca i32, align 4
                  %i.addr = alloca i32, align 4
                  store ptr %x, ptr %x.addr, align 8
                  store ptr %out, ptr %out.addr, align 8
                  store float %norm, ptr %norm.addr, align 4
                  store float %bias, ptr %bias.addr, align 4
                  store i32 %n, ptr %n.addr, align 4
                  store i32 0, ptr %i.addr, align 4
                  br label %while.cond
                while.cond:
                  %0 = load i32, ptr %i.addr, align 4
                  %1 = load i32, ptr %n.addr, align 4
                  %cmp = icmp slt i32 %0, %1
                  br i1 %cmp, label %while.body, label %while.end
                while.body:
                  %2 = load ptr, ptr %x.addr, align 8
                  %3 = load i32, ptr %i.addr, align 4
                  %idx = sext i32 %3 to i64
                  %px = getelementptr inbounds float, ptr %2, i64 %idx
                  %vx = load float, ptr %px, align 4
                  %4 = load float, ptr %norm.addr, align 4
                  %inv = fdiv float 1.0, %4
                  %scaled = fmul float %vx, %inv
                  %5 = load float, ptr %bias.addr, align 4
                  %r = fadd float %scaled, %5
                  %6 = load ptr, ptr %out.addr, align 8
                  %po = getelementptr inbounds float, ptr %6, i64 %idx
                  store float %r, ptr %po, align 4
                  %7 = load i32, ptr %i.addr, align 4
                  %inc = add nsw i32 %7, 1
                  store i32 %inc, ptr %i.addr, align 4
                  br label %while.cond
                while.end:
                  ret void
                }
                """;
    }

    private static void runHyperLane(Arena arena) throws Throwable {
        section("HyperLane Auto-Vectorized Kernels (n=16384)");
        long a = allocFloats(arena, N, 31L);
        long b = allocFloats(arena, N, 32L);
        long c = allocFloats(arena, N, 33L);
        long x = allocFloats(arena, N, 34L);
        long out = alloc(arena, (long) N * Float.BYTES, 35L);
        long ref = alloc(arena, (long) N * Float.BYTES, 36L);
        float alpha = 1.25f;
        float beta = 0.5f;
        float dt = 0.016f;
        float norm = 7.5f;
        float bias = 0.125f;

        MethodHandle poly = LlvmToBytecodeCompiler.compileIr(getvPolyIr(), "hl_poly_f32");
        reportHyperLane("GETV affine polynomial", poly);
        double sPoly = addResult("HyperLane", "scalarOffHeap_affinePolyF32", measure(() -> {
            for (int i = 0; i < N; i++) {
                long off = (long) i * Float.BYTES;
                float v = (Unsafe.getFloat(null, a + off) * Unsafe.getFloat(null, b + off)
                        + Unsafe.getFloat(null, c + off)) * alpha - beta;
                Unsafe.putFloat(null, ref + off, v);
            }
            BLACKHOLE.consume(Unsafe.getFloat(null, ref + (long) (N - 1) * Float.BYTES));
        }), 16.0 * N, 4.0 * N, "GFLOP/s", -1.0);
        addResult("HyperLane", "HyperLane.getvExpr(affinePoly)", measure(() -> {
            poly.invokeExact(a, b, c, alpha, beta, out, N);
            BLACKHOLE.consume(Unsafe.getFloat(null, out + (long) (N - 1) * Float.BYTES));
        }), 16.0 * N, 4.0 * N, "GFLOP/s", sPoly);
        poly.invokeExact(a, b, c, alpha, beta, out, N);
        check(Math.abs(Unsafe.getFloat(null, out + (long) (N - 1) * Float.BYTES)
                - Unsafe.getFloat(null, ref + (long) (N - 1) * Float.BYTES)) < 1e-3f, "GETV poly correctness");

        MethodHandle leaky = LlvmToBytecodeCompiler.compileIr(leakyReluIr(), "hl_leaky_relu");
        reportHyperLane("Predicated diamond Leaky ReLU", leaky);
        double sLeaky = addResult("HyperLane", "scalarOffHeap_leakyReLUF32", measure(() -> {
            for (int i = 0; i < N; i++) {
                long off = (long) i * Float.BYTES;
                float v = Unsafe.getFloat(null, x + off);
                Unsafe.putFloat(null, ref + off, v > 0.0f ? v : 0.01f * v);
            }
            BLACKHOLE.consume(Unsafe.getFloat(null, ref + (long) (N - 1) * Float.BYTES));
        }), 8.0 * N, 3.0 * N, "GFLOP/s", -1.0);
        addResult("HyperLane", "HyperLane.getvExpr(leakyReLU)", measure(() -> {
            leaky.invokeExact(x, out, N);
            BLACKHOLE.consume(Unsafe.getFloat(null, out + (long) (N - 1) * Float.BYTES));
        }), 8.0 * N, 3.0 * N, "GFLOP/s", sLeaky);
        leaky.invokeExact(x, out, N);
        check(Math.abs(Unsafe.getFloat(null, out + (long) (N - 1) * Float.BYTES)
                - Unsafe.getFloat(null, ref + (long) (N - 1) * Float.BYTES)) < 1e-5f, "Leaky ReLU correctness");

        MethodHandle aos = LlvmToBytecodeCompiler.compileIr(aosUpdateIr(), "hl_aos_update");
        reportHyperLane("Strided AoS / unit-stride specializer", aos);
        long aos6 = alloc(arena, (long) N * 6 * Float.BYTES, 37L);
        long aos1 = alloc(arena, (long) N * Float.BYTES, 38L);
        Random rng = new Random(39L);
        for (int i = 0; i < N * 6; i++) {
            Unsafe.putFloat(null, aos6 + (long) i * Float.BYTES, rng.nextFloat() * 2.0f - 1.0f);
        }
        for (int i = 0; i < N; i++) {
            Unsafe.putFloat(null, aos1 + (long) i * Float.BYTES, rng.nextFloat() * 2.0f - 1.0f);
        }
        double sAos6 = addResult("HyperLane", "scalarOffHeap_aosStride6", measure(() -> {
            for (int i = 0; i < N; i++) {
                long pvx = aos6 + (long) (i * 6 + 2) * Float.BYTES;
                float vx = Unsafe.getFloat(null, pvx);
                float ax = Unsafe.getFloat(null, aos6 + (long) (i * 6 + 5) * Float.BYTES);
                Unsafe.putFloat(null, pvx, vx + ax * dt);
            }
            BLACKHOLE.consume(Unsafe.getFloat(null, aos6 + (long) ((N - 1) * 6 + 2) * Float.BYTES));
        }), 24.0 * N, 2.0 * N, "GFLOP/s", -1.0);
        addResult("HyperLane", "HyperLane.getvExpr(aosStride6)", measure(() -> {
            aos.invokeExact(aos6, dt, 6, N);
            BLACKHOLE.consume(Unsafe.getFloat(null, aos6 + (long) ((N - 1) * 6 + 2) * Float.BYTES));
        }), 24.0 * N, 2.0 * N, "GFLOP/s", sAos6);

        double sAos1 = addResult("HyperLane", "scalarOffHeap_aosStride1", measure(() -> {
            for (int i = 0; i < N; i++) {
                long pvx = aos1 + (long) (i + 2) * Float.BYTES;
                float vx = Unsafe.getFloat(null, pvx);
                float ax = Unsafe.getFloat(null, aos1 + (long) (i + 5) * Float.BYTES);
                Unsafe.putFloat(null, pvx, vx + ax * dt);
            }
            BLACKHOLE.consume(Unsafe.getFloat(null, aos1 + (long) (N + 1) * Float.BYTES));
        }), 8.0 * N, 2.0 * N, "GFLOP/s", -1.0);
        addResult("HyperLane", "HyperLane.getvExpr(unitStride)", measure(() -> {
            aos.invokeExact(aos1, dt, 1, N);
            BLACKHOLE.consume(Unsafe.getFloat(null, aos1 + (long) (N + 1) * Float.BYTES));
        }), 8.0 * N, 2.0 * N, "GFLOP/s", sAos1);

        MethodHandle o0 = LlvmToBytecodeCompiler.compileIr(clangO0NormalizeIr(), "hl_raw_o0_normalize");
        reportHyperLane("clang -O0 alloca/while/LICM", o0);
        double sNorm = addResult("HyperLane", "scalarOffHeap_rawNormalizeO0", measure(() -> {
            float inv = 1.0f / norm;
            for (int i = 0; i < N; i++) {
                long off = (long) i * Float.BYTES;
                Unsafe.putFloat(null, ref + off, Unsafe.getFloat(null, x + off) * inv + bias);
            }
            BLACKHOLE.consume(Unsafe.getFloat(null, ref + (long) (N - 1) * Float.BYTES));
        }), 8.0 * N, 2.0 * N, "GFLOP/s", -1.0);
        addResult("HyperLane", "HyperLane.getvExpr(O0+LICM div)", measure(() -> {
            o0.invokeExact(x, out, norm, bias, N);
            BLACKHOLE.consume(Unsafe.getFloat(null, out + (long) (N - 1) * Float.BYTES));
        }), 8.0 * N, 2.0 * N, "GFLOP/s", sNorm);
        o0.invokeExact(x, out, norm, bias, N);
        float expectedNorm = Unsafe.getFloat(null, x + (long) (N - 1) * Float.BYTES) * (1.0f / norm) + bias;
        check(Math.abs(Unsafe.getFloat(null, out + (long) (N - 1) * Float.BYTES) - expectedNorm) < 1e-4f,
                "raw O0 normalize correctness");
    }

    private static String mat4Vec4Ir() {
        StringBuilder sb = new StringBuilder();
        sb.append("define void @slp_mat4_vec4(ptr noalias %m, ptr noalias %v, ptr noalias %out) {\nentry:\n");
        for (int i = 0; i < 4; i++) {
            sb.append("  %pv").append(i).append(" = getelementptr inbounds float, ptr %v, i64 ").append(i).append("\n");
            sb.append("  %vv").append(i).append(" = load float, ptr %pv").append(i).append(", align 4\n");
        }
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 4; c++) {
                int idx = r * 4 + c;
                sb.append("  %pm").append(idx).append(" = getelementptr inbounds float, ptr %m, i64 ").append(idx).append("\n");
                sb.append("  %vm").append(idx).append(" = load float, ptr %pm").append(idx).append(", align 4\n");
                sb.append("  %p_").append(r).append("_").append(c)
                        .append(" = fmul fast float %vm").append(idx).append(", %vv").append(c).append("\n");
            }
            sb.append("  %s01_").append(r).append(" = fadd fast float %p_").append(r).append("_0, %p_").append(r).append("_1\n");
            sb.append("  %s23_").append(r).append(" = fadd fast float %p_").append(r).append("_2, %p_").append(r).append("_3\n");
            sb.append("  %y").append(r).append(" = fadd fast float %s01_").append(r).append(", %s23_").append(r).append("\n");
            sb.append("  %po").append(r).append(" = getelementptr inbounds float, ptr %out, i64 ").append(r).append("\n");
            sb.append("  store float %y").append(r).append(", ptr %po").append(r).append(", align 4\n");
        }
        sb.append("  ret void\n}\n");
        return sb.toString();
    }

    private static String rgbaBlendIr() {
        return """
                define void @slp_rgba_blend(ptr noalias %fg, ptr noalias %bg, ptr noalias %out, float %alpha, float %invAlpha) {
                entry:
                  %f0 = load float, ptr %fg, align 4
                  %fg1 = getelementptr inbounds float, ptr %fg, i64 1
                  %f1 = load float, ptr %fg1, align 4
                  %fg2 = getelementptr inbounds float, ptr %fg, i64 2
                  %f2 = load float, ptr %fg2, align 4
                  %fg3 = getelementptr inbounds float, ptr %fg, i64 3
                  %f3 = load float, ptr %fg3, align 4
                  %b0 = load float, ptr %bg, align 4
                  %bg1 = getelementptr inbounds float, ptr %bg, i64 1
                  %b1 = load float, ptr %bg1, align 4
                  %bg2 = getelementptr inbounds float, ptr %bg, i64 2
                  %b2 = load float, ptr %bg2, align 4
                  %bg3 = getelementptr inbounds float, ptr %bg, i64 3
                  %b3 = load float, ptr %bg3, align 4
                  %af0 = fmul float %alpha, %f0
                  %af1 = fmul float %alpha, %f1
                  %af2 = fmul float %alpha, %f2
                  %af3 = fmul float %alpha, %f3
                  %ob0 = fmul float %invAlpha, %b0
                  %ob1 = fmul float %invAlpha, %b1
                  %ob2 = fmul float %invAlpha, %b2
                  %ob3 = fmul float %invAlpha, %b3
                  %r0 = fadd float %af0, %ob0
                  %r1 = fadd float %af1, %ob1
                  %r2 = fadd float %af2, %ob2
                  %r3 = fadd float %af3, %ob3
                  store float %r0, ptr %out, align 4
                  %o1 = getelementptr inbounds float, ptr %out, i64 1
                  store float %r1, ptr %o1, align 4
                  %o2 = getelementptr inbounds float, ptr %out, i64 2
                  store float %r2, ptr %o2, align 4
                  %o3 = getelementptr inbounds float, ptr %out, i64 3
                  store float %r3, ptr %o3, align 4
                  ret void
                }
                """;
    }

    private static String rgbaTransform8Ir() {
        StringBuilder sb = new StringBuilder();
        sb.append("define void @slp_rgba_xform8(ptr noalias %fg, ptr noalias %bg, ptr noalias %out, float %alpha, float %invAlpha) {\nentry:\n");
        for (int i = 0; i < 8; i++) {
            sb.append("  %pf").append(i).append(" = getelementptr inbounds float, ptr %fg, i64 ").append(i).append("\n");
            sb.append("  %pb").append(i).append(" = getelementptr inbounds float, ptr %bg, i64 ").append(i).append("\n");
            sb.append("  %po").append(i).append(" = getelementptr inbounds float, ptr %out, i64 ").append(i).append("\n");
            sb.append("  %f").append(i).append(" = load float, ptr %pf").append(i).append(", align 4\n");
            sb.append("  %b").append(i).append(" = load float, ptr %pb").append(i).append(", align 4\n");
            sb.append("  %af").append(i).append(" = fmul float %alpha, %f").append(i).append("\n");
            sb.append("  %ob").append(i).append(" = fmul float %invAlpha, %b").append(i).append("\n");
            sb.append("  %bl").append(i).append(" = fadd float %af").append(i).append(", %ob").append(i).append("\n");
            sb.append("  %sc").append(i).append(" = fmul float %bl").append(i).append(", 1.125\n");
            sb.append("  %r").append(i).append(" = fadd float %sc").append(i).append(", 0.0625\n");
            sb.append("  store float %r").append(i).append(", ptr %po").append(i).append(", align 4\n");
        }
        sb.append("  ret void\n}\n");
        return sb.toString();
    }

    private static void runSlp(Arena arena) throws Throwable {
        section("Straight-Line SLP (SlpVectorizer, 10000 calls/batch)");
        long m = allocFloats(arena, 16, 41L);
        long v = allocFloats(arena, 4, 42L);
        long fg = allocFloats(arena, 8, 43L);
        long bg = allocFloats(arena, 8, 44L);
        long out = alloc(arena, 64, 45L);
        float alpha = 0.35f;
        float invAlpha = 1.0f - alpha;

        MethodHandle matvec = LlvmToBytecodeCompiler.compileIr(mat4Vec4Ir(), "slp_mat4_vec4");
        reportHyperLaneOptional("SLP 4x4 matrix-vector");
        double sMatvec = addResult("SLP", "scalarOffHeap_mat4Vec4", measure(() -> {
            for (int r = 0; r < 4; r++) {
                float sum = 0.0f;
                for (int c = 0; c < 4; c++) {
                    sum += Unsafe.getFloat(null, m + (long) (r * 4 + c) * Float.BYTES)
                            * Unsafe.getFloat(null, v + (long) c * Float.BYTES);
                }
                Unsafe.putFloat(null, out + (long) r * Float.BYTES, sum);
            }
            BLACKHOLE.consume(Unsafe.getFloat(null, out + 12L));
        }), 80.0, 16.0, "GFLOP/s", -1.0);
        addResult("SLP", "SlpVectorizer.mat4Vec4", measure(() -> {
            matvec.invokeExact(m, v, out);
            BLACKHOLE.consume(Unsafe.getFloat(null, out + 12L));
        }), 80.0, 16.0, "GFLOP/s", sMatvec);

        MethodHandle blend = LlvmToBytecodeCompiler.compileIr(rgbaBlendIr(), "slp_rgba_blend");
        reportHyperLaneOptional("SLP 4-lane RGBA blend (cost-model negative control)");
        double sBlend = addResult("SLP", "scalarOffHeap_rgbaBlend4", measure(() -> {
            for (int i = 0; i < 4; i++) {
                long off = (long) i * Float.BYTES;
                float r = alpha * Unsafe.getFloat(null, fg + off) + invAlpha * Unsafe.getFloat(null, bg + off);
                Unsafe.putFloat(null, out + off, r);
            }
            BLACKHOLE.consume(Unsafe.getFloat(null, out + 12L));
        }), 48.0, 8.0, "GFLOP/s", -1.0);
        addResult("SLP", "SlpVectorizer.rgbaBlend4", measure(() -> {
            blend.invokeExact(fg, bg, out, alpha, invAlpha);
            BLACKHOLE.consume(Unsafe.getFloat(null, out + 12L));
        }), 48.0, 8.0, "GFLOP/s", sBlend);

        MethodHandle xform8 = LlvmToBytecodeCompiler.compileIr(rgbaTransform8Ir(), "slp_rgba_xform8");
        reportHyperLane("SLP 8-lane RGBA transform", xform8);
        double sXform8 = addResult("SLP", "scalarOffHeap_rgbaXform8", measure(() -> {
            for (int i = 0; i < 8; i++) {
                long off = (long) i * Float.BYTES;
                float r = (alpha * Unsafe.getFloat(null, fg + off) + invAlpha * Unsafe.getFloat(null, bg + off)) * 1.125f + 0.0625f;
                Unsafe.putFloat(null, out + off, r);
            }
            BLACKHOLE.consume(Unsafe.getFloat(null, out + 28L));
        }), 96.0, 40.0, "GFLOP/s", -1.0);
        addResult("SLP", "SlpVectorizer.rgbaXform8", measure(() -> {
            xform8.invokeExact(fg, bg, out, alpha, invAlpha);
            BLACKHOLE.consume(Unsafe.getFloat(null, out + 28L));
        }), 96.0, 40.0, "GFLOP/s", sXform8);
    }

    private static String gemmIjkIr() {
        return "define void @hl_gemm_f32(ptr %a, i32 %lda, ptr %b, i32 %ldb, ptr %c, i32 %ldc, i32 %m, i32 %n, i32 %k) {\n"
                + "entry:\n  br label %i.cond\n"
                + "i.cond:\n"
                + "  %i = phi i32 [ 0, %entry ], [ %i.next, %i.latch ]\n"
                + "  %ic = icmp slt i32 %i, %m\n"
                + "  br i1 %ic, label %j.cond, label %exit\n"
                + "j.cond:\n"
                + "  %j = phi i32 [ 0, %i.cond ], [ %j.next, %j.latch ]\n"
                + "  %jc = icmp slt i32 %j, %n\n"
                + "  br i1 %jc, label %j.pre, label %i.latch\n"
                + "j.pre:\n"
                + "  br label %k.cond\n"
                + "k.cond:\n"
                + "  %kk = phi i32 [ 0, %j.pre ], [ %kk.next, %k.body ]\n"
                + "  %acc = phi float [ 0.0, %j.pre ], [ %acc.next, %k.body ]\n"
                + "  %kc = icmp slt i32 %kk, %k\n"
                + "  br i1 %kc, label %k.body, label %j.latch\n"
                + "k.body:\n"
                + "  %ar = mul i32 %i, %lda\n  %ai = add i32 %ar, %kk\n  %ai64 = sext i32 %ai to i64\n"
                + "  %pa = getelementptr inbounds float, ptr %a, i64 %ai64\n  %va = load float, ptr %pa, align 4\n"
                + "  %br_ = mul i32 %kk, %ldb\n  %bi = add i32 %br_, %j\n  %bi64 = sext i32 %bi to i64\n"
                + "  %pb = getelementptr inbounds float, ptr %b, i64 %bi64\n  %vb = load float, ptr %pb, align 4\n"
                + "  %prod = fmul float %va, %vb\n  %acc.next = fadd fast float %acc, %prod\n"
                + "  %kk.next = add i32 %kk, 1\n  br label %k.cond\n"
                + "j.latch:\n"
                + "  %cr = mul i32 %i, %ldc\n  %ci = add i32 %cr, %j\n  %ci64 = sext i32 %ci to i64\n"
                + "  %pc = getelementptr inbounds float, ptr %c, i64 %ci64\n  store float %acc, ptr %pc, align 4\n"
                + "  %j.next = add i32 %j, 1\n  br label %j.cond\n"
                + "i.latch:\n  %i.next = add i32 %i, 1\n  br label %i.cond\n"
                + "exit:\n  ret void\n}\n";
    }

    private static String stencil3x3Ir() {
        double[] weights = {
                0.0625, 0.125, 0.0625,
                0.125, 0.25, 0.125,
                0.0625, 0.125, 0.0625
        };
        StringBuilder sb = new StringBuilder();
        sb.append("define void @hl_blur3x3_f32(ptr %in, ptr %out, i32 %stride, i32 %height, i32 %width) {\n");
        sb.append("entry:\n  br label %y.cond\n");
        sb.append("y.cond:\n  %y = phi i32 [ 1, %entry ], [ %y.next, %y.latch ]\n");
        sb.append("  %yc = icmp slt i32 %y, %height\n  br i1 %yc, label %x.cond, label %exit\n");
        sb.append("x.cond:\n  %x = phi i32 [ 1, %y.cond ], [ %x.next, %x.body ]\n");
        sb.append("  %xc = icmp slt i32 %x, %width\n  br i1 %xc, label %x.body, label %y.latch\n");
        sb.append("x.body:\n");
        int t = 0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                String yExpr = dy == 0 ? "%y" : (dy < 0 ? "%ym1" : "%yp1");
                String xExpr = dx == 0 ? "%x" : (dx < 0 ? "%xm1" : "%xp1");
                if (t == 0) {
                    sb.append("  %ym1 = sub i32 %y, 1\n  %yp1 = add i32 %y, 1\n");
                    sb.append("  %xm1 = sub i32 %x, 1\n  %xp1 = add i32 %x, 1\n");
                }
                sb.append("  %r").append(t).append(" = mul i32 ").append(yExpr).append(", %stride\n");
                sb.append("  %i").append(t).append(" = add i32 %r").append(t).append(", ").append(xExpr).append("\n");
                sb.append("  %i64_").append(t).append(" = sext i32 %i").append(t).append(" to i64\n");
                sb.append("  %p").append(t).append(" = getelementptr inbounds float, ptr %in, i64 %i64_").append(t).append("\n");
                sb.append("  %v").append(t).append(" = load float, ptr %p").append(t).append(", align 4\n");
                sb.append("  %m").append(t).append(" = fmul float %v").append(t).append(", ").append(weights[t]).append("\n");
                t++;
            }
        }
        sb.append("  %s1 = fadd fast float %m0, %m1\n");
        for (int k = 2; k < 9; k++) {
            sb.append("  %s").append(k).append(" = fadd fast float %s").append(k - 1).append(", %m").append(k).append("\n");
        }
        sb.append("  %or = mul i32 %y, %stride\n  %oi = add i32 %or, %x\n");
        sb.append("  %oi64 = sext i32 %oi to i64\n  %po = getelementptr inbounds float, ptr %out, i64 %oi64\n");
        sb.append("  store float %s8, ptr %po, align 4\n");
        sb.append("  %x.next = add i32 %x, 1\n  br label %x.cond\n");
        sb.append("y.latch:\n  %y.next = add i32 %y, 1\n  br label %y.cond\n");
        sb.append("exit:\n  ret void\n}\n");
        return sb.toString();
    }

    private static void runLoopNests(Arena arena) throws Throwable {
        section("2D Loop Nests (128x128x128 GEMM, 256x256 3x3 blur)");
        MethodHandle gemm = LlvmToBytecodeCompiler.compileIr(gemmIjkIr(), "hl_gemm_f32");
        reportHyperLane("Cache-tiled F32 GEMM", gemm);
        long a = allocFloats(arena, GEMM_N * GEMM_N, 51L);
        long b = allocFloats(arena, GEMM_N * GEMM_N, 52L);
        long c = allocFloats(arena, GEMM_N * GEMM_N, 53L);
        long cref = alloc(arena, (long) GEMM_N * GEMM_N * Float.BYTES, 54L);

        double gemmFlops = 2.0 * GEMM_N * GEMM_N * GEMM_N;
        double gemmBytes = 3.0 * GEMM_N * GEMM_N * Float.BYTES + 2.0 * GEMM_N * GEMM_N * GEMM_N * Float.BYTES;
        double sGemm = addResult("2D Nests", "scalarOffHeap_gemm128", measure(() -> {
            Unsafe.setMemory(null, cref, (long) GEMM_N * GEMM_N * Float.BYTES, (byte) 0);
            for (int i = 0; i < GEMM_N; i++) {
                for (int k = 0; k < GEMM_N; k++) {
                    float av = Unsafe.getFloat(null, a + (long) (i * GEMM_N + k) * Float.BYTES);
                    int rowK = k * GEMM_N;
                    int rowI = i * GEMM_N;
                    for (int j = 0; j < GEMM_N; j++) {
                        long co = (long) (rowI + j) * Float.BYTES;
                        Unsafe.putFloat(null, cref + co, Unsafe.getFloat(null, cref + co)
                                + av * Unsafe.getFloat(null, b + (long) (rowK + j) * Float.BYTES));
                    }
                }
            }
            BLACKHOLE.consume(Unsafe.getFloat(null, cref + (long) (GEMM_N * GEMM_N - 1) * Float.BYTES));
        }), gemmBytes, gemmFlops, "GFLOP/s", -1.0);
        addResult("2D Nests", "LoopNestVectorizer.gemm128", measure(() -> {
            Unsafe.setMemory(null, c, (long) GEMM_N * GEMM_N * Float.BYTES, (byte) 0);
            gemm.invokeExact(a, GEMM_N, b, GEMM_N, c, GEMM_N, GEMM_N, GEMM_N, GEMM_N);
            BLACKHOLE.consume(Unsafe.getFloat(null, c + (long) (GEMM_N * GEMM_N - 1) * Float.BYTES));
        }), gemmBytes, gemmFlops, "GFLOP/s", sGemm);
        gemm.invokeExact(a, GEMM_N, b, GEMM_N, c, GEMM_N, GEMM_N, GEMM_N, GEMM_N);
        float maxDiff = 0.0f;
        for (int i = 0; i < GEMM_N * GEMM_N; i++) {
            float d = Math.abs(Unsafe.getFloat(null, c + (long) i * Float.BYTES)
                    - Unsafe.getFloat(null, cref + (long) i * Float.BYTES));
            if (d > maxDiff) maxDiff = d;
        }
        verify("gemm128 max abs diff < 1e-3", maxDiff < 1e-3f);
        System.out.println("  [verify] gemm maxDiff=" + maxDiff);

        MethodHandle blur = LlvmToBytecodeCompiler.compileIr(stencil3x3Ir(), "hl_blur3x3_f32");
        reportHyperLane("3x3 spatial blur stencil", blur);
        long in = allocFloats(arena, BLUR_N * BLUR_N, 55L);
        long blurred = alloc(arena, (long) BLUR_N * BLUR_N * Float.BYTES, 56L);
        long bRef = alloc(arena, (long) BLUR_N * BLUR_N * Float.BYTES, 57L);
        double[] w = {
                0.0625, 0.125, 0.0625,
                0.125, 0.25, 0.125,
                0.0625, 0.125, 0.0625
        };
        double blurFlops = 9.0 * (BLUR_N - 2) * (BLUR_N - 2) * 2.0;
        double blurBytes = 9.0 * (BLUR_N - 2) * (BLUR_N - 2) * Float.BYTES + 2.0 * BLUR_N * BLUR_N * Float.BYTES;
        double sBlur = addResult("2D Nests", "scalarOffHeap_blur256", measure(() -> {
            for (int y = 1; y < BLUR_N - 1; y++) {
                for (int x = 1; x < BLUR_N - 1; x++) {
                    float acc = 0.0f;
                    int t = 0;
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            acc += Unsafe.getFloat(null, in + (long) ((y + dy) * BLUR_N + (x + dx)) * Float.BYTES)
                                    * (float) w[t++];
                        }
                    }
                    Unsafe.putFloat(null, bRef + (long) (y * BLUR_N + x) * Float.BYTES, acc);
                }
            }
            BLACKHOLE.consume(Unsafe.getFloat(null, bRef + (long) ((BLUR_N - 2) * BLUR_N + BLUR_N - 2) * Float.BYTES));
        }), blurBytes, blurFlops, "GFLOP/s", -1.0);
        addResult("2D Nests", "LoopNestVectorizer.blur256", measure(() -> {
            blur.invokeExact(in, blurred, BLUR_N, BLUR_N, BLUR_N);
            BLACKHOLE.consume(Unsafe.getFloat(null, blurred + (long) ((BLUR_N - 2) * BLUR_N + BLUR_N - 2) * Float.BYTES));
        }), blurBytes, blurFlops, "GFLOP/s", sBlur);
        blur.invokeExact(in, blurred, BLUR_N, BLUR_N, BLUR_N);
        float blurGot = Unsafe.getFloat(null, blurred + (long) ((BLUR_N - 2) * BLUR_N + BLUR_N - 2) * Float.BYTES);
        float blurExp = Unsafe.getFloat(null, bRef + (long) ((BLUR_N - 2) * BLUR_N + BLUR_N - 2) * Float.BYTES);
        verify("blur256 last elem", Math.abs(blurGot - blurExp) < 1e-3f);
    }

    private static void runAdaptiveDispatch(Arena arena) throws Throwable {
        section("AdaptiveDispatch (Wald SPRT, tiny n=4 vs large n=16384)");
        long a = allocFloats(arena, N, 61L);
        long b = allocFloats(arena, N, 62L);
        String key = "bench:intrinsicFloat8.dotF32";
        AdaptiveDispatch.resetCacheForTest();

        ProfitabilityModel.VectorKernelSpec spec = new ProfitabilityModel.VectorKernelSpec(
                ProfitabilityModel.ElementClass.F32,
                ProfitabilityModel.OpClass.REDUCTION_ADD_DOT,
                8, 4, 2, 8, 2, 0, false, true, N);
        int breakEvenN = ProfitabilityModel.evaluateVectorKernel(spec).breakEvenN();
        MethodType type = MethodType.methodType(float.class, long.class, long.class, int.class);
        MethodHandle scalar = MethodHandles.lookup().findStatic(
                IntrinsicFloat8.class, "scalarDotF32", type);
        MethodHandle vector = MethodHandles.lookup().findStatic(
                IntrinsicFloat8.class, "dotF32", type);
        MethodHandle adaptive = AdaptiveDispatch.createAdaptiveHandle(key, type, scalar, vector, 2, breakEvenN);

        for (int i = 0; i < 10_000; i++) {
            BLACKHOLE.consume((float) adaptive.invokeExact(a, b, 4));
            BLACKHOLE.consume((float) adaptive.invokeExact(a, b, 128));
            BLACKHOLE.consume((float) adaptive.invokeExact(a, b, N));
        }
        AdaptiveDispatch.Policy p = AdaptiveDispatch.policyFor(key);
        check(p != null && p.settled(), "AdaptiveDispatch did not settle");
        System.out.println("  Policy: settled=" + p.settled() + " cutoff=" + p.learnedCutoff()
                + " tiny=" + p.tinyWinner() + " medium=" + p.mediumWinner() + " large=" + p.largeWinner()
                + " (analytical breakEvenN=" + breakEvenN + ")");

        double tinyScalar = addResult("Adaptive", "scalarOffHeap_dotF32(n=4)", measure(() -> {
            BLACKHOLE.consume(IntrinsicFloat8.scalarDotF32(a, b, 4));
        }), 32.0, 8.0, "GFLOP/s", -1.0);
        addResult("Adaptive", "AdaptiveDispatch.dotF32(n=4)", measure(() -> {
            BLACKHOLE.consume((float) adaptive.invokeExact(a, b, 4));
        }), 32.0, 8.0, "GFLOP/s", tinyScalar);
        addResult("Adaptive", "IntrinsicFloat8.dotF32(n=4)", measure(() -> {
            BLACKHOLE.consume(IntrinsicFloat8.dotF32(a, b, 4));
        }), 32.0, 8.0, "GFLOP/s", tinyScalar);

        double largeVector = addResult("Adaptive", "IntrinsicFloat8.dotF32(n=16384)", measure(() -> {
            BLACKHOLE.consume(IntrinsicFloat8.dotF32(a, b, N));
        }), 8.0 * N, 2.0 * N, "GFLOP/s", -1.0);
        addResult("Adaptive", "AdaptiveDispatch.dotF32(n=16384)", measure(() -> {
            BLACKHOLE.consume((float) adaptive.invokeExact(a, b, N));
        }), 8.0 * N, 2.0 * N, "GFLOP/s", largeVector);
        addResult("Adaptive", "scalarOffHeap_dotF32(n=16384)", measure(() -> {
            BLACKHOLE.consume(IntrinsicFloat8.scalarDotF32(a, b, N));
        }), 8.0 * N, 2.0 * N, "GFLOP/s", largeVector);
    }
}

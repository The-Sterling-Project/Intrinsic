package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.eval.AdaptiveDispatch;
import intrinsic.internal.misc.Unsafe;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HyperLanePrefixScanTest {
    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void vectorizesPrefixSumI32() throws Throwable {
        String ir = """
                define void @prefix_i32(ptr %in, ptr %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i32 [ 0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pin = getelementptr inbounds i32, ptr %in, i64 %idx
                  %vin = load i32, ptr %pin, align 4
                  %acc.next = add i32 %acc, %vin
                  %pout = getelementptr inbounds i32, ptr %out, i64 %idx
                  store i32 %acc.next, ptr %pout, align 4
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "prefix_i32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("prefixSumI32", report.pattern());

        Random rng = new Random(201L);
        for (int n : new int[]{3, 128, 8192}) {
            int[] in = new int[n];
            for (int i = 0; i < n; i++) in[i] = rng.nextInt(200001) - 100000;
            int[] ref = prefixSumI32Ref(in);
            long inAddr = allocInts(in);
            long outAddr = Unsafe.allocateMemory((long) n * Integer.BYTES);
            try {
                fn.invokeExact(inAddr, outAddr, n);
                assertArrayEquals(ref, readInts(outAddr, n), "prefixSumI32 n=" + n);
            } finally {
                Unsafe.freeMemory(inAddr);
                Unsafe.freeMemory(outAddr);
            }
        }
    }

    @Test
    void vectorizesPrefixSumI64() throws Throwable {
        String ir = """
                define void @prefix_i64(ptr %in, ptr %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i64 [ 0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pin = getelementptr inbounds i64, ptr %in, i64 %idx
                  %vin = load i64, ptr %pin, align 8
                  %acc.next = add i64 %acc, %vin
                  %pout = getelementptr inbounds i64, ptr %out, i64 %idx
                  store i64 %acc.next, ptr %pout, align 8
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "prefix_i64");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("prefixSumI64", report.pattern());

        Random rng = new Random(202L);
        for (int n : new int[]{3, 128, 8192}) {
            long[] in = new long[n];
            for (int i = 0; i < n; i++) in[i] = rng.nextLong() / 4;
            long[] ref = prefixSumI64Ref(in);
            long inAddr = allocLongs(in);
            long outAddr = Unsafe.allocateMemory((long) n * Long.BYTES);
            try {
                fn.invokeExact(inAddr, outAddr, n);
                assertArrayEquals(ref, readLongs(outAddr, n), "prefixSumI64 n=" + n);
            } finally {
                Unsafe.freeMemory(inAddr);
                Unsafe.freeMemory(outAddr);
            }
        }
    }

    @Test
    void vectorizesPrefixSumF32() throws Throwable {
        String ir = """
                define void @prefix_f32(ptr %in, ptr %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi float [ 0.000000e+00, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pin = getelementptr inbounds float, ptr %in, i64 %idx
                  %vin = load float, ptr %pin, align 4
                  %acc.next = fadd reassoc float %acc, %vin
                  %pout = getelementptr inbounds float, ptr %out, i64 %idx
                  store float %acc.next, ptr %pout, align 4
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "prefix_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("prefixSumF32", report.pattern());

        Random rng = new Random(203L);
        for (int n : new int[]{3, 128, 8192}) {
            float[] in = new float[n];
            for (int i = 0; i < n; i++) in[i] = (rng.nextInt(2001) - 1000) / 10.0f;
            float[] ref = prefixSumF32Ref(in);
            long inAddr = allocFloats(in);
            long outAddr = Unsafe.allocateMemory((long) n * Float.BYTES);
            try {
                fn.invokeExact(inAddr, outAddr, n);
                assertFloatArraysEqual(ref, readFloats(outAddr, n), "prefixSumF32 n=" + n);
            } finally {
                Unsafe.freeMemory(inAddr);
                Unsafe.freeMemory(outAddr);
            }
        }
    }

    @Test
    void vectorizesPrefixSumF64() throws Throwable {
        String ir = """
                define void @prefix_f64(ptr %in, ptr %out, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi double [ 0.000000e+00, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pin = getelementptr inbounds double, ptr %in, i64 %idx
                  %vin = load double, ptr %pin, align 8
                  %acc.next = fadd reassoc double %acc, %vin
                  %pout = getelementptr inbounds double, ptr %out, i64 %idx
                  store double %acc.next, ptr %pout, align 8
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "prefix_f64");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("prefixSumF64", report.pattern());

        Random rng = new Random(204L);
        for (int n : new int[]{3, 128, 8192}) {
            double[] in = new double[n];
            for (int i = 0; i < n; i++) in[i] = (rng.nextInt(2001) - 1000) / 10.0d;
            double[] ref = prefixSumF64Ref(in);
            long inAddr = allocDoubles(in);
            long outAddr = Unsafe.allocateMemory((long) n * Double.BYTES);
            try {
                fn.invokeExact(inAddr, outAddr, n);
                assertArrayEquals(ref, readDoubles(outAddr, n), "prefixSumF64 n=" + n);
            } finally {
                Unsafe.freeMemory(inAddr);
                Unsafe.freeMemory(outAddr);
            }
        }
    }

    @Test
    void vectorizesEmaF32() throws Throwable {
        String ir = """
                define void @ema_f32(ptr %in, ptr %out, i32 %n, float %alpha, float %init) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi float [ %init, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pin = getelementptr inbounds float, ptr %in, i64 %idx
                  %x = load float, ptr %pin, align 4
                  %oneMinus = fsub float 1.000000e+00, %alpha
                  %ax = fmul reassoc float %alpha, %x
                  %by = fmul reassoc float %oneMinus, %acc
                  %next = fadd reassoc float %ax, %by
                  %pout = getelementptr inbounds float, ptr %out, i64 %idx
                  store float %next, ptr %pout, align 4
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "ema_f32");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("emaF32", report.pattern());

        Random rng = new Random(205L);
        float alpha = 0.2f;
        float initState = 3.5f;
        for (int n : new int[]{3, 128, 8192}) {
            float[] in = new float[n];
            for (int i = 0; i < n; i++) in[i] = (rng.nextInt(2001) - 1000) / 7.0f;
            float[] ref = emaF32Ref(in, alpha, initState);
            long inAddr = allocFloats(in);
            long outAddr = Unsafe.allocateMemory((long) n * Float.BYTES);
            try {
                fn.invokeExact(inAddr, outAddr, n, alpha, initState);
                assertFloatArraysEqual(ref, readFloats(outAddr, n), "emaF32 n=" + n);
            } finally {
                Unsafe.freeMemory(inAddr);
                Unsafe.freeMemory(outAddr);
            }
        }
    }

    @Test
    void vectorizesEmaF64() throws Throwable {
        String ir = """
                define void @ema_f64(ptr %in, ptr %out, i32 %n, double %alpha, double %init) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %done
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi double [ %init, %entry ], [ %next, %loop ]
                  %idx = sext i32 %i to i64
                  %pin = getelementptr inbounds double, ptr %in, i64 %idx
                  %x = load double, ptr %pin, align 8
                  %oneMinus = fsub double 1.000000e+00, %alpha
                  %ax = fmul reassoc double %alpha, %x
                  %by = fmul reassoc double %oneMinus, %acc
                  %next = fadd reassoc double %ax, %by
                  %pout = getelementptr inbounds double, ptr %out, i64 %idx
                  store double %next, ptr %pout, align 8
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %done
                done:
                  ret void
                }
                """;
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "ema_f64");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("emaF64", report.pattern());

        Random rng = new Random(206L);
        double alpha = 0.15d;
        double initState = -2.25d;
        for (int n : new int[]{3, 128, 8192}) {
            double[] in = new double[n];
            for (int i = 0; i < n; i++) in[i] = (rng.nextInt(2001) - 1000) / 7.0d;
            double[] ref = emaF64Ref(in, alpha, initState);
            long inAddr = allocDoubles(in);
            long outAddr = Unsafe.allocateMemory((long) n * Double.BYTES);
            try {
                fn.invokeExact(inAddr, outAddr, n, alpha, initState);
                assertArrayEquals(ref, readDoubles(outAddr, n), "emaF64 n=" + n);
            } finally {
                Unsafe.freeMemory(inAddr);
                Unsafe.freeMemory(outAddr);
            }
        }
    }

    private static int[] prefixSumI32Ref(int[] in) {
        int[] out = new int[in.length];
        int carry = 0;
        for (int i = 0; i < in.length; i++) {
            carry += in[i];
            out[i] = carry;
        }
        return out;
    }

    private static long[] prefixSumI64Ref(long[] in) {
        long[] out = new long[in.length];
        long carry = 0L;
        for (int i = 0; i < in.length; i++) {
            carry += in[i];
            out[i] = carry;
        }
        return out;
    }

    private static float[] prefixSumF32Ref(float[] in) {
        long inAddr = allocFloats(in);
        long outAddr = Unsafe.allocateMemory((long) in.length * Float.BYTES);
        try {
            intrinsic.vector.IntrinsicFloat8.scalarPrefixSumF32(inAddr, outAddr, in.length);
            return readFloats(outAddr, in.length);
        } finally {
            Unsafe.freeMemory(inAddr);
            Unsafe.freeMemory(outAddr);
        }
    }

    private static double[] prefixSumF64Ref(double[] in) {
        long inAddr = allocDoubles(in);
        long outAddr = Unsafe.allocateMemory((long) in.length * Double.BYTES);
        try {
            intrinsic.vector.IntrinsicDouble4.scalarPrefixSumF64(inAddr, outAddr, in.length);
            return readDoubles(outAddr, in.length);
        } finally {
            Unsafe.freeMemory(inAddr);
            Unsafe.freeMemory(outAddr);
        }
    }

    private static float[] emaF32Ref(float[] in, float alpha, float init) {
        long inAddr = allocFloats(in);
        long outAddr = Unsafe.allocateMemory((long) in.length * Float.BYTES);
        try {
            intrinsic.vector.IntrinsicFloat8.scalarEmaF32(inAddr, outAddr, in.length, alpha, init);
            return readFloats(outAddr, in.length);
        } finally {
            Unsafe.freeMemory(inAddr);
            Unsafe.freeMemory(outAddr);
        }
    }

    private static double[] emaF64Ref(double[] in, double alpha, double init) {
        long inAddr = allocDoubles(in);
        long outAddr = Unsafe.allocateMemory((long) in.length * Double.BYTES);
        try {
            intrinsic.vector.IntrinsicDouble4.scalarEmaF64(inAddr, outAddr, in.length, alpha, init);
            return readDoubles(outAddr, in.length);
        } finally {
            Unsafe.freeMemory(inAddr);
            Unsafe.freeMemory(outAddr);
        }
    }

    private static long allocInts(int[] values) {
        long addr = Unsafe.allocateMemory((long) values.length * Integer.BYTES);
        for (int i = 0; i < values.length; i++) {
            Unsafe.putIntUnaligned(null, addr + (long) i * Integer.BYTES, values[i]);
        }
        return addr;
    }

    private static long allocLongs(long[] values) {
        long addr = Unsafe.allocateMemory((long) values.length * Long.BYTES);
        for (int i = 0; i < values.length; i++) {
            Unsafe.putLongUnaligned(null, addr + (long) i * Long.BYTES, values[i]);
        }
        return addr;
    }

    private static long allocFloats(float[] values) {
        long addr = Unsafe.allocateMemory((long) values.length * Float.BYTES);
        for (int i = 0; i < values.length; i++) {
            Unsafe.putIntUnaligned(null, addr + (long) i * Float.BYTES, Float.floatToRawIntBits(values[i]));
        }
        return addr;
    }

    private static long allocDoubles(double[] values) {
        long addr = Unsafe.allocateMemory((long) values.length * Double.BYTES);
        for (int i = 0; i < values.length; i++) {
            Unsafe.putLongUnaligned(null, addr + (long) i * Double.BYTES, Double.doubleToRawLongBits(values[i]));
        }
        return addr;
    }

    private static int[] readInts(long addr, int n) {
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            out[i] = Unsafe.getIntUnaligned(null, addr + (long) i * Integer.BYTES);
        }
        return out;
    }

    private static long[] readLongs(long addr, int n) {
        long[] out = new long[n];
        for (int i = 0; i < n; i++) {
            out[i] = Unsafe.getLongUnaligned(null, addr + (long) i * Long.BYTES);
        }
        return out;
    }

    private static float[] readFloats(long addr, int n) {
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            out[i] = Float.intBitsToFloat(Unsafe.getIntUnaligned(null, addr + (long) i * Float.BYTES));
        }
        return out;
    }

    private static double[] readDoubles(long addr, int n) {
        double[] out = new double[n];
        for (int i = 0; i < n; i++) {
            out[i] = Double.longBitsToDouble(Unsafe.getLongUnaligned(null, addr + (long) i * Double.BYTES));
        }
        return out;
    }

    private static void assertFloatArraysEqual(float[] expected, float[] actual, String msg) {
        assertEquals(expected.length, actual.length, msg + " length");
        for (int i = 0; i < expected.length; i++) {
            assertEquals(Float.floatToRawIntBits(expected[i]), Float.floatToRawIntBits(actual[i]), msg + " idx=" + i);
        }
    }

    private static void assertDoubleArraysEqual(double[] expected, double[] actual, String msg) {
        assertEquals(expected.length, actual.length, msg + " length");
        for (int i = 0; i < expected.length; i++) {
            assertEquals(Double.doubleToRawLongBits(expected[i]), Double.doubleToRawLongBits(actual[i]), msg + " idx=" + i);
        }
    }
}

package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import intrinsic.vector.IntrinsicInt16;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HyperLaneInt16Test {
    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void vectorizesDotI16Variants() throws Throwable {
        verifyDot("sext", "sext", "dotI16I16");
        verifyDot("zext", "zext", "dotU16U16");
        verifyDot("zext", "sext", "dotU16I16");
    }

    @Test
    void vectorizesDotI16WithBiasBothParamOrders() throws Throwable {
        verifyDotWithBias("sext", "sext", "dotI16I16WithBias", false);
        verifyDotWithBias("sext", "sext", "dotI16I16WithBias", true);
        verifyDotWithBias("zext", "sext", "dotU16I16WithBias", false);
        verifyDotWithBias("zext", "sext", "dotU16I16WithBias", true);
    }

    @Test
    void vectorizesSumI16AndSumU16() throws Throwable {
        verifySum("sext", "sumI16");
        verifySum("zext", "sumU16");
    }

    @Test
    void vectorizesBinaryI16OpsAndAliasGuard() throws Throwable {
        verifyBinaryOp("add", "addI16Loop", false);
        verifyBinaryOp("sub", "subI16Loop", false);
        verifyBinaryOp("mul", "mulI16Loop", false);
        verifyBinaryOp("and", "andI16Loop", false);
        verifyBinaryOp("or", "orI16Loop", false);
        verifyBinaryOp("xor", "xorI16Loop", false);
        verifyBinaryOp("add", "addI16Loop", true);
    }

    private static void verifyDot(String castA, String castB, String expectedPattern) throws Throwable {
        String ir = """
                define i32 @dot_i16(ptr %%a, ptr %%b, i32 %%n) {
                entry:
                  %%has = icmp sgt i32 %%n, 0
                  br i1 %%has, label %%loop, label %%zero
                loop:
                  %%i = phi i32 [ 0, %%entry ], [ %%i.next, %%loop ]
                  %%acc = phi i32 [ 0, %%entry ], [ %%acc.next, %%loop ]
                  %%idx = sext i32 %%i to i64
                  %%pa = getelementptr inbounds i16, ptr %%a, i64 %%idx
                  %%pb = getelementptr inbounds i16, ptr %%b, i64 %%idx
                  %%va = load i16, ptr %%pa, align 2
                  %%vb = load i16, ptr %%pb, align 2
                  %%ea = %s i16 %%va to i32
                  %%eb = %s i16 %%vb to i32
                  %%p = mul i32 %%ea, %%eb
                  %%acc.next = add i32 %%acc, %%p
                  %%i.next = add i32 %%i, 1
                  %%cont = icmp slt i32 %%i.next, %%n
                  br i1 %%cont, label %%loop, label %%exit
                exit:
                  ret i32 %%acc.next
                zero:
                  ret i32 0
                }
                """.formatted(castA, castB);
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "dot_i16");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization for " + expectedPattern + ", got: " + report);
        assertEquals(expectedPattern, report.pattern());
        assertEquals(16, report.lanes());
        assertFalse(report.needsAliasCheck());

        Random rng = new Random(101L);
        for (int n : new int[]{0, 1, 7, 15, 16, 17, 33, 65}) {
            long bytes = Math.max(2L, (long) n * Short.BYTES);
            long a = Unsafe.allocateMemory(bytes);
            long b = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    putShort(a, i, (short) rng.nextInt());
                    putShort(b, i, (short) rng.nextInt());
                }
                int expected = switch (expectedPattern) {
                    case "dotI16I16" -> IntrinsicInt16.scalarDotI16I16(a, b, n);
                    case "dotU16U16" -> IntrinsicInt16.scalarDotU16U16(a, b, n);
                    case "dotU16I16" -> IntrinsicInt16.scalarDotU16I16(a, b, n);
                    default -> throw new AssertionError(expectedPattern);
                };
                int actual = (int) fn.invokeExact(a, b, n);
                assertEquals(expected, actual, expectedPattern + " n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
            }
        }
    }

    private static void verifyDotWithBias(String castA, String castB, String expectedPattern,
                                          boolean lenBeforeBias) throws Throwable {
        String sig = lenBeforeBias
                ? "define i32 @dot_i16_bias(ptr %a, ptr %b, i32 %n, i32 %bias)"
                : "define i32 @dot_i16_bias(ptr %a, ptr %b, i32 %bias, i32 %n)";
        String ir = """
                %s {
                entry:
                  %%has = icmp sgt i32 %%n, 0
                  br i1 %%has, label %%loop, label %%zero
                loop:
                  %%i = phi i32 [ 0, %%entry ], [ %%i.next, %%loop ]
                  %%acc = phi i32 [ %%bias, %%entry ], [ %%acc.next, %%loop ]
                  %%idx = sext i32 %%i to i64
                  %%pa = getelementptr inbounds i16, ptr %%a, i64 %%idx
                  %%pb = getelementptr inbounds i16, ptr %%b, i64 %%idx
                  %%va = load i16, ptr %%pa, align 2
                  %%vb = load i16, ptr %%pb, align 2
                  %%ea = %s i16 %%va to i32
                  %%eb = %s i16 %%vb to i32
                  %%p = mul i32 %%ea, %%eb
                  %%acc.next = add i32 %%acc, %%p
                  %%i.next = add i32 %%i, 1
                  %%cont = icmp slt i32 %%i.next, %%n
                  br i1 %%cont, label %%loop, label %%exit
                exit:
                  ret i32 %%acc.next
                zero:
                  ret i32 %%bias
                }
                """.formatted(sig, castA, castB);
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "dot_i16_bias");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization for " + expectedPattern + ", got: " + report);
        assertEquals(expectedPattern, report.pattern());
        assertEquals(16, report.lanes());
        assertFalse(report.needsAliasCheck());

        Random rng = new Random(202L);
        int bias = 54321;
        for (int n : new int[]{0, 1, 15, 16, 17, 33, 65}) {
            long bytes = Math.max(2L, (long) n * Short.BYTES);
            long a = Unsafe.allocateMemory(bytes);
            long b = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    putShort(a, i, (short) rng.nextInt());
                    putShort(b, i, (short) rng.nextInt());
                }
                int expected = (expectedPattern.startsWith("dotI16")
                        ? IntrinsicInt16.scalarDotI16I16(a, b, n)
                        : IntrinsicInt16.scalarDotU16I16(a, b, n)) + bias;
                int actual = lenBeforeBias
                        ? (int) fn.invokeExact(a, b, n, bias)
                        : (int) fn.invokeExact(a, b, bias, n);
                assertEquals(expected, actual, expectedPattern + " lenBeforeBias=" + lenBeforeBias + " n=" + n);
            } finally {
                Unsafe.freeMemory(a);
                Unsafe.freeMemory(b);
            }
        }
    }

    private static void verifySum(String castOp, String expectedPattern) throws Throwable {
        String ir = """
                define i32 @sum_i16(ptr %%a, i32 %%n) {
                entry:
                  %%has = icmp sgt i32 %%n, 0
                  br i1 %%has, label %%loop, label %%zero
                loop:
                  %%i = phi i32 [ 0, %%entry ], [ %%i.next, %%loop ]
                  %%acc = phi i32 [ 0, %%entry ], [ %%acc.next, %%loop ]
                  %%idx = sext i32 %%i to i64
                  %%pa = getelementptr inbounds i16, ptr %%a, i64 %%idx
                  %%va = load i16, ptr %%pa, align 2
                  %%ea = %s i16 %%va to i32
                  %%acc.next = add i32 %%acc, %%ea
                  %%i.next = add i32 %%i, 1
                  %%cont = icmp slt i32 %%i.next, %%n
                  br i1 %%cont, label %%loop, label %%exit
                exit:
                  ret i32 %%acc.next
                zero:
                  ret i32 0
                }
                """.formatted(castOp);
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "sum_i16");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization for " + expectedPattern + ", got: " + report);
        assertEquals(expectedPattern, report.pattern());
        assertEquals(16, report.lanes());
        assertFalse(report.needsAliasCheck());

        Random rng = new Random(303L);
        for (int n : new int[]{0, 1, 7, 15, 16, 17, 33, 65, 128}) {
            long bytes = Math.max(2L, (long) n * Short.BYTES);
            long a = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    putShort(a, i, (short) rng.nextInt());
                }
                int expected = expectedPattern.equals("sumI16")
                        ? IntrinsicInt16.scalarSumI16(a, n)
                        : IntrinsicInt16.scalarSumU16(a, n);
                int actual = (int) fn.invokeExact(a, n);
                assertEquals(expected, actual, expectedPattern + " n=" + n);
            } finally {
                Unsafe.freeMemory(a);
            }
        }
    }

    private static void verifyBinaryOp(String irOp, String expectedPattern, boolean aliased) throws Throwable {
        String ptrQual = aliased ? "" : " noalias";
        String ir = """
                define void @bin_i16(ptr%s %%a, ptr%s %%b, ptr%s %%out, i32 %%n) {
                entry:
                  %%has = icmp sgt i32 %%n, 0
                  br i1 %%has, label %%loop, label %%done
                loop:
                  %%i = phi i32 [ 0, %%entry ], [ %%i.next, %%loop ]
                  %%idx = sext i32 %%i to i64
                  %%pa = getelementptr inbounds i16, ptr %%a, i64 %%idx
                  %%pb = getelementptr inbounds i16, ptr %%b, i64 %%idx
                  %%po = getelementptr inbounds i16, ptr %%out, i64 %%idx
                  %%va = load i16, ptr %%pa, align 2
                  %%vb = load i16, ptr %%pb, align 2
                  %%r = %s i16 %%va, %%vb
                  store i16 %%r, ptr %%po, align 2
                  %%i.next = add i32 %%i, 1
                  %%cont = icmp slt i32 %%i.next, %%n
                  br i1 %%cont, label %%loop, label %%done
                done:
                  ret void
                }
                """.formatted(ptrQual, ptrQual, ptrQual, irOp);
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "bin_i16");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization for " + irOp + ", got: " + report);
        assertEquals(expectedPattern, report.pattern());
        assertEquals(16, report.lanes());
        assertEquals(aliased, report.needsAliasCheck());

        Random rng = new Random(404L);
        int n = 49;
        int total = n + 2;
        long bytes = (long) total * Short.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long out = aliased ? a + Short.BYTES : Unsafe.allocateMemory(bytes);
        long refA = Unsafe.allocateMemory(bytes);
        long refOut = aliased ? refA + Short.BYTES : Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < total; i++) {
                short va = (short) rng.nextInt();
                putShort(a, i, va);
                putShort(refA, i, va);
                putShort(b, i, (short) rng.nextInt());
            }
            switch (expectedPattern) {
                case "addI16Loop" -> IntrinsicInt16.scalarAddI16(refA, b, refOut, n);
                case "subI16Loop" -> IntrinsicInt16.scalarSubI16(refA, b, refOut, n);
                case "mulI16Loop" -> IntrinsicInt16.scalarMulI16(refA, b, refOut, n);
                case "andI16Loop" -> IntrinsicInt16.scalarAndI16(refA, b, refOut, n);
                case "orI16Loop" -> IntrinsicInt16.scalarOrI16(refA, b, refOut, n);
                case "xorI16Loop" -> IntrinsicInt16.scalarXorI16(refA, b, refOut, n);
                default -> throw new AssertionError(expectedPattern);
            }
            fn.invokeExact(a, b, out, n);
            for (int i = 0; i < n; i++) {
                assertEquals(
                        Unsafe.getShortUnaligned(null, refOut + (long) i * Short.BYTES),
                        Unsafe.getShortUnaligned(null, out + (long) i * Short.BYTES),
                        expectedPattern + " aliased=" + aliased + " at " + i);
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(refA);
            if (!aliased) {
                Unsafe.freeMemory(out);
                Unsafe.freeMemory(refOut);
            }
        }
    }

    private static void putShort(long base, int idx, short val) {
        Unsafe.putShortUnaligned(null, base + (long) idx * Short.BYTES, val);
    }
}

package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import intrinsic.vector.IntrinsicLong4;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HyperLaneLong4Test {
    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void vectorizesSumI64() throws Throwable {
        String ir = """
                define i64 @sum_i64(ptr %a, i32 %n) {
                entry:
                  %has = icmp sgt i32 %n, 0
                  br i1 %has, label %loop, label %zero
                loop:
                  %i = phi i32 [ 0, %entry ], [ %i.next, %loop ]
                  %acc = phi i64 [ 0, %entry ], [ %acc.next, %loop ]
                  %idx = sext i32 %i to i64
                  %pa = getelementptr inbounds i64, ptr %a, i64 %idx
                  %va = load i64, ptr %pa, align 8
                  %acc.next = add i64 %acc, %va
                  %i.next = add i32 %i, 1
                  %cont = icmp slt i32 %i.next, %n
                  br i1 %cont, label %loop, label %exit
                exit:
                  ret i64 %acc.next
                zero:
                  ret i64 0
                }
                """;
        MethodHandle sum = LlvmToBytecodeCompiler.compileIr(ir, "sum_i64");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization, got: " + report);
        assertEquals("sumI64", report.pattern());
        assertEquals(4, report.lanes());

        Random rng = new Random(123L);
        for (int n : new int[]{0, 1, 2, 3, 4, 5, 7, 8, 9, 17, 65, 128}) {
            long bytes = Math.max(8L, (long) n * Long.BYTES);
            long a = Unsafe.allocateMemory(bytes);
            try {
                for (int i = 0; i < n; i++) {
                    putLong(a, i, rng.nextLong());
                }
                long expected = IntrinsicLong4.scalarSumI64(a, n);
                long actual = (long) sum.invokeExact(a, n);
                assertEquals(expected, actual, "sumI64 n=" + n);
            } finally {
                Unsafe.freeMemory(a);
            }
        }
    }

    @Test
    void vectorizesBinaryI64OpsAndAliasGuard() throws Throwable {
        verifyBinaryOp("add", "addI64Loop", false);
        verifyBinaryOp("sub", "subI64Loop", false);
        verifyBinaryOp("mul", "mulI64Loop", false);
        verifyBinaryOp("and", "andI64Loop", false);
        verifyBinaryOp("or", "orI64Loop", false);
        verifyBinaryOp("xor", "xorI64Loop", false);
        verifyBinaryOp("add", "addI64Loop", true);
    }

    private static void verifyBinaryOp(String irOp, String expectedPattern, boolean aliased) throws Throwable {
        String ptrQual = aliased ? "" : " noalias";
        String ir = """
                define void @bin_i64(ptr%s %%a, ptr%s %%b, ptr%s %%out, i32 %%n) {
                entry:
                  %%has = icmp sgt i32 %%n, 0
                  br i1 %%has, label %%loop, label %%done
                loop:
                  %%i = phi i32 [ 0, %%entry ], [ %%i.next, %%loop ]
                  %%idx = sext i32 %%i to i64
                  %%pa = getelementptr inbounds i64, ptr %%a, i64 %%idx
                  %%pb = getelementptr inbounds i64, ptr %%b, i64 %%idx
                  %%po = getelementptr inbounds i64, ptr %%out, i64 %%idx
                  %%va = load i64, ptr %%pa, align 8
                  %%vb = load i64, ptr %%pb, align 8
                  %%r = %s i64 %%va, %%vb
                  store i64 %%r, ptr %%po, align 8
                  %%i.next = add i32 %%i, 1
                  %%cont = icmp slt i32 %%i.next, %%n
                  br i1 %%cont, label %%loop, label %%done
                done:
                  ret void
                }
                """.formatted(ptrQual, ptrQual, ptrQual, irOp);
        MethodHandle fn = LlvmToBytecodeCompiler.compileIr(ir, "bin_i64");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected vectorization for " + irOp + ", got: " + report);
        assertEquals(expectedPattern, report.pattern());
        assertEquals(4, report.lanes());
        assertEquals(aliased, report.needsAliasCheck());

        Random rng = new Random(456L);
        int n = 33;
        int total = n + 2;
        long bytes = (long) total * Long.BYTES;
        long a = Unsafe.allocateMemory(bytes);
        long b = Unsafe.allocateMemory(bytes);
        long out = aliased ? a + Long.BYTES : Unsafe.allocateMemory(bytes);
        long refA = Unsafe.allocateMemory(bytes);
        long refOut = aliased ? refA + Long.BYTES : Unsafe.allocateMemory(bytes);
        try {
            for (int i = 0; i < total; i++) {
                long va = rng.nextLong();
                putLong(a, i, va);
                putLong(refA, i, va);
                putLong(b, i, rng.nextLong());
            }
            fn.invokeExact(a, b, out, n);
            switch (irOp) {
                case "add" -> IntrinsicLong4.scalarAddI64(refA, b, refOut, n);
                case "sub" -> IntrinsicLong4.scalarSubI64(refA, b, refOut, n);
                case "mul" -> IntrinsicLong4.scalarMulI64(refA, b, refOut, n);
                case "and" -> IntrinsicLong4.scalarAndI64(refA, b, refOut, n);
                case "or" -> IntrinsicLong4.scalarOrI64(refA, b, refOut, n);
                case "xor" -> IntrinsicLong4.scalarXorI64(refA, b, refOut, n);
                default -> throw new AssertionError(irOp);
            }
            assertLongsEqual(refOut, out, n, expectedPattern + (aliased ? " aliased" : ""));
        } finally {
            if (!aliased) {
                Unsafe.freeMemory(out);
                Unsafe.freeMemory(refOut);
            }
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(refA);
            Unsafe.freeMemory(b);
        }
    }

    private static void putLong(long base, int index, long value) {
        Unsafe.putLongUnaligned(null, base + (long) index * Long.BYTES, value);
    }

    private static void assertLongsEqual(long expectedBase, long actualBase, int count, String msg) {
        for (int i = 0; i < count; i++) {
            long exp = Unsafe.getLongUnaligned(null, expectedBase + (long) i * Long.BYTES);
            long act = Unsafe.getLongUnaligned(null, actualBase + (long) i * Long.BYTES);
            assertEquals(exp, act, msg + " at index " + i);
        }
    }
}

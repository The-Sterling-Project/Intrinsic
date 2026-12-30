package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HyperLaneLoopNestTest {

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    private static String elem2DIr(String name, String ty, String mulOp, String addOp) {
        int align = "double".equals(ty) ? 8 : 4;
        return "define void @" + name + "(ptr %a, i32 %lda, ptr %b, i32 %ldb, ptr %c, i32 %ldc, "
                + ty + " %alpha, i32 %rows, i32 %cols) {\n"
                + "entry:\n"
                + "  br label %outer.cond\n"
                + "outer.cond:\n"
                + "  %i = phi i32 [ 0, %entry ], [ %i.next, %outer.latch ]\n"
                + "  %ic = icmp slt i32 %i, %rows\n"
                + "  br i1 %ic, label %inner.cond, label %exit\n"
                + "inner.cond:\n"
                + "  %j = phi i32 [ 0, %outer.cond ], [ %j.next, %inner.body ]\n"
                + "  %jc = icmp slt i32 %j, %cols\n"
                + "  br i1 %jc, label %inner.body, label %outer.latch\n"
                + "inner.body:\n"
                + "  %ia = mul i32 %i, %lda\n"
                + "  %oa = add i32 %ia, %j\n"
                + "  %oa64 = sext i32 %oa to i64\n"
                + "  %pa = getelementptr inbounds " + ty + ", ptr %a, i64 %oa64\n"
                + "  %va = load " + ty + ", ptr %pa, align " + align + "\n"
                + "  %ib = mul i32 %i, %ldb\n"
                + "  %ob = add i32 %ib, %j\n"
                + "  %ob64 = sext i32 %ob to i64\n"
                + "  %pb = getelementptr inbounds " + ty + ", ptr %b, i64 %ob64\n"
                + "  %vb = load " + ty + ", ptr %pb, align " + align + "\n"
                + "  %icm = mul i32 %i, %ldc\n"
                + "  %oc = add i32 %icm, %j\n"
                + "  %oc64 = sext i32 %oc to i64\n"
                + "  %pc = getelementptr inbounds " + ty + ", ptr %c, i64 %oc64\n"
                + "  %p = " + mulOp + " " + ty + " %alpha, %va\n"
                + "  %r = " + addOp + " " + ty + " %p, %vb\n"
                + "  store " + ty + " %r, ptr %pc, align " + align + "\n"
                + "  %j.next = add i32 %j, 1\n"
                + "  br label %inner.cond\n"
                + "outer.latch:\n"
                + "  %i.next = add i32 %i, 1\n"
                + "  br label %outer.cond\n"
                + "exit:\n"
                + "  ret void\n"
                + "}\n";
    }

    @Test
    void elem2DF32F64I32PaddedAndContiguous() throws Throwable {
        MethodHandle mhF32 = LlvmToBytecodeCompiler.compileIr(elem2DIr("axpy2d_f32", "float", "fmul", "fadd"), "axpy2d_f32");
        HyperLane.Report repF32 = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(repF32.vectorized(), () -> "Expected 2D F32 vectorization, got: " + repF32);
        assertEquals(8, repF32.lanes());
        verifyElem2DF32(mhF32, 13, 19, 19, 19, 19);
        verifyElem2DF32(mhF32, 13, 19, 25, 29, 23);

        MethodHandle mhF64 = LlvmToBytecodeCompiler.compileIr(elem2DIr("axpy2d_f64", "double", "fmul", "fadd"), "axpy2d_f64");
        HyperLane.Report repF64 = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(repF64.vectorized(), () -> "Expected 2D F64 vectorization, got: " + repF64);
        assertEquals(4, repF64.lanes());
        verifyElem2DF64(mhF64, 9, 13, 13, 13, 13);
        verifyElem2DF64(mhF64, 9, 13, 17, 21, 19);

        MethodHandle mhI32 = LlvmToBytecodeCompiler.compileIr(elem2DIr("axpy2d_i32", "i32", "mul", "add"), "axpy2d_i32");
        HyperLane.Report repI32 = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(repI32.vectorized(), () -> "Expected 2D I32 vectorization, got: " + repI32);
        assertEquals(8, repI32.lanes());
        verifyElem2DI32(mhI32, 11, 21, 21, 21, 21);
        verifyElem2DI32(mhI32, 11, 21, 27, 25, 24);
    }

    private static void verifyElem2DF32(MethodHandle mh, int rows, int cols, int lda, int ldb, int ldc) throws Throwable {
        Random rng = new Random(11L);
        long a = Unsafe.allocateMemory((long) rows * lda * 4L);
        long b = Unsafe.allocateMemory((long) rows * ldb * 4L);
        long c = Unsafe.allocateMemory((long) rows * ldc * 4L);
        float alpha = 2.25f;
        try {
            for (int i = 0; i < rows * lda; i++) Unsafe.putFloat(null, a + i * 4L, rng.nextFloat() * 10f - 5f);
            for (int i = 0; i < rows * ldb; i++) Unsafe.putFloat(null, b + i * 4L, rng.nextFloat() * 10f - 5f);
            for (int i = 0; i < rows * ldc; i++) Unsafe.putFloat(null, c + i * 4L, -999f);
            mh.invokeExact(a, lda, b, ldb, c, ldc, alpha, rows, cols);
            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < cols; j++) {
                    float va = Unsafe.getFloat(null, a + (long) (i * lda + j) * 4L);
                    float vb = Unsafe.getFloat(null, b + (long) (i * ldb + j) * 4L);
                    float actual = Unsafe.getFloat(null, c + (long) (i * ldc + j) * 4L);
                    assertEquals(alpha * va + vb, actual, 1e-4f);
                }
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(c);
        }
    }

    private static void verifyElem2DF64(MethodHandle mh, int rows, int cols, int lda, int ldb, int ldc) throws Throwable {
        Random rng = new Random(13L);
        long a = Unsafe.allocateMemory((long) rows * lda * 8L);
        long b = Unsafe.allocateMemory((long) rows * ldb * 8L);
        long c = Unsafe.allocateMemory((long) rows * ldc * 8L);
        double alpha = 1.75;
        try {
            for (int i = 0; i < rows * lda; i++) Unsafe.putDouble(null, a + i * 8L, rng.nextDouble() * 10.0 - 5.0);
            for (int i = 0; i < rows * ldb; i++) Unsafe.putDouble(null, b + i * 8L, rng.nextDouble() * 10.0 - 5.0);
            mh.invokeExact(a, lda, b, ldb, c, ldc, alpha, rows, cols);
            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < cols; j++) {
                    double va = Unsafe.getDouble(null, a + (long) (i * lda + j) * 8L);
                    double vb = Unsafe.getDouble(null, b + (long) (i * ldb + j) * 8L);
                    double actual = Unsafe.getDouble(null, c + (long) (i * ldc + j) * 8L);
                    assertEquals(alpha * va + vb, actual, 1e-11);
                }
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(c);
        }
    }

    private static void verifyElem2DI32(MethodHandle mh, int rows, int cols, int lda, int ldb, int ldc) throws Throwable {
        Random rng = new Random(17L);
        long a = Unsafe.allocateMemory((long) rows * lda * 4L);
        long b = Unsafe.allocateMemory((long) rows * ldb * 4L);
        long c = Unsafe.allocateMemory((long) rows * ldc * 4L);
        int alpha = 7;
        try {
            for (int i = 0; i < rows * lda; i++) Unsafe.putInt(null, a + i * 4L, rng.nextInt(1000) - 500);
            for (int i = 0; i < rows * ldb; i++) Unsafe.putInt(null, b + i * 4L, rng.nextInt(1000) - 500);
            mh.invokeExact(a, lda, b, ldb, c, ldc, alpha, rows, cols);
            for (int i = 0; i < rows; i++) {
                for (int j = 0; j < cols; j++) {
                    int va = Unsafe.getInt(null, a + (long) (i * lda + j) * 4L);
                    int vb = Unsafe.getInt(null, b + (long) (i * ldb + j) * 4L);
                    int actual = Unsafe.getInt(null, c + (long) (i * ldc + j) * 4L);
                    assertEquals(alpha * va + vb, actual);
                }
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(c);
        }
    }

    private static String stencil3x3Ir(String name, String ty) {
        int align = "double".equals(ty) ? 8 : 4;
        StringBuilder sb = new StringBuilder();
        sb.append("define void @").append(name).append("(ptr %in, ptr %out, i32 %stride, i32 %height, i32 %width) {\n");
        sb.append("entry:\n  br label %y.cond\n");
        sb.append("y.cond:\n");
        sb.append("  %y = phi i32 [ 1, %entry ], [ %y.next, %y.latch ]\n");
        sb.append("  %yc = icmp slt i32 %y, %height\n");
        sb.append("  br i1 %yc, label %x.cond, label %exit\n");
        sb.append("x.cond:\n");
        sb.append("  %x = phi i32 [ 1, %y.cond ], [ %x.next, %x.body ]\n");
        sb.append("  %xc = icmp slt i32 %x, %width\n");
        sb.append("  br i1 %xc, label %x.body, label %y.latch\n");
        sb.append("x.body:\n");
        double[] weights = {
                0.0625, 0.125, 0.0625,
                0.125,  0.25,  0.125,
                0.0625, 0.125, 0.0625
        };
        int t = 0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                String yExpr = dy == 0 ? "%y" : (dy < 0 ? "%ym1" : "%yp1");
                String xExpr = dx == 0 ? "%x" : (dx < 0 ? "%xm1" : "%xp1");
                if (t == 0) {
                    sb.append("  %ym1 = sub i32 %y, 1\n");
                    sb.append("  %yp1 = add i32 %y, 1\n");
                    sb.append("  %xm1 = sub i32 %x, 1\n");
                    sb.append("  %xp1 = add i32 %x, 1\n");
                }
                sb.append("  %r").append(t).append(" = mul i32 ").append(yExpr).append(", %stride\n");
                sb.append("  %i").append(t).append(" = add i32 %r").append(t).append(", ").append(xExpr).append("\n");
                sb.append("  %i64_").append(t).append(" = sext i32 %i").append(t).append(" to i64\n");
                sb.append("  %p").append(t).append(" = getelementptr inbounds ").append(ty).append(", ptr %in, i64 %i64_").append(t).append("\n");
                sb.append("  %v").append(t).append(" = load ").append(ty).append(", ptr %p").append(t).append(", align ").append(align).append("\n");
                sb.append("  %m").append(t).append(" = fmul ").append(ty).append(" %v").append(t).append(", ").append(weights[t]).append("\n");
                t++;
            }
        }
        sb.append("  %s1 = fadd reassoc ").append(ty).append(" %m0, %m1\n");
        for (int k = 2; k < 9; k++) {
            sb.append("  %s").append(k).append(" = fadd reassoc ").append(ty).append(" %s").append(k - 1).append(", %m").append(k).append("\n");
        }
        sb.append("  %or = mul i32 %y, %stride\n");
        sb.append("  %oi = add i32 %or, %x\n");
        sb.append("  %oi64 = sext i32 %oi to i64\n");
        sb.append("  %po = getelementptr inbounds ").append(ty).append(", ptr %out, i64 %oi64\n");
        sb.append("  store ").append(ty).append(" %s8, ptr %po, align ").append(align).append("\n");
        sb.append("  %x.next = add i32 %x, 1\n  br label %x.cond\n");
        sb.append("y.latch:\n  %y.next = add i32 %y, 1\n  br label %y.cond\n");
        sb.append("exit:\n  ret void\n}\n");
        return sb.toString();
    }

    @Test
    void stencil3x3F32AndF64OddWidths() throws Throwable {
        double[] weights = {
                0.0625, 0.125, 0.0625,
                0.125,  0.25,  0.125,
                0.0625, 0.125, 0.0625
        };
        int[] widths = {19, 65, 130};
        MethodHandle mhF32 = LlvmToBytecodeCompiler.compileIr(stencil3x3Ir("blur3x3_f32", "float"), "blur3x3_f32");
        HyperLane.Report repF32 = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(repF32.vectorized(), () -> "Expected F32 stencil vectorization, got: " + repF32);
        assertEquals(8, repF32.lanes());

        MethodHandle mhF64 = LlvmToBytecodeCompiler.compileIr(stencil3x3Ir("blur3x3_f64", "double"), "blur3x3_f64");
        HyperLane.Report repF64 = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(repF64.vectorized(), () -> "Expected F64 stencil vectorization, got: " + repF64);
        assertEquals(4, repF64.lanes());

        int height = 14;
        for (int width : widths) {
            int stride = width + 3;
            long inF = Unsafe.allocateMemory((long) (height + 1) * stride * 4L);
            long outF = Unsafe.allocateMemory((long) (height + 1) * stride * 4L);
            long inD = Unsafe.allocateMemory((long) (height + 1) * stride * 8L);
            long outD = Unsafe.allocateMemory((long) (height + 1) * stride * 8L);
            try {
                Random rng = new Random(width * 31L);
                for (int i = 0; i < (height + 1) * stride; i++) {
                    float val = rng.nextFloat() * 10f - 5f;
                    Unsafe.putFloat(null, inF + i * 4L, val);
                    Unsafe.putDouble(null, inD + i * 8L, val);
                }
                mhF32.invokeExact(inF, outF, stride, height - 1, width - 1);
                mhF64.invokeExact(inD, outD, stride, height - 1, width - 1);
                for (int y = 1; y < height - 1; y++) {
                    for (int x = 1; x < width - 1; x++) {
                        float expF = 0f;
                        double expD = 0.0;
                        int t = 0;
                        for (int dy = -1; dy <= 1; dy++) {
                            for (int dx = -1; dx <= 1; dx++) {
                                long idx = (long) ((y + dy) * stride + (x + dx));
                                expF += Unsafe.getFloat(null, inF + idx * 4L) * (float) weights[t];
                                expD += Unsafe.getDouble(null, inD + idx * 8L) * weights[t];
                                t++;
                            }
                        }
                        assertEquals(expF, Unsafe.getFloat(null, outF + (long) (y * stride + x) * 4L), 1e-4f);
                        assertEquals(expD, Unsafe.getDouble(null, outD + (long) (y * stride + x) * 8L), 1e-12);
                    }
                }
            } finally {
                Unsafe.freeMemory(inF);
                Unsafe.freeMemory(outF);
                Unsafe.freeMemory(inD);
                Unsafe.freeMemory(outD);
            }
        }
    }

    private static String gemmIjkIr(String name, String ty, boolean accumulate) {
        int align = "double".equals(ty) ? 8 : 4;
        String initVal = accumulate ? "%c_init" : "0.0";
        String loadInit = accumulate
                ? "  %ci_r = mul i32 %i, %ldc\n  %ci_i = add i32 %ci_r, %j\n  %ci_64 = sext i32 %ci_i to i64\n  %pci = getelementptr inbounds " + ty + ", ptr %c, i64 %ci_64\n  %c_init = load " + ty + ", ptr %pci, align " + align + "\n"
                : "";
        return "define void @" + name + "(ptr %a, i32 %lda, ptr %b, i32 %ldb, ptr %c, i32 %ldc, i32 %m, i32 %n, i32 %k) {\n"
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
                + loadInit
                + "  br label %k.cond\n"
                + "k.cond:\n"
                + "  %kk = phi i32 [ 0, %j.pre ], [ %kk.next, %k.body ]\n"
                + "  %acc = phi " + ty + " [ " + initVal + ", %j.pre ], [ %acc.next, %k.body ]\n"
                + "  %kc = icmp slt i32 %kk, %k\n"
                + "  br i1 %kc, label %k.body, label %j.latch\n"
                + "k.body:\n"
                + "  %ar = mul i32 %i, %lda\n"
                + "  %ai = add i32 %ar, %kk\n"
                + "  %ai64 = sext i32 %ai to i64\n"
                + "  %pa = getelementptr inbounds " + ty + ", ptr %a, i64 %ai64\n"
                + "  %va = load " + ty + ", ptr %pa, align " + align + "\n"
                + "  %br_ = mul i32 %kk, %ldb\n"
                + "  %bi = add i32 %br_, %j\n"
                + "  %bi64 = sext i32 %bi to i64\n"
                + "  %pb = getelementptr inbounds " + ty + ", ptr %b, i64 %bi64\n"
                + "  %vb = load " + ty + ", ptr %pb, align " + align + "\n"
                + "  %prod = fmul " + ty + " %va, %vb\n"
                + "  %acc.next = fadd reassoc " + ty + " %acc, %prod\n"
                + "  %kk.next = add i32 %kk, 1\n"
                + "  br label %k.cond\n"
                + "j.latch:\n"
                + "  %cr = mul i32 %i, %ldc\n"
                + "  %ci = add i32 %cr, %j\n"
                + "  %ci64 = sext i32 %ci to i64\n"
                + "  %pc = getelementptr inbounds " + ty + ", ptr %c, i64 %ci64\n"
                + "  store " + ty + " %acc, ptr %pc, align " + align + "\n"
                + "  %j.next = add i32 %j, 1\n"
                + "  br label %j.cond\n"
                + "i.latch:\n"
                + "  %i.next = add i32 %i, 1\n"
                + "  br label %i.cond\n"
                + "exit:\n  ret void\n}\n";
    }

    @Test
    void tiledGemmF32AndF64MultipleSizesAndModes() throws Throwable {
        MethodHandle f32Acc = LlvmToBytecodeCompiler.compileIr(gemmIjkIr("gemm_f32_acc", "float", true), "gemm_f32_acc");
        HyperLane.Report rep32 = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(rep32.vectorized(), () -> "Expected F32 GEMM vectorization, got: " + rep32);
        assertEquals(8, rep32.lanes());

        MethodHandle f32Over = LlvmToBytecodeCompiler.compileIr(gemmIjkIr("gemm_f32_over", "float", false), "gemm_f32_over");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());

        MethodHandle f64Acc = LlvmToBytecodeCompiler.compileIr(gemmIjkIr("gemm_f64_acc", "double", true), "gemm_f64_acc");
        HyperLane.Report rep64 = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(rep64.vectorized(), () -> "Expected F64 GEMM vectorization, got: " + rep64);
        assertEquals(4, rep64.lanes());

        MethodHandle f64Over = LlvmToBytecodeCompiler.compileIr(gemmIjkIr("gemm_f64_over", "double", false), "gemm_f64_over");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());

        int[][] shapes = {
                {7, 9, 5, 11, 13, 12},
                {64, 64, 64, 64, 64, 64},
                {131, 97, 83, 89, 103, 107}
        };
        for (int[] s : shapes) {
            verifyGemmF32(f32Acc, s[0], s[1], s[2], s[3], s[4], s[5], true);
            verifyGemmF32(f32Over, s[0], s[1], s[2], s[3], s[4], s[5], false);
            verifyGemmF64(f64Acc, s[0], s[1], s[2], s[3], s[4], s[5], true);
            verifyGemmF64(f64Over, s[0], s[1], s[2], s[3], s[4], s[5], false);
        }
    }

    private static void verifyGemmF32(MethodHandle mh, int m, int n, int k, int lda, int ldb, int ldc, boolean acc) throws Throwable {
        Random rng = new Random((long) m * 1009L + n * 31L + k);
        long a = Unsafe.allocateMemory((long) m * lda * 4L);
        long b = Unsafe.allocateMemory((long) k * ldb * 4L);
        long c = Unsafe.allocateMemory((long) m * ldc * 4L);
        float[] ref = new float[m * ldc];
        try {
            for (int i = 0; i < m * lda; i++) Unsafe.putFloat(null, a + i * 4L, rng.nextFloat() * 2f - 1f);
            for (int i = 0; i < k * ldb; i++) Unsafe.putFloat(null, b + i * 4L, rng.nextFloat() * 2f - 1f);
            for (int i = 0; i < m * ldc; i++) {
                float init = rng.nextFloat() * 2f - 1f;
                Unsafe.putFloat(null, c + i * 4L, init);
                ref[i] = acc ? init : 0f;
            }
            for (int i = 0; i < m; i++) {
                for (int kk = 0; kk < k; kk++) {
                    float av = Unsafe.getFloat(null, a + (long) (i * lda + kk) * 4L);
                    for (int j = 0; j < n; j++) {
                        ref[i * ldc + j] += av * Unsafe.getFloat(null, b + (long) (kk * ldb + j) * 4L);
                    }
                }
            }
            mh.invokeExact(a, lda, b, ldb, c, ldc, m, n, k);
            for (int i = 0; i < m; i++) {
                for (int j = 0; j < n; j++) {
                    assertEquals(ref[i * ldc + j], Unsafe.getFloat(null, c + (long) (i * ldc + j) * 4L), 1e-3f);
                }
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(c);
        }
    }

    private static void verifyGemmF64(MethodHandle mh, int m, int n, int k, int lda, int ldb, int ldc, boolean acc) throws Throwable {
        Random rng = new Random((long) m * 2003L + n * 17L + k);
        long a = Unsafe.allocateMemory((long) m * lda * 8L);
        long b = Unsafe.allocateMemory((long) k * ldb * 8L);
        long c = Unsafe.allocateMemory((long) m * ldc * 8L);
        double[] ref = new double[m * ldc];
        try {
            for (int i = 0; i < m * lda; i++) Unsafe.putDouble(null, a + i * 8L, rng.nextDouble() * 2.0 - 1.0);
            for (int i = 0; i < k * ldb; i++) Unsafe.putDouble(null, b + i * 8L, rng.nextDouble() * 2.0 - 1.0);
            for (int i = 0; i < m * ldc; i++) {
                double init = rng.nextDouble() * 2.0 - 1.0;
                Unsafe.putDouble(null, c + i * 8L, init);
                ref[i] = acc ? init : 0.0;
            }
            for (int i = 0; i < m; i++) {
                for (int kk = 0; kk < k; kk++) {
                    double av = Unsafe.getDouble(null, a + (long) (i * lda + kk) * 8L);
                    for (int j = 0; j < n; j++) {
                        ref[i * ldc + j] += av * Unsafe.getDouble(null, b + (long) (kk * ldb + j) * 8L);
                    }
                }
            }
            mh.invokeExact(a, lda, b, ldb, c, ldc, m, n, k);
            for (int i = 0; i < m; i++) {
                for (int j = 0; j < n; j++) {
                    assertEquals(ref[i * ldc + j], Unsafe.getDouble(null, c + (long) (i * ldc + j) * 8L), 1e-10);
                }
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(c);
        }
    }

    @Test
    void aliasOverlapFallsBackToExactScalar() throws Throwable {
        MethodHandle f32Over = LlvmToBytecodeCompiler.compileIr(gemmIjkIr("gemm_alias", "float", false), "gemm_alias");
        assertTrue(LlvmToBytecodeCompiler.lastHyperLaneReport().vectorized());
        int n = 16;
        long buf = Unsafe.allocateMemory((long) n * n * 4L);
        long b = Unsafe.allocateMemory((long) n * n * 4L);
        float[] ref = new float[n * n];
        float[] aCopy = new float[n * n];
        try {
            Random rng = new Random(99L);
            for (int i = 0; i < n * n; i++) {
                float av = rng.nextFloat() * 2f - 1f;
                float bv = rng.nextFloat() * 2f - 1f;
                Unsafe.putFloat(null, buf + i * 4L, av);
                Unsafe.putFloat(null, b + i * 4L, bv);
                aCopy[i] = av;
            }
            // exact scalar i-j-k reference when C aliases A
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    float acc = 0f;
                    for (int k = 0; k < n; k++) {
                        acc += aCopy[i * n + k] * Unsafe.getFloat(null, b + (long) (k * n + j) * 4L);
                    }
                    aCopy[i * n + j] = acc;
                    ref[i * n + j] = acc;
                }
            }
            f32Over.invokeExact(buf, n, b, n, buf, n, n, n, n);
            for (int i = 0; i < n * n; i++) {
                assertEquals(ref[i], Unsafe.getFloat(null, buf + i * 4L), 1e-4f);
            }
        } finally {
            Unsafe.freeMemory(buf);
            Unsafe.freeMemory(b);
        }
    }
}

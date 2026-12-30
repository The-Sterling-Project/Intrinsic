package intrinsic.llvm;

import intrinsic.Intrinsic;
import intrinsic.internal.misc.Unsafe;
import java.lang.invoke.MethodHandle;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HyperLaneSlpTest {

    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void rgbaPixelBlend4LaneF32() throws Throwable {
        String ir = """
                define void @rgba_blend(ptr noalias %fg, ptr noalias %bg, ptr noalias %out, float %alpha) {
                entry:
                  %one_minus = fsub float 1.0, %alpha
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

                  %ob0 = fmul float %one_minus, %b0
                  %ob1 = fmul float %one_minus, %b1
                  %ob2 = fmul float %one_minus, %b2
                  %ob3 = fmul float %one_minus, %b3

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
        // wait: %one_minus is a derived scalar, inline it as %alpha-independent param for pure SLP broadcast test
        String irParam = """
                define void @rgba_blend(ptr noalias %fg, ptr noalias %bg, ptr noalias %out, float %alpha, float %invAlpha) {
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
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(irParam, "rgba_blend");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertFalse(report.vectorized(), () -> "Expected 4-lane RGBA blend to stay scalar under SLP cost model, got: " + report);

        long fg = Unsafe.allocateMemory(16L);
        long bg = Unsafe.allocateMemory(16L);
        long out = Unsafe.allocateMemory(32L);
        try {
            float[] fgArr = {0.8f, 0.4f, 0.2f, 1.0f};
            float[] bgArr = {0.1f, 0.9f, 0.5f, 0.6f};
            float alpha = 0.35f;
            float invAlpha = 1.0f - alpha;
            for (int i = 0; i < 4; i++) {
                Unsafe.putFloat(null, fg + i * 4L, fgArr[i]);
                Unsafe.putFloat(null, bg + i * 4L, bgArr[i]);
            }
            // sentinel guard bytes in 16..31 must never be touched by a 4-lane F32 store
            for (int i = 16; i < 32; i++) {
                Unsafe.putByte(null, out + i, (byte) 0xA5);
            }

            mh.invokeExact(fg, bg, out, alpha, invAlpha);

            for (int i = 0; i < 4; i++) {
                float expected = alpha * fgArr[i] + invAlpha * bgArr[i];
                assertEquals(expected, Unsafe.getFloat(null, out + i * 4L), 1e-5f, "lane " + i);
            }
            for (int i = 16; i < 32; i++) {
                assertEquals((byte) 0xA5, Unsafe.getByte(null, out + i), "guard byte " + i);
            }
        } finally {
            Unsafe.freeMemory(fg);
            Unsafe.freeMemory(bg);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void poly8LaneF32() throws Throwable {
        StringBuilder sb = new StringBuilder();
        sb.append("define void @poly8(ptr noalias %a, ptr noalias %b, ptr noalias %c, ptr noalias %out) {\nentry:\n");
        for (int i = 0; i < 8; i++) {
            sb.append("  %pa").append(i).append(" = getelementptr inbounds float, ptr %a, i64 ").append(i).append("\n");
            sb.append("  %pb").append(i).append(" = getelementptr inbounds float, ptr %b, i64 ").append(i).append("\n");
            sb.append("  %pc").append(i).append(" = getelementptr inbounds float, ptr %c, i64 ").append(i).append("\n");
            sb.append("  %po").append(i).append(" = getelementptr inbounds float, ptr %out, i64 ").append(i).append("\n");
            sb.append("  %va").append(i).append(" = load float, ptr %pa").append(i).append(", align 4\n");
            sb.append("  %vb").append(i).append(" = load float, ptr %pb").append(i).append(", align 4\n");
            sb.append("  %vc").append(i).append(" = load float, ptr %pc").append(i).append(", align 4\n");
            sb.append("  %m").append(i).append(" = fmul float %va").append(i).append(", %vb").append(i).append("\n");
            sb.append("  %s").append(i).append(" = fadd float %m").append(i).append(", %vc").append(i).append("\n");
            sb.append("  %q").append(i).append(" = fmul float %s").append(i).append(", 0.5\n");
            sb.append("  %r").append(i).append(" = fadd float %q").append(i).append(", 1.0\n");
            sb.append("  store float %r").append(i).append(", ptr %po").append(i).append(", align 4\n");
        }
        sb.append("  ret void\n}\n");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(sb.toString(), "poly8");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), () -> "Expected 8-lane F32 SLP vectorization, got: " + report);
        assertEquals(8, report.lanes());

        long a = Unsafe.allocateMemory(32L);
        long b = Unsafe.allocateMemory(32L);
        long c = Unsafe.allocateMemory(32L);
        long out = Unsafe.allocateMemory(32L);
        try {
            Random rng = new Random(7L);
            float[] af = new float[8];
            float[] bf = new float[8];
            float[] cf = new float[8];
            for (int i = 0; i < 8; i++) {
                af[i] = rng.nextFloat() * 10f - 5f;
                bf[i] = rng.nextFloat() * 10f - 5f;
                cf[i] = rng.nextFloat() * 10f - 5f;
                Unsafe.putFloat(null, a + i * 4L, af[i]);
                Unsafe.putFloat(null, b + i * 4L, bf[i]);
                Unsafe.putFloat(null, c + i * 4L, cf[i]);
            }
            mh.invokeExact(a, b, c, out);
            for (int i = 0; i < 8; i++) {
                float expected = (af[i] * bf[i] + cf[i]) * 0.5f + 1.0f;
                assertEquals(expected, Unsafe.getFloat(null, out + i * 4L), 1e-4f, "lane " + i);
            }
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(c);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void mat4Vec4MultiplyStraightLine() throws Throwable {
        StringBuilder sb = new StringBuilder();
        sb.append("define void @mat4_vec4(ptr noalias %m, ptr noalias %v, ptr noalias %out) {\nentry:\n");
        for (int i = 0; i < 4; i++) {
            sb.append("  %pv").append(i).append(" = getelementptr inbounds float, ptr %v, i64 ").append(i).append("\n");
            sb.append("  %vv").append(i).append(" = load float, ptr %pv").append(i).append(", align 4\n");
        }
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 4; c++) {
                int idx = r * 4 + c;
                sb.append("  %pm").append(idx).append(" = getelementptr inbounds float, ptr %m, i64 ").append(idx).append("\n");
                sb.append("  %vm").append(idx).append(" = load float, ptr %pm").append(idx).append(", align 4\n");
                sb.append("  %p_").append(r).append("_").append(c).append(" = fmul float %vm").append(idx).append(", %vv").append(c).append("\n");
            }
            sb.append("  %s01_").append(r).append(" = fadd float %p_").append(r).append("_0, %p_").append(r).append("_1\n");
            sb.append("  %s23_").append(r).append(" = fadd float %p_").append(r).append("_2, %p_").append(r).append("_3\n");
            sb.append("  %y").append(r).append(" = fadd float %s01_").append(r).append(", %s23_").append(r).append("\n");
            sb.append("  %po").append(r).append(" = getelementptr inbounds float, ptr %out, i64 ").append(r).append("\n");
            sb.append("  store float %y").append(r).append(", ptr %po").append(r).append(", align 4\n");
        }
        sb.append("  ret void\n}\n");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(sb.toString(), "mat4_vec4");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertFalse(report.vectorized(), () -> "Expected mat4xvec4 with horizontal reductions to stay scalar, got: " + report);

        long m = Unsafe.allocateMemory(64L);
        long v = Unsafe.allocateMemory(16L);
        long out = Unsafe.allocateMemory(16L);
        try {
            Random rng = new Random(42L);
            float[] mf = new float[16];
            float[] vf = new float[4];
            for (int i = 0; i < 16; i++) {
                mf[i] = rng.nextFloat() * 4f - 2f;
                Unsafe.putFloat(null, m + i * 4L, mf[i]);
            }
            for (int i = 0; i < 4; i++) {
                vf[i] = rng.nextFloat() * 4f - 2f;
                Unsafe.putFloat(null, v + i * 4L, vf[i]);
            }
            mh.invokeExact(m, v, out);
            for (int r = 0; r < 4; r++) {
                float expected = 0f;
                for (int c = 0; c < 4; c++) {
                    expected += mf[r * 4 + c] * vf[c];
                }
                assertEquals(expected, Unsafe.getFloat(null, out + r * 4L), 1e-4f, "row " + r);
            }
        } finally {
            Unsafe.freeMemory(m);
            Unsafe.freeMemory(v);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void horizontalSum8LaneF32() throws Throwable {
        StringBuilder sb = new StringBuilder();
        sb.append("define float @sum8(ptr noalias %x) {\nentry:\n");
        for (int i = 0; i < 8; i++) {
            sb.append("  %px").append(i).append(" = getelementptr inbounds float, ptr %x, i64 ").append(i).append("\n");
            sb.append("  %vx").append(i).append(" = load float, ptr %px").append(i).append(", align 4\n");
        }
        sb.append("  %s01 = fadd float %vx0, %vx1\n");
        sb.append("  %s23 = fadd float %vx2, %vx3\n");
        sb.append("  %s45 = fadd float %vx4, %vx5\n");
        sb.append("  %s67 = fadd float %vx6, %vx7\n");
        sb.append("  %s03 = fadd float %s01, %s23\n");
        sb.append("  %s47 = fadd float %s45, %s67\n");
        sb.append("  %tot = fadd float %s03, %s47\n");
        sb.append("  ret float %tot\n}\n");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(sb.toString(), "sum8");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertFalse(report.vectorized(), () -> "Expected 1-op horizontal sum8 to stay scalar, got: " + report);

        long x = Unsafe.allocateMemory(32L);
        try {
            float expected = 0f;
            for (int i = 0; i < 8; i++) {
                float val = (i + 1) * 1.25f;
                Unsafe.putFloat(null, x + i * 4L, val);
                expected += val;
            }
            float actual = (float) mh.invokeExact(x);
            assertEquals(expected, actual, 1e-4f);
        } finally {
            Unsafe.freeMemory(x);
        }
    }

    @Test
    void straightLineF64I32I64() throws Throwable {
        // 4-lane F64
        StringBuilder f64Ir = new StringBuilder();
        f64Ir.append("define void @vec4_f64(ptr noalias %a, ptr noalias %b, ptr noalias %out) {\nentry:\n");
        for (int i = 0; i < 4; i++) {
            f64Ir.append("  %pa").append(i).append(" = getelementptr inbounds double, ptr %a, i64 ").append(i).append("\n");
            f64Ir.append("  %pb").append(i).append(" = getelementptr inbounds double, ptr %b, i64 ").append(i).append("\n");
            f64Ir.append("  %po").append(i).append(" = getelementptr inbounds double, ptr %out, i64 ").append(i).append("\n");
            f64Ir.append("  %va").append(i).append(" = load double, ptr %pa").append(i).append(", align 8\n");
            f64Ir.append("  %vb").append(i).append(" = load double, ptr %pb").append(i).append(", align 8\n");
            f64Ir.append("  %s").append(i).append(" = fadd double %va").append(i).append(", %vb").append(i).append("\n");
            f64Ir.append("  %d").append(i).append(" = fmul double %s").append(i).append(", 2.5\n");
            f64Ir.append("  store double %d").append(i).append(", ptr %po").append(i).append(", align 8\n");
        }
        f64Ir.append("  ret void\n}\n");

        MethodHandle mhF64 = LlvmToBytecodeCompiler.compileIr(f64Ir.toString(), "vec4_f64");
        HyperLane.Report repF64 = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertFalse(repF64.vectorized(), () -> "Expected tiny 2-op F64 SLP to stay scalar: " + repF64);

        long a64 = Unsafe.allocateMemory(32L);
        long b64 = Unsafe.allocateMemory(32L);
        long o64 = Unsafe.allocateMemory(32L);
        try {
            for (int i = 0; i < 4; i++) {
                Unsafe.putDouble(null, a64 + i * 8L, i + 1.5);
                Unsafe.putDouble(null, b64 + i * 8L, i * 2.0 - 1.0);
            }
            mhF64.invokeExact(a64, b64, o64);
            for (int i = 0; i < 4; i++) {
                double expected = ((i + 1.5) + (i * 2.0 - 1.0)) * 2.5;
                assertEquals(expected, Unsafe.getDouble(null, o64 + i * 8L), 1e-12);
            }
        } finally {
            Unsafe.freeMemory(a64);
            Unsafe.freeMemory(b64);
            Unsafe.freeMemory(o64);
        }

        // 8-lane I32 bitwise + arithmetic
        StringBuilder i32Ir = new StringBuilder();
        i32Ir.append("define void @vec8_i32(ptr noalias %a, ptr noalias %b, ptr noalias %out) {\nentry:\n");
        for (int i = 0; i < 8; i++) {
            i32Ir.append("  %pa").append(i).append(" = getelementptr inbounds i32, ptr %a, i64 ").append(i).append("\n");
            i32Ir.append("  %pb").append(i).append(" = getelementptr inbounds i32, ptr %b, i64 ").append(i).append("\n");
            i32Ir.append("  %po").append(i).append(" = getelementptr inbounds i32, ptr %out, i64 ").append(i).append("\n");
            i32Ir.append("  %va").append(i).append(" = load i32, ptr %pa").append(i).append(", align 4\n");
            i32Ir.append("  %vb").append(i).append(" = load i32, ptr %pb").append(i).append(", align 4\n");
            i32Ir.append("  %x").append(i).append(" = xor i32 %va").append(i).append(", %vb").append(i).append("\n");
            i32Ir.append("  %a").append(i).append(" = add i32 %x").append(i).append(", 17\n");
            i32Ir.append("  %s").append(i).append(" = mul i32 %a").append(i).append(", 3\n");
            i32Ir.append("  store i32 %s").append(i).append(", ptr %po").append(i).append(", align 4\n");
        }
        i32Ir.append("  ret void\n}\n");

        MethodHandle mhI32 = LlvmToBytecodeCompiler.compileIr(i32Ir.toString(), "vec8_i32");
        HyperLane.Report repI32 = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(repI32.vectorized(), () -> "Expected I32 SLP: " + repI32);
        assertEquals(8, repI32.lanes());

        long ai = Unsafe.allocateMemory(32L);
        long bi = Unsafe.allocateMemory(32L);
        long oi = Unsafe.allocateMemory(32L);
        try {
            for (int i = 0; i < 8; i++) {
                Unsafe.putInt(null, ai + i * 4L, i * 13 + 3);
                Unsafe.putInt(null, bi + i * 4L, i * 7 + 5);
            }
            mhI32.invokeExact(ai, bi, oi);
            for (int i = 0; i < 8; i++) {
                int expected = (((i * 13 + 3) ^ (i * 7 + 5)) + 17) * 3;
                assertEquals(expected, Unsafe.getInt(null, oi + i * 4L));
            }
        } finally {
            Unsafe.freeMemory(ai);
            Unsafe.freeMemory(bi);
            Unsafe.freeMemory(oi);
        }

        // 4-lane I64 bitwise + arithmetic
        StringBuilder i64Ir = new StringBuilder();
        i64Ir.append("define void @vec4_i64(ptr noalias %a, ptr noalias %b, ptr noalias %out) {\nentry:\n");
        for (int i = 0; i < 4; i++) {
            i64Ir.append("  %pa").append(i).append(" = getelementptr inbounds i64, ptr %a, i64 ").append(i).append("\n");
            i64Ir.append("  %pb").append(i).append(" = getelementptr inbounds i64, ptr %b, i64 ").append(i).append("\n");
            i64Ir.append("  %po").append(i).append(" = getelementptr inbounds i64, ptr %out, i64 ").append(i).append("\n");
            i64Ir.append("  %va").append(i).append(" = load i64, ptr %pa").append(i).append(", align 8\n");
            i64Ir.append("  %vb").append(i).append(" = load i64, ptr %pb").append(i).append(", align 8\n");
            i64Ir.append("  %m").append(i).append(" = and i64 %va").append(i).append(", %vb").append(i).append("\n");
            i64Ir.append("  %s").append(i).append(" = add i64 %m").append(i).append(", 100\n");
            i64Ir.append("  store i64 %s").append(i).append(", ptr %po").append(i).append(", align 8\n");
        }
        i64Ir.append("  ret void\n}\n");

        MethodHandle mhI64 = LlvmToBytecodeCompiler.compileIr(i64Ir.toString(), "vec4_i64");
        HyperLane.Report repI64 = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertFalse(repI64.vectorized(), () -> "Expected tiny 2-op I64 SLP to stay scalar: " + repI64);

        long al = Unsafe.allocateMemory(32L);
        long bl = Unsafe.allocateMemory(32L);
        long ol = Unsafe.allocateMemory(32L);
        try {
            for (int i = 0; i < 4; i++) {
                Unsafe.putLong(null, al + i * 8L, 0x1234L + i * 31L);
                Unsafe.putLong(null, bl + i * 8L, 0x0FFFL - i * 17L);
            }
            mhI64.invokeExact(al, bl, ol);
            for (int i = 0; i < 4; i++) {
                long expected = ((0x1234L + i * 31L) & (0x0FFFL - i * 17L)) + 100L;
                assertEquals(expected, Unsafe.getLong(null, ol + i * 8L));
            }
        } finally {
            Unsafe.freeMemory(al);
            Unsafe.freeMemory(bl);
            Unsafe.freeMemory(ol);
        }
    }

    @Test
    void rejectsNonIsomorphicAndCyclicDependencies() throws Throwable {
        String nonIso = """
                define void @non_iso(ptr noalias %a, ptr noalias %b, ptr noalias %out) {
                entry:
                  %a0 = load float, ptr %a, align 4
                  %pa1 = getelementptr inbounds float, ptr %a, i64 1
                  %a1 = load float, ptr %pa1, align 4
                  %pa2 = getelementptr inbounds float, ptr %a, i64 2
                  %a2 = load float, ptr %pa2, align 4
                  %pa3 = getelementptr inbounds float, ptr %a, i64 3
                  %a3 = load float, ptr %pa3, align 4

                  %b0 = load float, ptr %b, align 4
                  %pb1 = getelementptr inbounds float, ptr %b, i64 1
                  %b1 = load float, ptr %pb1, align 4
                  %pb2 = getelementptr inbounds float, ptr %b, i64 2
                  %b2 = load float, ptr %pb2, align 4
                  %pb3 = getelementptr inbounds float, ptr %b, i64 3
                  %b3 = load float, ptr %pb3, align 4

                  %r0 = fadd float %a0, %b0
                  %r1 = fsub float %a1, %b1
                  %r2 = fmul float %a2, %b2
                  %r3 = fadd float %a3, %b3

                  store float %r0, ptr %out, align 4
                  %po1 = getelementptr inbounds float, ptr %out, i64 1
                  store float %r1, ptr %po1, align 4
                  %po2 = getelementptr inbounds float, ptr %out, i64 2
                  store float %r2, ptr %po2, align 4
                  %po3 = getelementptr inbounds float, ptr %out, i64 3
                  store float %r3, ptr %po3, align 4
                  ret void
                }
                """;
        MethodHandle mhNonIso = LlvmToBytecodeCompiler.compileIr(nonIso, "non_iso");
        HyperLane.Report repNonIso = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertFalse(repNonIso.vectorized(), () -> "Expected rejection for non-isomorphic ops: " + repNonIso);

        long a = Unsafe.allocateMemory(16L);
        long b = Unsafe.allocateMemory(16L);
        long out = Unsafe.allocateMemory(16L);
        try {
            float[] af = {2f, 5f, 3f, 7f};
            float[] bf = {1f, 2f, 4f, 6f};
            for (int i = 0; i < 4; i++) {
                Unsafe.putFloat(null, a + i * 4L, af[i]);
                Unsafe.putFloat(null, b + i * 4L, bf[i]);
            }
            mhNonIso.invokeExact(a, b, out);
            assertEquals(3f, Unsafe.getFloat(null, out + 0L), 1e-5f);
            assertEquals(3f, Unsafe.getFloat(null, out + 4L), 1e-5f);
            assertEquals(12f, Unsafe.getFloat(null, out + 8L), 1e-5f);
            assertEquals(13f, Unsafe.getFloat(null, out + 12L), 1e-5f);
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
        }

        String cyclic = """
                define void @intra_dep(ptr noalias %a, ptr noalias %out) {
                entry:
                  %a0 = load float, ptr %a, align 4
                  %pa1 = getelementptr inbounds float, ptr %a, i64 1
                  %a1 = load float, ptr %pa1, align 4
                  %pa2 = getelementptr inbounds float, ptr %a, i64 2
                  %a2 = load float, ptr %pa2, align 4
                  %pa3 = getelementptr inbounds float, ptr %a, i64 3
                  %a3 = load float, ptr %pa3, align 4

                  %r0 = fadd float %a0, 1.0
                  %r1 = fadd float %r0, %a1
                  %r2 = fadd float %r1, %a2
                  %r3 = fadd float %r2, %a3

                  store float %r0, ptr %out, align 4
                  %po1 = getelementptr inbounds float, ptr %out, i64 1
                  store float %r1, ptr %po1, align 4
                  %po2 = getelementptr inbounds float, ptr %out, i64 2
                  store float %r2, ptr %po2, align 4
                  %po3 = getelementptr inbounds float, ptr %out, i64 3
                  store float %r3, ptr %po3, align 4
                  ret void
                }
                """;
        MethodHandle mhDep = LlvmToBytecodeCompiler.compileIr(cyclic, "intra_dep");
        HyperLane.Report repDep = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertFalse(repDep.vectorized(), () -> "Expected rejection for intra-pack dependency: " + repDep);

        long ad = Unsafe.allocateMemory(16L);
        long od = Unsafe.allocateMemory(16L);
        try {
            for (int i = 0; i < 4; i++) {
                Unsafe.putFloat(null, ad + i * 4L, i + 1f);
            }
            mhDep.invokeExact(ad, od);
            assertEquals(2f, Unsafe.getFloat(null, od + 0L), 1e-5f);
            assertEquals(4f, Unsafe.getFloat(null, od + 4L), 1e-5f);
            assertEquals(7f, Unsafe.getFloat(null, od + 8L), 1e-5f);
            assertEquals(11f, Unsafe.getFloat(null, od + 12L), 1e-5f);
        } finally {
            Unsafe.freeMemory(ad);
            Unsafe.freeMemory(od);
        }
    }

    @Test
    void rejectsTwoLaneBlock() throws Throwable {
        String twoLane = """
                define void @pair_add(ptr noalias %a, ptr noalias %b, ptr noalias %out) {
                entry:
                  %a0 = load float, ptr %a, align 4
                  %pa1 = getelementptr inbounds float, ptr %a, i64 1
                  %a1 = load float, ptr %pa1, align 4
                  %b0 = load float, ptr %b, align 4
                  %pb1 = getelementptr inbounds float, ptr %b, i64 1
                  %b1 = load float, ptr %pb1, align 4
                  %r0 = fadd float %a0, %b0
                  %r1 = fadd float %a1, %b1
                  store float %r0, ptr %out, align 4
                  %po1 = getelementptr inbounds float, ptr %out, i64 1
                  store float %r1, ptr %po1, align 4
                  ret void
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(twoLane, "pair_add");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertFalse(report.vectorized(), () -> "Expected 2-lane tree to stay scalar: " + report);

        long a = Unsafe.allocateMemory(8L);
        long b = Unsafe.allocateMemory(8L);
        long out = Unsafe.allocateMemory(8L);
        try {
            Unsafe.putFloat(null, a, 1.5f);
            Unsafe.putFloat(null, a + 4L, 2.5f);
            Unsafe.putFloat(null, b, 3.0f);
            Unsafe.putFloat(null, b + 4L, 4.0f);
            mh.invokeExact(a, b, out);
            assertEquals(4.5f, Unsafe.getFloat(null, out), 1e-5f);
            assertEquals(6.5f, Unsafe.getFloat(null, out + 4L), 1e-5f);
        } finally {
            Unsafe.freeMemory(a);
            Unsafe.freeMemory(b);
            Unsafe.freeMemory(out);
        }
    }

    @Test
    void evaluateSlpBlockCostModel() {
        assertFalse(intrinsic.eval.ProfitabilityModel.evaluateSlpBlock(
                intrinsic.eval.ProfitabilityModel.ElementClass.F32, 4, 1, 4, 4, 0));
        assertFalse(intrinsic.eval.ProfitabilityModel.evaluateSlpBlock(
                intrinsic.eval.ProfitabilityModel.ElementClass.F32, 4, 1, 3, 0, 0));
        assertTrue(intrinsic.eval.ProfitabilityModel.evaluateSlpBlock(
                intrinsic.eval.ProfitabilityModel.ElementClass.F32, 8, 1, 4, 0, 0));
        assertTrue(intrinsic.eval.ProfitabilityModel.evaluateSlpBlock(
                intrinsic.eval.ProfitabilityModel.ElementClass.F32, 8, 2, 3, 0, 1));
    }
}

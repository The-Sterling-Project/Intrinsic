package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.Store;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Mem2RegPassTest {

    @Test
    void rawO0SumLoopPromotedAndVectorized() throws Throwable {
        String ir = """
                define float @sum_o0(ptr noalias %a, i32 %n) {
                entry:
                  %a.addr = alloca ptr, align 8
                  %n.addr = alloca i32, align 4
                  %sum.addr = alloca float, align 4
                  %i.addr = alloca i32, align 4
                  %tmp.addr = alloca float, align 4
                  store ptr %a, ptr %a.addr, align 8
                  store i32 %n, ptr %n.addr, align 4
                  store float 0.0, ptr %sum.addr, align 4
                  store i32 0, ptr %i.addr, align 4
                  %n.guard = load i32, ptr %n.addr, align 4
                  %has = icmp sgt i32 %n.guard, 0
                  br i1 %has, label %for.body, label %for.end

                for.body:
                  %base = load ptr, ptr %a.addr, align 8
                  %i1 = load i32, ptr %i.addr, align 4
                  %idx = sext i32 %i1 to i64
                  %gep = getelementptr inbounds float, ptr %base, i64 %idx
                  %val = load float, ptr %gep, align 4
                  store float %val, ptr %tmp.addr, align 4
                  %t = load float, ptr %tmp.addr, align 4
                  %s = load float, ptr %sum.addr, align 4
                  %add = fadd fast float %s, %t
                  store float %add, ptr %sum.addr, align 4
                  %inc = add nsw i32 %i1, 1
                  store i32 %inc, ptr %i.addr, align 4
                  %n0 = load i32, ptr %n.addr, align 4
                  %cmp = icmp slt i32 %inc, %n0
                  br i1 %cmp, label %for.body, label %for.end

                for.end:
                  %res = load float, ptr %sum.addr, align 4
                  ret float %res
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        assertEquals(5, countAllocas(parsed));

        IrFunction opt = LlvmIrOptimizer.optimize(parsed);
        assertEquals(0, countAllocas(opt));
        assertEquals(0, countStores(opt));
        assertTrue(countPhis(opt) >= 2, "Expected SSA phi nodes for promoted induction variable and accumulator");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "sum_o0");
        HyperLane.Report report = LlvmToBytecodeCompiler.lastHyperLaneReport();
        assertTrue(report.vectorized(), "Expected HyperLane to vectorize promoted O0 loop, got: " + report);

        int n = 1024;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(ValueLayout.JAVA_FLOAT, n);
            float expected = 0.0f;
            for (int i = 0; i < n; i++) {
                float v = (i % 13) * 0.5f;
                seg.setAtIndex(ValueLayout.JAVA_FLOAT, i, v);
                expected += v;
            }
            float actual = (float) mh.invokeExact(seg.address(), n);
            assertEquals(expected, actual, 1e-2f);
        }
    }

    @Test
    void sroaSplitsLocalArrayVec3ToRegisters() throws Throwable {
        String ir = """
                define float @vec3_dot_array(float %x, float %y, float %z) {
                entry:
                  %v = alloca [3 x float], align 4
                  %p0 = getelementptr inbounds [3 x float], ptr %v, i64 0, i64 0
                  store float %x, ptr %p0, align 4
                  %p1 = getelementptr inbounds [3 x float], ptr %v, i64 0, i64 1
                  store float %y, ptr %p1, align 4
                  %p2 = getelementptr inbounds [3 x float], ptr %v, i64 0, i64 2
                  store float %z, ptr %p2, align 4
                  %l0 = load float, ptr %p0, align 4
                  %l1 = load float, ptr %p1, align 4
                  %l2 = load float, ptr %p2, align 4
                  %m0 = fmul float %l0, %l0
                  %m1 = fmul float %l1, %l1
                  %m2 = fmul float %l2, %l2
                  %s0 = fadd float %m0, %m1
                  %s1 = fadd float %s0, %m2
                  ret float %s1
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(0, countAllocas(opt));
        assertEquals(0, countLoads(opt));
        assertEquals(0, countStores(opt));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "vec3_dot_array");
        assertEquals(14.0f, (float) mh.invokeExact(1.0f, 2.0f, 3.0f), 1e-6f);
    }

    @Test
    void sroaSplitsLocalStructVec3ToRegisters() throws Throwable {
        String ir = """
                %struct.Vec3 = type { float, float, float }

                define float @vec3_dot_struct(float %x, float %y, float %z) {
                entry:
                  %v = alloca %struct.Vec3, align 4
                  call void @llvm.lifetime.start.p0(i64 12, ptr %v)
                  %px = getelementptr inbounds %struct.Vec3, ptr %v, i32 0, i32 0
                  store float %x, ptr %px, align 4
                  %py = getelementptr inbounds %struct.Vec3, ptr %v, i32 0, i32 1
                  store float %y, ptr %py, align 4
                  %pz = getelementptr inbounds %struct.Vec3, ptr %v, i32 0, i32 2
                  store float %z, ptr %pz, align 4
                  %lx = load float, ptr %px, align 4
                  %ly = load float, ptr %py, align 4
                  %lz = load float, ptr %pz, align 4
                  call void @llvm.lifetime.end.p0(i64 12, ptr %v)
                  %xy = fmul float %lx, %ly
                  %res = fadd float %xy, %lz
                  ret float %res
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(0, countAllocas(opt));
        assertEquals(0, countLoads(opt));
        assertEquals(0, countStores(opt));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "vec3_dot_struct");
        assertEquals(11.0f, (float) mh.invokeExact(2.0f, 3.0f, 5.0f), 1e-6f);
    }

    @Test
    void sroaSplitsAnonStructLiteralToRegisters() throws Throwable {
        String ir = """
                define float @vec3_anon(float %a, float %b, float %c) {
                entry:
                  %v = alloca { float, float, float }, align 4
                  %p0 = getelementptr inbounds { float, float, float }, ptr %v, i32 0, i32 0
                  store float %a, ptr %p0, align 4
                  %p1 = getelementptr inbounds { float, float, float }, ptr %v, i32 0, i32 1
                  store float %b, ptr %p1, align 4
                  %p2 = getelementptr inbounds { float, float, float }, ptr %v, i32 0, i32 2
                  store float %c, ptr %p2, align 4
                  %l0 = load float, ptr %p0, align 4
                  %l1 = load float, ptr %p1, align 4
                  %l2 = load float, ptr %p2, align 4
                  %s = fadd float %l0, %l1
                  %t = fadd float %s, %l2
                  ret float %t
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(0, countAllocas(opt));
        assertEquals(0, countLoads(opt));
        assertEquals(0, countStores(opt));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "vec3_anon");
        assertEquals(9.5f, (float) mh.invokeExact(1.5f, 3.0f, 5.0f), 1e-6f);
    }

    @Test
    void diamondIfElsePlacesPhiAtMerge() throws Throwable {
        String ir = """
                define i32 @diamond(i32 %x) {
                entry:
                  %res = alloca i32, align 4
                  %cmp = icmp sgt i32 %x, 0
                  br i1 %cmp, label %then, label %else

                then:
                  %pos = add i32 %x, 10
                  store i32 %pos, ptr %res, align 4
                  br label %merge

                else:
                  %neg = sub i32 0, %x
                  store i32 %neg, ptr %res, align 4
                  br label %merge

                merge:
                  %out = load i32, ptr %res, align 4
                  ret i32 %out
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(0, countAllocas(opt));
        assertEquals(0, countLoads(opt));
        assertEquals(0, countStores(opt));
        assertTrue(countPhis(opt) >= 1, "Expected phi node at merge block");

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "diamond");
        assertEquals(15, (int) mh.invokeExact(5));
        assertEquals(7, (int) mh.invokeExact(-7));
        assertEquals(0, (int) mh.invokeExact(0));
    }

    @Test
    void smallStructMemsetAndMemcpyScalarizedAndPromoted() throws Throwable {
        String ir = """
                define float @struct_copy_zero(float %x, float %y) {
                entry:
                  %a = alloca [3 x float], align 4
                  %b = alloca [3 x float], align 4
                  call void @llvm.memset.p0.i64(ptr %a, i8 0, i64 12, i1 false)
                  %a0 = getelementptr inbounds [3 x float], ptr %a, i64 0, i64 0
                  store float %x, ptr %a0, align 4
                  %a1 = getelementptr inbounds [3 x float], ptr %a, i64 0, i64 1
                  store float %y, ptr %a1, align 4
                  call void @llvm.memcpy.p0.p0.i64(ptr %b, ptr %a, i64 12, i1 false)
                  %b0 = getelementptr inbounds [3 x float], ptr %b, i64 0, i64 0
                  %b1 = getelementptr inbounds [3 x float], ptr %b, i64 0, i64 1
                  %b2 = getelementptr inbounds [3 x float], ptr %b, i64 0, i64 2
                  %v0 = load float, ptr %b0, align 4
                  %v1 = load float, ptr %b1, align 4
                  %v2 = load float, ptr %b2, align 4
                  %s0 = fadd float %v0, %v1
                  %s1 = fadd float %s0, %v2
                  ret float %s1
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(0, countAllocas(opt));
        assertEquals(0, countLoads(opt));
        assertEquals(0, countStores(opt));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "struct_copy_zero");
        assertEquals(7.5f, (float) mh.invokeExact(2.5f, 5.0f), 1e-6f);
    }

    @Test
    void smallOverlappingMemmoveScalarized() throws Throwable {
        String ir = """
                define i32 @local_memmove(i32 %a, i32 %b, i32 %c) {
                entry:
                  %arr = alloca [4 x i32], align 4
                  %p0 = getelementptr inbounds [4 x i32], ptr %arr, i64 0, i64 0
                  %p1 = getelementptr inbounds [4 x i32], ptr %arr, i64 0, i64 1
                  %p2 = getelementptr inbounds [4 x i32], ptr %arr, i64 0, i64 2
                  store i32 %a, ptr %p0, align 4
                  store i32 %b, ptr %p1, align 4
                  store i32 %c, ptr %p2, align 4
                  call void @llvm.memmove.p0.p0.i64(ptr %p1, ptr %p0, i64 12, i1 false)
                  %r1 = load i32, ptr %p1, align 4
                  %r2 = load i32, ptr %p2, align 4
                  %s = add i32 %r1, %r2
                  ret i32 %s
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(0, countAllocas(opt));
        assertEquals(0, countLoads(opt));
        assertEquals(0, countStores(opt));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "local_memmove");
        assertEquals(30, (int) mh.invokeExact(10, 20, 30));
    }

    @Test
    void bulkMemcpyMemmoveMemsetLoweredToUnsafe() throws Throwable {
        String ir = """
                define void @bulk_ops(ptr %dst, ptr %src, i64 %len) {
                entry:
                  call void @llvm.memcpy.p0.p0.i64(ptr %dst, ptr %src, i64 %len, i1 false)
                  ret void
                }

                define void @bulk_fill(ptr %dst, i8 %val, i64 %len) {
                entry:
                  call void @llvm.memset.p0.i64(ptr %dst, i8 %val, i64 %len, i1 false)
                  ret void
                }

                define void @bulk_move(ptr %dst, ptr %src, i64 %len) {
                entry:
                  call void @llvm.memmove.p0.p0.i64(ptr %dst, ptr %src, i64 %len, i1 false)
                  ret void
                }
                """;
        MethodHandle copyMh = LlvmToBytecodeCompiler.compileIr(ir, "bulk_ops");
        MethodHandle fillMh = LlvmToBytecodeCompiler.compileIr(ir, "bulk_fill");
        MethodHandle moveMh = LlvmToBytecodeCompiler.compileIr(ir, "bulk_move");

        try (Arena arena = Arena.ofConfined()) {
            MemorySegment src = arena.allocate(64);
            MemorySegment dst = arena.allocate(64);
            for (int i = 0; i < 64; i++) {
                src.set(ValueLayout.JAVA_BYTE, i, (byte) (i + 1));
            }
            copyMh.invokeExact(dst.address(), src.address(), 64L);
            for (int i = 0; i < 64; i++) {
                assertEquals((byte) (i + 1), dst.get(ValueLayout.JAVA_BYTE, i));
            }

            // Overlapping forward shift
            moveMh.invokeExact(dst.address() + 8, dst.address(), 32L);
            for (int i = 0; i < 32; i++) {
                assertEquals((byte) (i + 1), dst.get(ValueLayout.JAVA_BYTE, i + 8));
            }

            fillMh.invokeExact(dst.address(), (int) 0x5A, 64L);
            for (int i = 0; i < 64; i++) {
                assertEquals((byte) 0x5A, dst.get(ValueLayout.JAVA_BYTE, i));
            }
        }
    }

    @Test
    void inlineConstExprsAndFreezeHandled() throws Throwable {
        String ir = """
                define i32 @const_expr_test(ptr %base) {
                entry:
                  %v = load i32, ptr getelementptr inbounds (i32, ptr %base, i64 2), align 4
                  %fr = freeze i32 %v
                  %addr = ptrtoint ptr getelementptr inbounds (i8, ptr %base, i64 8) to i64
                  %p2 = inttoptr i64 %addr to ptr
                  %v2 = load i32, ptr %p2, align 4
                  %sum = add i32 %fr, %v2
                  ret i32 %sum
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "const_expr_test");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment seg = arena.allocate(ValueLayout.JAVA_INT, 4);
            seg.setAtIndex(ValueLayout.JAVA_INT, 2, 21);
            assertEquals(42, (int) mh.invokeExact(seg.address()));
        }
    }

    @Test
    void lifetimeMarkersAndReadBeforeStore() throws Throwable {
        String ir = """
                define i32 @read_uninit() {
                entry:
                  %slot = alloca i32, align 4
                  call void @llvm.lifetime.start.p0(i64 4, ptr %slot)
                  %v = load i32, ptr %slot, align 4
                  call void @llvm.lifetime.end.p0(i64 4, ptr %slot)
                  ret i32 %v
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(0, countAllocas(opt));
        assertEquals(0, countLoads(opt));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "read_uninit");
        assertEquals(0, (int) mh.invokeExact());
    }

    private static int countAllocas(IrFunction fn) {
        int n = 0;
        for (IrBlock b : fn.blocks()) {
            for (IrInst i : b.instructions()) if (i instanceof Alloca) n++;
        }
        return n;
    }

    private static int countLoads(IrFunction fn) {
        int n = 0;
        for (IrBlock b : fn.blocks()) {
            for (IrInst i : b.instructions()) if (i instanceof Load) n++;
        }
        return n;
    }

    private static int countStores(IrFunction fn) {
        int n = 0;
        for (IrBlock b : fn.blocks()) {
            for (IrInst i : b.instructions()) if (i instanceof Store) n++;
        }
        return n;
    }

    private static int countPhis(IrFunction fn) {
        int n = 0;
        for (IrBlock b : fn.blocks()) n += b.phis().size();
        return n;
    }
}

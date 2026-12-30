package intrinsic.llvm.pass;

import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.Call;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIrParser;
import intrinsic.llvm.LlvmIrOptimizer;
import intrinsic.llvm.LlvmToBytecodeCompiler;
import java.lang.invoke.MethodHandle;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SroaPassTest {

    @Test
    void splitsAggregateAllocaAndPromotesWithLifetimeAndOffsetZero() throws Throwable {
        String ir = """
                %struct.Pair = type { i32, i32 }

                define i32 @f(i32 %a, i32 %b) {
                entry:
                  %p = alloca %struct.Pair, align 4
                  call void @llvm.lifetime.start.p0(i64 8, ptr %p)
                  %p0 = getelementptr inbounds %struct.Pair, ptr %p, i32 0, i32 0
                  %p1 = getelementptr inbounds %struct.Pair, ptr %p, i32 0, i32 1
                  store i32 %a, ptr %p0, align 4
                  store i32 %b, ptr %p1, align 4
                  %x = load i32, ptr %p0, align 4
                  %y = load i32, ptr %p, align 4
                  call void @llvm.lifetime.end.p0(i64 8, ptr %p)
                  %sum = add i32 %x, %y
                  ret i32 %sum
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(0, countAllocas(opt));
        assertEquals(0, countLoads(opt));
        assertEquals(0, countStores(opt));
        assertFalse(containsLifetimeCall(opt));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(10, (int) mh.invokeExact(5, 7));
    }

    @Test
    void splitsFixedArrayAllocaAndPromotes() throws Throwable {
        String ir = """
                define float @f(float %x, float %y, float %z) {
                entry:
                  %arr = alloca [3 x float], align 4
                  %p0 = getelementptr inbounds [3 x float], ptr %arr, i64 0, i64 0
                  %p1 = getelementptr inbounds [3 x float], ptr %arr, i64 0, i64 1
                  %p2 = getelementptr inbounds [3 x float], ptr %arr, i64 0, i64 2
                  store float %x, ptr %p0, align 4
                  store float %y, ptr %p1, align 4
                  store float %z, ptr %p2, align 4
                  %a = load float, ptr %p0, align 4
                  %b = load float, ptr %p1, align 4
                  %c = load float, ptr %p2, align 4
                  %s0 = fadd float %a, %b
                  %s1 = fadd float %s0, %c
                  ret float %s1
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(0, countAllocas(opt));
        assertEquals(0, countLoads(opt));
        assertEquals(0, countStores(opt));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(9.5f, (float) mh.invokeExact(1.5f, 3.0f, 5.0f), 1e-6f);
    }

    @Test
    void bailsOutWhenAggregatePointerEscapesToCall() {
        String ir = """
                %struct.Pair = type { i32, i32 }
                declare void @sink(ptr)

                define i32 @f(i32 %a) {
                entry:
                  %p = alloca %struct.Pair, align 4
                  %p0 = getelementptr inbounds %struct.Pair, ptr %p, i32 0, i32 0
                  store i32 %a, ptr %p0, align 4
                  call void @sink(ptr %p)
                  %v = load i32, ptr %p0, align 4
                  ret i32 %v
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertTrue(countAllocas(opt) >= 1);
    }

    @Test
    void bailsOutWhenAggregatePointerStoredToMemory() {
        String ir = """
                %struct.Pair = type { i32, i32 }

                define i32 @f(i32 %a, ptr %out) {
                entry:
                  %p = alloca %struct.Pair, align 4
                  %p0 = getelementptr inbounds %struct.Pair, ptr %p, i32 0, i32 0
                  store i32 %a, ptr %p0, align 4
                  store ptr %p, ptr %out, align 8
                  %v = load i32, ptr %p0, align 4
                  ret i32 %v
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertTrue(countAllocas(opt) >= 1);
    }

    @Test
    void bailsOutWhenIndexedDynamically() {
        String ir = """
                define i32 @f(i32 %idx) {
                entry:
                  %arr = alloca [4 x i32], align 4
                  %p0 = getelementptr inbounds [4 x i32], ptr %arr, i64 0, i64 0
                  %p1 = getelementptr inbounds [4 x i32], ptr %arr, i64 0, i64 1
                  store i32 10, ptr %p0, align 4
                  store i32 20, ptr %p1, align 4
                  %dyn = getelementptr inbounds [4 x i32], ptr %arr, i64 0, i32 %idx
                  %v = load i32, ptr %dyn, align 4
                  ret i32 %v
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertTrue(countAllocas(opt) >= 1);
    }

    private static int countAllocas(IrFunction fn) {
        int n = 0;
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Alloca) n++;
            }
        }
        return n;
    }

    private static int countLoads(IrFunction fn) {
        int n = 0;
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Load) n++;
            }
        }
        return n;
    }

    private static int countStores(IrFunction fn) {
        int n = 0;
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Store) n++;
            }
        }
        return n;
    }

    private static boolean containsLifetimeCall(IrFunction fn) {
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Call c) {
                    String name = c.callee().startsWith("@") ? c.callee().substring(1) : c.callee();
                    if (name.startsWith("llvm.lifetime.")) return true;
                }
            }
        }
        return false;
    }
}

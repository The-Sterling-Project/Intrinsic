package intrinsic.llvm.pass;

import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIrParser;
import intrinsic.llvm.LlvmIrOptimizer;
import intrinsic.llvm.LlvmToBytecodeCompiler;
import java.lang.invoke.MethodHandle;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DseAndStoreForwardPassTest {

    @Test
    void forwardsStoreToLoadAndLoadToLoad() throws Throwable {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  %p = alloca i32, align 4
                  store i32 %x, ptr %p, align 4
                  %a = load i32, ptr %p, align 4
                  %b = load i32, ptr %p, align 4
                  %sum = add i32 %a, %b
                  ret i32 %sum
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(0, countLoads(opt));
        assertEquals(0, countStores(opt));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(14, (int) mh.invokeExact(7));
    }

    @Test
    void bailsOutOnAliasingDifferentTypeVolatileAndNonPureCall() {
        String ir = """
                declare void @clobber(ptr)

                define i32 @f(ptr %p, ptr %q, i32 %x) {
                entry:
                  store i32 %x, ptr %p, align 4
                  store i32 99, ptr %q, align 4
                  %a = load i32, ptr %p, align 4
                  %b = load volatile i32, ptr %p, align 4
                  %c = load i32, ptr %p, align 4
                  call void @clobber(ptr %p)
                  %d = load i32, ptr %p, align 4
                  %s1 = add i32 %a, %b
                  %s2 = add i32 %s1, %c
                  %s3 = add i32 %s2, %d
                  ret i32 %s3
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        // aliasing store through unknown %q may alias %p, volatile load must remain, and call clobbers
        assertTrue(countLoads(opt) >= 3);
    }

    @Test
    void eliminatesOverwrittenAndExitDeadStores() {
        String ir = """
                define void @f(ptr %out) {
                entry:
                  %p = alloca i32, align 4
                  store i32 1, ptr %p, align 4
                  store i32 2, ptr %p, align 4
                  %v = load i32, ptr %p, align 4
                  store i32 %v, ptr %out, align 4
                  store i32 3, ptr %p, align 4
                  ret void
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        // first store overwritten before read, last store is exit-dead to local non-escaping alloca
        assertEquals(0, countStoresToAllocaNamed(opt, "%p"));
        assertEquals(1, countStores(opt)); // only store to %out remains
    }

    @Test
    void keepsStoreWhenPartialOffsetLoadReadsIt() throws Throwable {
        String ir = """
                define i8 @f() {
                entry:
                  %p = alloca i32, align 4
                  store i32 65536, ptr %p, align 4
                  %p2 = getelementptr inbounds i8, ptr %p, i64 2
                  %b = load i8, ptr %p2, align 1
                  ret i8 %b
                }
                """;
        IrFunction parsed = LlvmIrParser.parse(ir).functions().get(0);
        IrPassContext ctx = new IrPassContext(new java.util.HashMap<>(), List.of());
        List<IrBlock> out = new DseAndStoreForwardPass().run(parsed.blocks(), ctx);
        IrFunction afterDse = new IrFunction(parsed.name(), parsed.returnType(), parsed.params(), out);
        boolean hasI32Store = false;
        for (IrBlock b : afterDse.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Store st && st.type() == intrinsic.llvm.LlvmIr.IrType.I32) hasI32Store = true;
            }
        }
        assertTrue(hasI32Store);

        String execIr = """
                define i8 @f(ptr %p) {
                entry:
                  store i32 65536, ptr %p, align 4
                  %p2 = getelementptr inbounds i8, ptr %p, i64 2
                  %b = load i8, ptr %p2, align 1
                  ret i8 %b
                }
                """;
        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(execIr, "f");
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            java.lang.foreign.MemorySegment mem = arena.allocate(4);
            int r = (int) mh.invokeExact(mem.address());
            assertEquals((byte) 1, (byte) r);
        }
    }

    @Test
    void endToEndExecutionAccuracy() throws Throwable {
        String ir = """
                define i32 @f(i32 %x, i32 %y) {
                entry:
                  %p = alloca i32, align 4
                  %q = alloca i32, align 4
                  store i32 %x, ptr %p, align 4
                  store i32 %y, ptr %q, align 4
                  %a = load i32, ptr %p, align 4
                  %b = load i32, ptr %q, align 4
                  %c = load i32, ptr %p, align 4
                  %sum = add i32 %a, %b
                  %sum2 = add i32 %sum, %c
                  store i32 999, ptr %p, align 4
                  ret i32 %sum2
                }
                """;
        IrFunction opt = LlvmIrOptimizer.optimize(LlvmIrParser.parse(ir).functions().get(0));
        assertEquals(0, countAllocas(opt));
        assertEquals(0, countLoads(opt));
        assertEquals(0, countStores(opt));

        MethodHandle mh = LlvmToBytecodeCompiler.compileIr(ir, "f");
        assertEquals(19, (int) mh.invokeExact(7, 5));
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

    private static int countAllocas(IrFunction fn) {
        int n = 0;
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof intrinsic.llvm.LlvmIr.Alloca) n++;
            }
        }
        return n;
    }

    private static int countStoresToAllocaNamed(IrFunction fn, String allocaName) {
        int n = 0;
        for (IrBlock b : fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Store st && st.addr() instanceof intrinsic.llvm.LlvmIr.Var v && v.name().equals(allocaName)) {
                    n++;
                }
            }
        }
        return n;
    }
}

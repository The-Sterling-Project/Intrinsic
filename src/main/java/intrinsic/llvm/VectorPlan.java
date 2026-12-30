package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrType;
import java.util.List;

public record VectorPlan(
        String pattern,
        IrType elementType,
        int lanes,
        Kind kind,
        int countParamIndex,
        int outParamIndex,
        List<Integer> inputParamIndices,
        int scalarParamIndex,
        boolean needsAliasCheck,
        List<Stream> streams
) {
    public enum Kind {
        SUM,
        DOT,
        AXPY,
        BINARY
    }

    public record Stream(int paramIndex, long baseOffsetBytes, boolean heapArray, String arrayDescriptor) {}

    public boolean needsAliasCheck() {
        return needsAliasCheck;
    }

    public boolean hasHeapArrayParams() {
        for (Stream s : streams) {
            if (s.heapArray) return true;
        }
        return false;
    }

    public static Stream streamFor(IrFunction fn, int paramIndex) {
        IrParam p = fn.params().get(paramIndex);
        long base = 0L;
        String desc = p.heapArrayClassName();
        if (p.isHeapArray()) {
            base = arrayBaseOffsetBytes(desc);
        }
        // for pointer params, base offset includes any constant gep offset is handled by caller via plan
        return new Stream(paramIndex, base, p.isHeapArray(), desc);
    }

    public static long arrayBaseOffsetBytes(String arrayDescriptor) {
        if (arrayDescriptor == null) return 0L;
        return switch (arrayDescriptor) {
            case "[Z" -> (long) jdk.internal.misc.Unsafe.ARRAY_BOOLEAN_BASE_OFFSET;
            case "[B" -> (long) jdk.internal.misc.Unsafe.ARRAY_BYTE_BASE_OFFSET;
            case "[S" -> (long) jdk.internal.misc.Unsafe.ARRAY_SHORT_BASE_OFFSET;
            case "[C" -> (long) jdk.internal.misc.Unsafe.ARRAY_CHAR_BASE_OFFSET;
            case "[I" -> (long) jdk.internal.misc.Unsafe.ARRAY_INT_BASE_OFFSET;
            case "[J" -> (long) jdk.internal.misc.Unsafe.ARRAY_LONG_BASE_OFFSET;
            case "[F" -> (long) jdk.internal.misc.Unsafe.ARRAY_FLOAT_BASE_OFFSET;
            case "[D" -> (long) jdk.internal.misc.Unsafe.ARRAY_DOUBLE_BASE_OFFSET;
            default -> 0L;
        };
    }
}

package intrinsic.llvm;

import java.util.List;
import java.util.Objects;

public final class LlvmIr {
    private LlvmIr() {
    }

    public enum IrType {
        VOID(0, 0, false, false),
        I1(1, 1, true, false),
        I8(1, 8, true, false),
        I16(2, 16, true, false),
        I32(4, 32, true, false),
        I64(8, 64, true, true),
        F32(4, 32, false, false),
        F64(8, 64, false, true),
        PTR(8, 64, true, true);

        public final int byteSize;
        public final int bitWidth;
        public final boolean isIntLike;
        public final boolean isCategory2;

        IrType(int byteSize, int bitWidth, boolean isIntLike, boolean isCategory2) {
            this.byteSize = byteSize;
            this.bitWidth = bitWidth;
            this.isIntLike = isIntLike;
            this.isCategory2 = isCategory2;
        }

        public int slotCount() {
            return isCategory2 ? 2 : 1;
        }

        public boolean isFloat() {
            return this == F32 || this == F64;
        }

        public boolean isNarrowInt() {
            return this == I1 || this == I8 || this == I16;
        }

        public boolean isWideInt() {
            return this == I64 || this == PTR;
        }

        public long unsignedMask() {
            return switch (this) {
                case I1 -> 0x1L;
                case I8 -> 0xFFL;
                case I16 -> 0xFFFFL;
                case I32 -> 0xFFFF_FFFFL;
                default -> -1L;
            };
        }

        public long narrowSigned(long v) {
            return switch (this) {
                case I1 -> ((v & 1L) == 0L) ? 0L : -1L;
                case I8 -> (byte) v;
                case I16 -> (short) v;
                case I32 -> (int) v;
                default -> v;
            };
        }

        public long narrowUnsigned(long v) {
            return switch (this) {
                case I1 -> v & 1L;
                case I8 -> v & 0xFFL;
                case I16 -> v & 0xFFFFL;
                case I32 -> v & 0xFFFF_FFFFL;
                default -> v;
            };
        }

        public static IrType parse(String token) {
            return switch (token) {
                case "void" -> VOID;
                case "i1" -> I1;
                case "i8" -> I8;
                case "i16" -> I16;
                case "i32" -> I32;
                case "i64" -> I64;
                case "float" -> F32;
                case "double" -> F64;
                case "ptr" -> PTR;
                default -> throw new IllegalArgumentException("Unsupported LLVM IR type: " + token);
            };
        }
    }

    public static final class FastMath {
        public static final int NONE = 0;
        public static final int NNAN = 1;
        public static final int NINF = 1 << 1;
        public static final int NSZ = 1 << 2;
        public static final int ARCP = 1 << 3;
        public static final int CONTRACT = 1 << 4;
        public static final int AFN = 1 << 5;
        public static final int REASSOC = 1 << 6;
        public static final int FAST = NNAN | NINF | NSZ | ARCP | CONTRACT | AFN | REASSOC;

        private FastMath() {
        }

        public static boolean has(int flags, int mask) {
            return (flags & mask) == mask;
        }

        public static boolean canReassociate(int flags) {
            return (flags & REASSOC) != 0;
        }

        public static boolean canContract(int flags) {
            return (flags & CONTRACT) != 0;
        }

        public static boolean n(int flags) {
            return canReassociate(flags);
        }

        public static int parseBit(String token) {
            return switch (token) {
                case "nnan" -> NNAN;
                case "ninf" -> NINF;
                case "nsz" -> NSZ;
                case "arcp" -> ARCP;
                case "contract" -> CONTRACT;
                case "afn" -> AFN;
                case "reassoc" -> REASSOC;
                case "fast" -> FAST;
                default -> NONE;
            };
        }
    }

    public static final class OpFlags {
        public static final int NONE = 0;
        public static final int NUW = 1;
        public static final int NSW = 1 << 1;
        public static final int EXACT = 1 << 2;
        public static final int DISJOINT = 1 << 3;
        public static final int NNEG = 1 << 4;
        public static final int SAMESIGN = 1 << 5;
        public static final int INBOUNDS = 1 << 6;
        public static final int NUSW = 1 << 7;

        private OpFlags() {
        }

        public static boolean has(int flags, int mask) {
            return (flags & mask) == mask;
        }

        public static int parseBit(String token) {
            return switch (token) {
                case "nuw" -> NUW;
                case "nsw" -> NSW;
                case "exact" -> EXACT;
                case "disjoint" -> DISJOINT;
                case "nneg" -> NNEG;
                case "samesign" -> SAMESIGN;
                case "inbounds" -> INBOUNDS;
                case "nusw" -> NUSW;
                default -> NONE;
            };
        }
    }

    public enum AtomicOrdering {
        NONE,
        UNORDERED,
        MONOTONIC,
        ACQUIRE,
        RELEASE,
        ACQ_REL,
        SEQ_CST;

        public static AtomicOrdering tryParse(String token) {
            return switch (token) {
                case "unordered" -> UNORDERED;
                case "monotonic" -> MONOTONIC;
                case "acquire" -> ACQUIRE;
                case "release" -> RELEASE;
                case "acq_rel" -> ACQ_REL;
                case "seq_cst" -> SEQ_CST;
                default -> null;
            };
        }

        public static AtomicOrdering parse(String token) {
            AtomicOrdering ord = tryParse(token);
            if (ord == null) {
                throw new IllegalArgumentException("Unsupported atomic ordering: " + token);
            }
            return ord;
        }
    }

    public enum TailKind {
        NONE,
        TAIL,
        MUSTTAIL,
        NOTAIL
    }

    public sealed interface IrOperand permits Var, IntConst, FloatConst, NullPtr {
        IrType type();
    }

    public record Var(String name, IrType type) implements IrOperand {
        public Var {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(type, "type");
        }
    }

    public record IntConst(long value, IrType type) implements IrOperand {
        public IntConst {
            Objects.requireNonNull(type, "type");
        }
    }

    public record FloatConst(double value, IrType type) implements IrOperand {
        public FloatConst {
            Objects.requireNonNull(type, "type");
            if (type == IrType.F32) {
                value = (float) value;
            }
        }

        public boolean isPositiveZero() {
            return Double.doubleToRawLongBits(value) == 0L;
        }

        public boolean isNegativeZero() {
            return Double.doubleToRawLongBits(value) == Long.MIN_VALUE;
        }

        public float floatValue() {
            return (float) value;
        }
    }

    public record NullPtr() implements IrOperand {
        public static final NullPtr INSTANCE = new NullPtr();

        @Override
        public IrType type() {
            return IrType.PTR;
        }
    }

    public record IrModule(List<IrFunction> functions) {
        public IrModule {
            functions = List.copyOf(functions);
        }
    }

    public record IrFunction(String name, IrType returnType, List<IrParam> params, List<IrBlock> blocks,
                             boolean alwaysInline, boolean inlineHint, boolean noInline) {
        public IrFunction {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(returnType, "returnType");
            params = List.copyOf(params);
            blocks = List.copyOf(blocks);
        }

        public IrFunction(String name, IrType returnType, List<IrParam> params, List<IrBlock> blocks) {
            this(name, returnType, params, blocks, false, false, false);
        }
    }

    public record IrParam(IrType type, String name, boolean noalias, String heapArrayClassName) {
        public IrParam {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(name, "name");
        }

        public IrParam(IrType type, String name, boolean noalias) {
            this(type, name, noalias, null);
        }

        public IrParam(IrType type, String name) {
            this(type, name, false, null);
        }

        public boolean isHeapArray() {
            return heapArrayClassName != null;
        }
    }

    public record IrBlock(String label, List<IrPhi> phis, List<IrInst> instructions, IrTerminator terminator) {
        public IrBlock {
            Objects.requireNonNull(label, "label");
            phis = List.copyOf(phis);
            instructions = List.copyOf(instructions);
            Objects.requireNonNull(terminator, "terminator");
        }
    }

    public record IrIncoming(IrOperand value, String predLabel) {
        public IrIncoming {
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(predLabel, "predLabel");
        }
    }

    public record IrPhi(String dest, IrType type, List<IrIncoming> incomings, int fastMathFlags) {
        public IrPhi {
            Objects.requireNonNull(dest, "dest");
            Objects.requireNonNull(type, "type");
            incomings = List.copyOf(incomings);
        }

        public IrPhi(String dest, IrType type, List<IrIncoming> incomings) {
            this(dest, type, incomings, FastMath.NONE);
        }
    }

    public sealed interface IrInst permits Alloca, BinOp, FNeg, ICmp, FCmp, Cast, Select, Gep, Load, Store, Call, Freeze {}

    public record Alloca(String dest, IrType allocType, int arrayCount, int align) implements IrInst {
        public Alloca {
            Objects.requireNonNull(dest, "dest");
            Objects.requireNonNull(allocType, "allocType");
            if (arrayCount < 1) {
                throw new IllegalArgumentException("Invalid alloca array count: " + arrayCount);
            }
            validateAlign(align);
        }

        public Alloca(String dest, IrType allocType) {
            this(dest, allocType, 1, 0);
        }

        public int byteSize() {
            return Math.multiplyExact(allocType.byteSize, arrayCount);
        }
    }

    public record BinOp(String dest, String op, IrType type, IrOperand lhs, IrOperand rhs, int flags) implements IrInst {
        public BinOp {
            Objects.requireNonNull(dest, "dest");
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(lhs, "lhs");
            Objects.requireNonNull(rhs, "rhs");
        }

        public BinOp(String dest, String op, IrType type, IrOperand lhs, IrOperand rhs) {
            this(dest, op, type, lhs, rhs, 0);
        }
    }

    public record FNeg(String dest, IrType type, IrOperand operand, int fastMathFlags) implements IrInst {
        public FNeg {
            Objects.requireNonNull(dest, "dest");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(operand, "operand");
        }

        public FNeg(String dest, IrType type, IrOperand operand) {
            this(dest, type, operand, FastMath.NONE);
        }
    }

    public record ICmp(String dest, String pred, IrType type, IrOperand lhs, IrOperand rhs, int flags) implements IrInst {
        public ICmp {
            Objects.requireNonNull(dest, "dest");
            Objects.requireNonNull(pred, "pred");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(lhs, "lhs");
            Objects.requireNonNull(rhs, "rhs");
        }

        public ICmp(String dest, String pred, IrType type, IrOperand lhs, IrOperand rhs) {
            this(dest, pred, type, lhs, rhs, OpFlags.NONE);
        }
    }

    public record FCmp(String dest, String pred, IrType type, IrOperand lhs, IrOperand rhs, int fastMathFlags) implements IrInst {
        public FCmp {
            Objects.requireNonNull(dest, "dest");
            Objects.requireNonNull(pred, "pred");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(lhs, "lhs");
            Objects.requireNonNull(rhs, "rhs");
        }

        public FCmp(String dest, String pred, IrType type, IrOperand lhs, IrOperand rhs) {
            this(dest, pred, type, lhs, rhs, FastMath.NONE);
        }
    }

    public record Cast(String dest, String op, IrType srcType, IrOperand value, IrType dstType, int flags) implements IrInst {
        public Cast {
            Objects.requireNonNull(dest, "dest");
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(srcType, "srcType");
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(dstType, "dstType");
        }

        public Cast(String dest, String op, IrType srcType, IrOperand value, IrType dstType) {
            this(dest, op, srcType, value, dstType, OpFlags.NONE);
        }
    }

    public record Select(String dest, IrType type, IrOperand cond, IrOperand trueVal, IrOperand falseVal, int fastMathFlags) implements IrInst {
        public Select {
            Objects.requireNonNull(dest, "dest");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(cond, "cond");
            Objects.requireNonNull(trueVal, "trueVal");
            Objects.requireNonNull(falseVal, "falseVal");
        }

        public Select(String dest, IrType type, IrOperand cond, IrOperand trueVal, IrOperand falseVal) {
            this(dest, type, cond, trueVal, falseVal, FastMath.NONE);
        }
    }

    public record Gep(String dest, int strideBytes, IrOperand base, IrOperand index, int flags) implements IrInst {
        public Gep {
            Objects.requireNonNull(dest, "dest");
            if (strideBytes < 0) {
                throw new IllegalArgumentException("Negative GEP stride: " + strideBytes);
            }
            Objects.requireNonNull(base, "base");
            Objects.requireNonNull(index, "index");
        }

        public Gep(String dest, int strideBytes, IrOperand base, IrOperand index) {
            this(dest, strideBytes, base, index, OpFlags.NONE);
        }
    }

    public record Load(String dest, IrType type, IrOperand addr, boolean isVolatile, AtomicOrdering ordering, int align) implements IrInst {
        public Load {
            Objects.requireNonNull(dest, "dest");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(addr, "addr");
            Objects.requireNonNull(ordering, "ordering");
            validateAlign(align);
        }

        public Load(String dest, IrType type, IrOperand addr) {
            this(dest, type, addr, false, AtomicOrdering.NONE, 0);
        }

        public boolean isAtomic() {
            return ordering != AtomicOrdering.NONE;
        }

        public boolean isPlain() {
            return !isVolatile && ordering == AtomicOrdering.NONE;
        }
    }

    public record Store(IrType type, IrOperand value, IrOperand addr, boolean isVolatile, AtomicOrdering ordering, int align) implements IrInst {
        public Store {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(addr, "addr");
            Objects.requireNonNull(ordering, "ordering");
            validateAlign(align);
        }

        public Store(IrType type, IrOperand value, IrOperand addr) {
            this(type, value, addr, false, AtomicOrdering.NONE, 0);
        }

        public boolean isAtomic() {
            return ordering != AtomicOrdering.NONE;
        }

        public boolean isPlain() {
            return !isVolatile && ordering == AtomicOrdering.NONE;
        }
    }

    public record Call(String dest, IrType retType, String callee, List<IrOperand> args, int fastMathFlags, TailKind tailKind) implements IrInst {
        public Call {
            Objects.requireNonNull(retType, "retType");
            Objects.requireNonNull(callee, "callee");
            args = List.copyOf(args);
            Objects.requireNonNull(tailKind, "tailKind");
        }

        public Call(String dest, IrType retType, String callee, List<IrOperand> args) {
            this(dest, retType, callee, args, FastMath.NONE, TailKind.NONE);
        }
    }

    public record Freeze(String dest, IrType type, IrOperand value) implements IrInst {
        public Freeze {
            Objects.requireNonNull(dest, "dest");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(value, "value");
        }
    }

    public sealed interface IrTerminator permits Ret, Br, CondBr, Switch, Unreachable {}

    public record Ret(IrType type, IrOperand value) implements IrTerminator {
        public Ret {
            Objects.requireNonNull(type, "type");
        }
    }

    public record Br(String target) implements IrTerminator {
        public Br {
            Objects.requireNonNull(target, "target");
        }
    }

    public record CondBr(IrOperand cond, String trueTarget, String falseTarget) implements IrTerminator {
        public CondBr {
            Objects.requireNonNull(cond, "cond");
            Objects.requireNonNull(trueTarget, "trueTarget");
            Objects.requireNonNull(falseTarget, "falseTarget");
        }
    }

    public record SwitchCase(long value, String target) {
        public SwitchCase {
            Objects.requireNonNull(target, "target");
        }
    }

    public record Switch(IrType type, IrOperand value, String defaultTarget, List<SwitchCase> cases) implements IrTerminator {
        public Switch {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(value, "value");
            Objects.requireNonNull(defaultTarget, "defaultTarget");
            cases = List.copyOf(cases);
        }
    }

    public record Unreachable() implements IrTerminator {}

    private static void validateAlign(int align) {
        if (align < 0 || (align != 0 && (align & (align - 1)) != 0)) {
            throw new IllegalArgumentException("Invalid alignment: " + align);
        }
    }
}
package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.Alloca;
import intrinsic.llvm.LlvmIr.AtomicOrdering;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Call;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FCmp;
import intrinsic.llvm.LlvmIr.FNeg;
import intrinsic.llvm.LlvmIr.FastMath;
import intrinsic.llvm.LlvmIr.FloatConst;
import intrinsic.llvm.LlvmIr.Freeze;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrIncoming;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrPhi;
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.NullPtr;
import intrinsic.llvm.LlvmIr.OpFlags;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.TailKind;
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import java.util.List;

public final class LlvmIrPrinter {
    private LlvmIrPrinter() {
    }

    public static String print(IrFunction fn) {
        StringBuilder sb = new StringBuilder();
        sb.append("define ").append(typeName(fn.returnType())).append(" @").append(fn.name()).append("(");
        List<IrParam> params = fn.params();
        for (int i = 0; i < params.size(); i++) {
            if (i > 0) sb.append(", ");
            IrParam p = params.get(i);
            sb.append(typeName(p.type()));
            sb.append(" ").append(p.name());
        }
        sb.append(") {\n");
        for (int bi = 0; bi < fn.blocks().size(); bi++) {
            IrBlock b = fn.blocks().get(bi);
            if (bi > 0) sb.append("\n");
            sb.append(blockLabel(b.label())).append(":\n");
            for (IrPhi phi : b.phis()) {
                sb.append("  ").append(printPhi(phi)).append("\n");
            }
            for (IrInst inst : b.instructions()) {
                sb.append("  ").append(printInst(inst)).append("\n");
            }
            sb.append("  ").append(printTerm(b.terminator())).append("\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static String blockLabel(String label) {
        if (isSimpleIdent(label)) return label;
        return quoteIdent(label);
    }

    private static boolean isSimpleIdent(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '$' || c == '-';
            if (!ok) return false;
        }
        return true;
    }

    private static String quoteIdent(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '"') {
                sb.append('\\').append(c);
            } else if (c >= 32 && c < 127) {
                sb.append(c);
            } else {
                sb.append(String.format("\\%02X", (int) c));
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static String printPhi(IrPhi phi) {
        StringBuilder sb = new StringBuilder();
        sb.append(phi.dest()).append(" = phi ").append(fastMathFlags(phi.fastMathFlags()))
                .append(typeName(phi.type())).append(" ");
        for (int i = 0; i < phi.incomings().size(); i++) {
            if (i > 0) sb.append(", ");
            IrIncoming in = phi.incomings().get(i);
            sb.append("[ ").append(operandValue(in.value())).append(", %").append(blockRef(in.predLabel())).append(" ]");
        }
        return sb.toString();
    }

    private static String blockRef(String label) {
        if (isSimpleIdent(label)) return label;
        return quoteIdent(label);
    }

    private static String printInst(IrInst inst) {
        if (inst instanceof Alloca a) {
            String s = a.dest() + " = alloca " + typeName(a.allocType());
            if (a.arrayCount() != 1) {
                s += ", i32 " + a.arrayCount();
            }
            if (a.align() > 0) {
                s += ", align " + a.align();
            }
            return s;
        }
        if (inst instanceof BinOp b) {
            return b.dest() + " = " + b.op() + " " + binOpFlags(b) + typeName(b.type()) + " "
                    + operandValue(b.lhs()) + ", " + operandValue(b.rhs());
        }
        if (inst instanceof FNeg n) {
            return n.dest() + " = fneg " + fastMathFlags(n.fastMathFlags())
                    + typeName(n.type()) + " " + operandValue(n.operand());
        }
        if (inst instanceof ICmp c) {
            return c.dest() + " = icmp " + opFlags(c.flags()) + c.pred() + " " + typeName(c.type()) + " "
                    + operandValue(c.lhs()) + ", " + operandValue(c.rhs());
        }
        if (inst instanceof FCmp c) {
            return c.dest() + " = fcmp " + fastMathFlags(c.fastMathFlags()) + c.pred() + " " + typeName(c.type()) + " "
                    + operandValue(c.lhs()) + ", " + operandValue(c.rhs());
        }
        if (inst instanceof Cast c) {
            return c.dest() + " = " + c.op() + " " + opFlags(c.flags()) + typeName(c.srcType()) + " "
                    + operandValue(c.value()) + " to " + typeName(c.dstType());
        }
        if (inst instanceof Select s) {
            return s.dest() + " = select " + fastMathFlags(s.fastMathFlags())
                    + "i1 " + operandValue(s.cond()) + ", "
                    + typeName(s.type()) + " " + operandValue(s.trueVal()) + ", "
                    + typeName(s.type()) + " " + operandValue(s.falseVal());
        }
        if (inst instanceof Gep g) {
            String flags = gepFlags(g.flags());
            if (g.strideBytes() == 1) {
                return g.dest() + " = getelementptr " + flags + "i8, ptr "
                        + operandValue(g.base()) + ", " + typeName(g.index().type()) + " " + operandValue(g.index());
            }
            if (g.index() instanceof IntConst ic) {
                try {
                    long off = Math.multiplyExact(ic.type().narrowSigned(ic.value()), (long) g.strideBytes());
                    return g.dest() + " = getelementptr " + flags + "i8, ptr "
                            + operandValue(g.base()) + ", i64 " + off;
                } catch (ArithmeticException ignored) {
                    // Fall through to typed GEP when byte offset overflows signed 64-bit arithmetic
                }
            }
            String elemType = gepElemType(g.strideBytes());
            return g.dest() + " = getelementptr " + flags + elemType + ", ptr "
                    + operandValue(g.base()) + ", " + typeName(g.index().type()) + " " + operandValue(g.index());
        }
        if (inst instanceof Load l) {
            StringBuilder sb = new StringBuilder();
            sb.append(l.dest()).append(" = load ");
            if (l.isAtomic()) sb.append("atomic ");
            if (l.isVolatile()) sb.append("volatile ");
            sb.append(typeName(l.type())).append(", ptr ").append(operandValue(l.addr()));
            if (l.isAtomic()) sb.append(" ").append(orderingName(l.ordering()));
            if (l.align() > 0) sb.append(", align ").append(l.align());
            return sb.toString();
        }
        if (inst instanceof Store s) {
            StringBuilder sb = new StringBuilder();
            sb.append("store ");
            if (s.isAtomic()) sb.append("atomic ");
            if (s.isVolatile()) sb.append("volatile ");
            sb.append(typeName(s.type())).append(" ").append(operandValue(s.value()))
                    .append(", ptr ").append(operandValue(s.addr()));
            if (s.isAtomic()) sb.append(" ").append(orderingName(s.ordering()));
            if (s.align() > 0) sb.append(", align ").append(s.align());
            return sb.toString();
        }
        if (inst instanceof Call c) {
            StringBuilder sb = new StringBuilder();
            if (c.dest() != null && c.retType() != IrType.VOID) {
                sb.append(c.dest()).append(" = ");
            }
            if (c.tailKind() == TailKind.TAIL) sb.append("tail ");
            if (c.tailKind() == TailKind.MUSTTAIL) sb.append("musttail ");
            if (c.tailKind() == TailKind.NOTAIL) sb.append("notail ");
            sb.append("call ").append(fastMathFlags(c.fastMathFlags()))
                    .append(typeName(c.retType())).append(" @").append(c.callee()).append("(");
            for (int i = 0; i < c.args().size(); i++) {
                if (i > 0) sb.append(", ");
                IrOperand arg = c.args().get(i);
                sb.append(typeName(arg.type())).append(" ").append(operandValue(arg));
            }
            sb.append(")");
            return sb.toString();
        }
        if (inst instanceof Freeze f) {
            return f.dest() + " = freeze " + typeName(f.type()) + " " + operandValue(f.value());
        }
        throw new IllegalArgumentException("Unsupported instruction: " + inst.getClass().getName());
    }

    private static String printTerm(IrTerminator t) {
        if (t instanceof Ret r) {
            if (r.type() == IrType.VOID) return "ret void";
            return "ret " + typeName(r.type()) + " " + operandValue(r.value());
        }
        if (t instanceof Br b) {
            return "br label %" + blockRef(b.target());
        }
        if (t instanceof CondBr c) {
            return "br i1 " + operandValue(c.cond())
                    + ", label %" + blockRef(c.trueTarget())
                    + ", label %" + blockRef(c.falseTarget());
        }
        if (t instanceof Switch s) {
            StringBuilder sb = new StringBuilder();
            sb.append("switch ").append(typeName(s.type())).append(" ").append(operandValue(s.value()))
                    .append(", label %").append(blockRef(s.defaultTarget())).append(" [\n");
            for (SwitchCase c : s.cases()) {
                sb.append("    ").append(typeName(s.type())).append(" ").append(c.value())
                        .append(", label %").append(blockRef(c.target())).append("\n");
            }
            sb.append("  ]");
            return sb.toString();
        }
        if (t instanceof Unreachable) {
            return "unreachable";
        }
        throw new IllegalArgumentException("Unsupported terminator: " + t.getClass().getName());
    }

    private static String binOpFlags(BinOp b) {
        return b.type().isFloat() ? fastMathFlags(b.flags()) : opFlags(b.flags());
    }

    private static String opFlags(int flags) {
        if (flags == OpFlags.NONE) return "";
        StringBuilder sb = new StringBuilder();
        if (OpFlags.has(flags, OpFlags.NUW)) sb.append("nuw ");
        if (OpFlags.has(flags, OpFlags.NSW)) sb.append("nsw ");
        if (OpFlags.has(flags, OpFlags.EXACT)) sb.append("exact ");
        if (OpFlags.has(flags, OpFlags.DISJOINT)) sb.append("disjoint ");
        if (OpFlags.has(flags, OpFlags.NNEG)) sb.append("nneg ");
        if (OpFlags.has(flags, OpFlags.SAMESIGN)) sb.append("samesign ");
        if (OpFlags.has(flags, OpFlags.INBOUNDS)) sb.append("inbounds ");
        if (OpFlags.has(flags, OpFlags.NUSW)) sb.append("nusw ");
        return sb.toString();
    }

    private static String fastMathFlags(int flags) {
        if (flags == FastMath.NONE) return "";
        if (FastMath.has(flags, FastMath.FAST)) return "fast ";
        StringBuilder sb = new StringBuilder();
        if (FastMath.has(flags, FastMath.NNAN)) sb.append("nnan ");
        if (FastMath.has(flags, FastMath.NINF)) sb.append("ninf ");
        if (FastMath.has(flags, FastMath.NSZ)) sb.append("nsz ");
        if (FastMath.has(flags, FastMath.ARCP)) sb.append("arcp ");
        if (FastMath.has(flags, FastMath.CONTRACT)) sb.append("contract ");
        if (FastMath.has(flags, FastMath.AFN)) sb.append("afn ");
        if (FastMath.has(flags, FastMath.REASSOC)) sb.append("reassoc ");
        return sb.toString();
    }

    private static String gepElemType(int strideBytes) {
        return switch (strideBytes) {
            case 1 -> "i8";
            case 2 -> "i16";
            case 4 -> "i32";
            case 8 -> "i64";
            default -> "[" + strideBytes + " x i8]";
        };
    }

    private static String gepFlags(int flags) {
        StringBuilder sb = new StringBuilder();
        if (OpFlags.has(flags, OpFlags.INBOUNDS)) sb.append("inbounds ");
        if (OpFlags.has(flags, OpFlags.NUSW)) sb.append("nusw ");
        if (OpFlags.has(flags, OpFlags.NUW)) sb.append("nuw ");
        return sb.toString();
    }

    private static String orderingName(AtomicOrdering o) {
        return switch (o) {
            case UNORDERED -> "unordered";
            case MONOTONIC -> "monotonic";
            case ACQUIRE -> "acquire";
            case RELEASE -> "release";
            case ACQ_REL -> "acq_rel";
            case SEQ_CST -> "seq_cst";
            case NONE -> "monotonic";
        };
    }

    private static String operandValue(IrOperand op) {
        if (op instanceof Var v) return v.name();
        if (op instanceof IntConst c) return Long.toString(c.value());
        if (op instanceof FloatConst c) return formatFloat(c.value(), c.type());
        if (op instanceof NullPtr) return "null";
        throw new IllegalArgumentException("Unsupported operand: " + op);
    }

    private static String formatFloat(double value, IrType type) {
        if (type == IrType.F32) {
            float f = (float) value;
            if (Float.isNaN(f)) return "0x7FF8000000000000";
            if (f == Float.POSITIVE_INFINITY) return "0x7FF0000000000000";
            if (f == Float.NEGATIVE_INFINITY) return "0xFFF0000000000000";
            // emit 64-bit IEEE-754 hex float for exact round-trip through LLVM/alive2 parser
            return "0x" + Long.toHexString(Double.doubleToRawLongBits((double) f)).toUpperCase();
        }
        if (Double.isNaN(value)) return "0x7FF8000000000000";
        if (value == Double.POSITIVE_INFINITY) return "0x7FF0000000000000";
        if (value == Double.NEGATIVE_INFINITY) return "0xFFF0000000000000";
        return "0x" + Long.toHexString(Double.doubleToRawLongBits(value)).toUpperCase();
    }

    private static String typeName(IrType t) {
        return switch (t) {
            case VOID -> "void";
            case I1 -> "i1";
            case I8 -> "i8";
            case I16 -> "i16";
            case I32 -> "i32";
            case I64 -> "i64";
            case F32 -> "float";
            case F64 -> "double";
            case PTR -> "ptr";
        };
    }
}

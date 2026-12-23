package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Call;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FCmp;
import intrinsic.llvm.LlvmIr.FNeg;
import intrinsic.llvm.LlvmIr.FastMath;
import intrinsic.llvm.LlvmIr.FloatConst;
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
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class LlvmIrOptimizer {
    private static final int MAX_ITERATIONS = 8;

    private LlvmIrOptimizer() {
    }

    public static IrFunction optimize(IrFunction fn) {
        return specializeAndOptimize(fn, Map.of());
    }

    public static IrFunction specializeAndOptimize(IrFunction fn, Map<String, IrOperand> constants) {
        List<IrParam> remainingParams = new ArrayList<>();
        Map<String, IrOperand> subst = new HashMap<>();
        if (constants != null && !constants.isEmpty()) {
            Map<String, IrType> paramTypes = new HashMap<>();
            for (IrParam p : fn.params()) paramTypes.put(p.name(), p.type());
            for (String key : constants.keySet()) {
                if (!paramTypes.containsKey(key)) {
                    throw new IllegalArgumentException("Unknown constant key: " + key + " (expected leading % and to match a function parameter)");
                }
            }
            for (IrParam p : fn.params()) {
                IrOperand bound = constants.get(p.name());
                if (bound != null) {
                    if (bound.type() != p.type()) {
                        throw new IllegalArgumentException(
                                "Constant type mismatch for " + p.name() + ": expected " + p.type() + ", got " + bound.type());
                    }
                    subst.put(p.name(), bound);
                } else {
                    remainingParams.add(p);
                }
            }
        } else {
            remainingParams.addAll(fn.params());
        }

        if (fn.blocks().isEmpty()) {
            return new IrFunction(fn.name(), fn.returnType(), remainingParams, List.of());
        }

        List<IrBlock> blocks = fn.blocks();
        for (int iter = 0; iter < MAX_ITERATIONS; iter++) {
            List<IrBlock> prevBlocks = blocks;
            Map<String, IrOperand> prevSubst = new HashMap<>(subst);
            blocks = foldAndPropagate(blocks, subst);
            blocks = pruneUnreachableBlocks(blocks);
            blocks = collapseSinglePhis(blocks, subst);
            blocks = foldAndPropagate(blocks, subst);
            blocks = mergeLinearBlocks(blocks);
            blocks = eliminateDeadCode(blocks);
            if (blocks.equals(prevBlocks) && subst.equals(prevSubst)) {
                break;
            }
        }
        blocks = foldAndPropagate(blocks, subst);
        return new IrFunction(fn.name(), fn.returnType(), remainingParams, blocks);
    }

    private static List<IrBlock> foldAndPropagate(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            List<IrPhi> newPhis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                List<IrIncoming> incomings = new ArrayList<>(phi.incomings().size());
                for (IrIncoming inc : phi.incomings()) {
                    incomings.add(new IrIncoming(resolve(inc.value(), subst), inc.predLabel()));
                }
                newPhis.add(new IrPhi(phi.dest(), phi.type(), incomings, phi.fastMathFlags()));
            }

            List<IrInst> newInsts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                IrInst simplified = simplifyInst(inst, subst);
                if (simplified != null) {
                    newInsts.add(simplified);
                }
            }

            IrTerminator newTerm = simplifyTerm(b.terminator(), subst);
            out.add(new IrBlock(b.label(), newPhis, newInsts, newTerm));
        }
        return out;
    }

    private static IrInst simplifyInst(IrInst inst, Map<String, IrOperand> subst) {
        return switch (inst) {
            case BinOp b -> {
                IrOperand lhs = resolve(b.lhs(), subst);
                IrOperand rhs = resolve(b.rhs(), subst);
                IrOperand folded = tryFoldBinOp(b.op(), b.type(), lhs, rhs, b.flags());
                if (folded != null && !isSelfRef(folded, b.dest())) {
                    subst.put(b.dest(), folded);
                    yield null;
                }
                yield new BinOp(b.dest(), b.op(), b.type(), lhs, rhs, b.flags());
            }
            case FNeg fn -> {
                IrOperand op = resolve(fn.operand(), subst);
                if (op instanceof FloatConst fc) {
                    double neg = fn.type() == IrType.F32 ? -(float) fc.value() : -fc.value();
                    subst.put(fn.dest(), new FloatConst(neg, fn.type()));
                    yield null;
                }
                yield new FNeg(fn.dest(), fn.type(), op, fn.fastMathFlags());
            }
            case ICmp cmp -> {
                IrOperand lhs = resolve(cmp.lhs(), subst);
                IrOperand rhs = resolve(cmp.rhs(), subst);
                if (lhs instanceof IntConst l && rhs instanceof IntConst r) {
                    boolean res = evalICmp(cmp.pred(), cmp.type(), l.value(), r.value());
                    subst.put(cmp.dest(), new IntConst(res ? 1L : 0L, IrType.I1));
                    yield null;
                }
                yield new ICmp(cmp.dest(), cmp.pred(), cmp.type(), lhs, rhs, cmp.flags());
            }
            case FCmp cmp -> {
                IrOperand lhs = resolve(cmp.lhs(), subst);
                IrOperand rhs = resolve(cmp.rhs(), subst);
                if (lhs instanceof FloatConst l && rhs instanceof FloatConst r) {
                    boolean res = evalFCmp(cmp.pred(), cmp.type(), l.value(), r.value());
                    subst.put(cmp.dest(), new IntConst(res ? 1L : 0L, IrType.I1));
                    yield null;
                }
                yield new FCmp(cmp.dest(), cmp.pred(), cmp.type(), lhs, rhs, cmp.fastMathFlags());
            }
            case Cast c -> {
                IrOperand val = resolve(c.value(), subst);
                if (c.srcType() == c.dstType() && isIdentityCast(c.op())) {
                    if (!isSelfRef(val, c.dest())) {
                        subst.put(c.dest(), val);
                        yield null;
                    }
                }
                if (val instanceof IntConst ic) {
                    IrOperand folded = tryFoldIntCast(c.op(), c.srcType(), ic.value(), c.dstType());
                    if (folded != null) {
                        subst.put(c.dest(), folded);
                        yield null;
                    }
                }
                yield new Cast(c.dest(), c.op(), c.srcType(), val, c.dstType(), c.flags());
            }
            case Select s -> {
                IrOperand cond = resolve(s.cond(), subst);
                IrOperand t = resolve(s.trueVal(), subst);
                IrOperand f = resolve(s.falseVal(), subst);
                if (cond instanceof IntConst ic) {
                    IrOperand chosen = (ic.value() & 1L) != 0L ? t : f;
                    if (!isSelfRef(chosen, s.dest())) {
                        subst.put(s.dest(), chosen);
                        yield null;
                    }
                }
                if (t.equals(f) && !isSelfRef(t, s.dest())) {
                    subst.put(s.dest(), t);
                    yield null;
                }
                yield new Select(s.dest(), s.type(), cond, t, f, s.fastMathFlags());
            }
            case Gep g -> {
                IrOperand base = resolve(g.base(), subst);
                IrOperand idx = resolve(g.index(), subst);
                if (idx instanceof IntConst ic && ic.type().narrowUnsigned(ic.value()) == 0L && !isSelfRef(base, g.dest())) {
                    subst.put(g.dest(), base);
                    yield null;
                }
                yield new Gep(g.dest(), g.strideBytes(), base, idx, g.flags());
            }
            case Load ld -> new Load(ld.dest(), ld.type(), resolve(ld.addr(), subst), ld.isVolatile(), ld.ordering(), ld.align());
            case Store st -> new Store(st.type(), resolve(st.value(), subst), resolve(st.addr(), subst), st.isVolatile(), st.ordering(), st.align());
            case Call call -> {
                List<IrOperand> newArgs = new ArrayList<>(call.args().size());
                for (IrOperand a : call.args()) {
                    newArgs.add(resolve(a, subst));
                }
                yield new Call(call.dest(), call.retType(), call.callee(), newArgs, call.fastMathFlags(), call.tailKind());
            }
        };
    }

    private static boolean isIdentityCast(String op) {
        return switch (op) {
            case "sext", "zext", "trunc", "bitcast", "fpext", "fptrunc", "ptrtoaddr", "ptrtoint", "inttoptr" -> true;
            default -> false;
        };
    }

    private static boolean isSelfRef(IrOperand op, String dest) {
        return op instanceof Var v && v.name().equals(dest);
    }

    private static IrTerminator simplifyTerm(IrTerminator term, Map<String, IrOperand> subst) {
        return switch (term) {
            case Ret r -> r.value() == null ? r : new Ret(r.type(), resolve(r.value(), subst));
            case Br br -> br;
            case Unreachable u -> u;
            case CondBr cbr -> {
                IrOperand cond = resolve(cbr.cond(), subst);
                if (cond instanceof IntConst ic) {
                    yield new Br((ic.value() & 1L) != 0L ? cbr.trueTarget() : cbr.falseTarget());
                }
                if (cbr.trueTarget().equals(cbr.falseTarget())) {
                    yield new Br(cbr.trueTarget());
                }
                yield new CondBr(cond, cbr.trueTarget(), cbr.falseTarget());
            }
        };
    }

    private static List<IrBlock> pruneUnreachableBlocks(List<IrBlock> blocks) {
        if (blocks.isEmpty()) return blocks;
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
        }
        Map<String, Set<String>> preds = new HashMap<>();
        Set<String> reachable = new HashSet<>();
        Deque<String> work = new ArrayDeque<>();
        String entry = blocks.get(0).label();
        reachable.add(entry);
        preds.put(entry, new HashSet<>());
        work.add(entry);
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            IrBlock b = byLabel.get(lbl);
            if (b == null) continue;
            switch (b.terminator()) {
                case Br br -> {
                    preds.computeIfAbsent(br.target(), ignored -> new HashSet<>()).add(lbl);
                    if (reachable.add(br.target())) work.add(br.target());
                }
                case CondBr cbr -> {
                    preds.computeIfAbsent(cbr.trueTarget(), ignored -> new HashSet<>()).add(lbl);
                    if (reachable.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    preds.computeIfAbsent(cbr.falseTarget(), ignored -> new HashSet<>()).add(lbl);
                    if (reachable.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Ret ignored -> {}
                case Unreachable ignored -> {}
            }
        }
        List<IrBlock> out = new ArrayList<>(reachable.size());
        for (IrBlock b : blocks) {
            if (!reachable.contains(b.label())) continue;
            Set<String> blockPreds = preds.getOrDefault(b.label(), Set.of());
            List<IrPhi> prunedPhis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                List<IrIncoming> valid = new ArrayList<>(phi.incomings().size());
                for (IrIncoming inc : phi.incomings()) {
                    if (blockPreds.contains(inc.predLabel())) {
                        valid.add(inc);
                    }
                }
                prunedPhis.add(new IrPhi(phi.dest(), phi.type(), valid, phi.fastMathFlags()));
            }
            out.add(new IrBlock(b.label(), prunedPhis, b.instructions(), b.terminator()));
        }
        return out;
    }

    private static List<IrBlock> collapseSinglePhis(List<IrBlock> blocks, Map<String, IrOperand> subst) {
        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            List<IrPhi> remaining = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                IrOperand replacement = findUniquePhiValue(phi, subst);
                if (replacement != null) {
                    subst.put(phi.dest(), replacement);
                } else {
                    remaining.add(phi);
                }
            }
            out.add(new IrBlock(b.label(), remaining, b.instructions(), b.terminator()));
        }
        return out;
    }

    private static IrOperand findUniquePhiValue(IrPhi phi, Map<String, IrOperand> subst) {
        if (phi.incomings().isEmpty()) {
            return null;
        }
        IrOperand unique = null;
        for (IrIncoming inc : phi.incomings()) {
            IrOperand val = resolve(inc.value(), subst);
            if (isSelfRef(val, phi.dest())) {
                continue;
            }
            if (unique == null) {
                unique = val;
            } else if (!unique.equals(val)) {
                return null;
            }
        }
        return unique;
    }

    private static List<IrBlock> mergeLinearBlocks(List<IrBlock> blocks) {
        if (blocks.size() <= 1) return blocks;
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : blocks) {
            byLabel.put(b.label(), b);
        }
        Set<String> reachable = new HashSet<>();
        Deque<String> work = new ArrayDeque<>();
        String entry = blocks.get(0).label();
        reachable.add(entry);
        work.add(entry);
        while (!work.isEmpty()) {
            String cur = work.removeFirst();
            IrBlock b = byLabel.get(cur);
            if (b == null) continue;
            switch (b.terminator()) {
                case Br br -> {
                    if (reachable.add(br.target())) work.add(br.target());
                }
                case CondBr cbr -> {
                    if (reachable.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    if (reachable.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Ret ignored -> {}
                case Unreachable ignored -> {}
            }
        }
        List<IrBlock> live = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            if (reachable.contains(b.label())) live.add(b);
        }
        if (live.size() <= 1) return live;

        Map<String, Integer> predCount = new HashMap<>();
        byLabel = new LinkedHashMap<>();
        for (IrBlock b : live) {
            byLabel.put(b.label(), b);
            predCount.putIfAbsent(b.label(), 0);
        }
        for (IrBlock b : live) {
            switch (b.terminator()) {
                case Br br -> predCount.merge(br.target(), 1, Integer::sum);
                case CondBr cbr -> {
                    predCount.merge(cbr.trueTarget(), 1, Integer::sum);
                    predCount.merge(cbr.falseTarget(), 1, Integer::sum);
                }
                case Ret ignored -> {}
                case Unreachable ignored -> {}
            }
        }

        Set<String> merged = new HashSet<>();
        Map<String, String> mergedInto = new HashMap<>();
        Map<String, IrBlock> outMap = new LinkedHashMap<>();
        for (IrBlock orig : live) {
            String bLabel = orig.label();
            if (merged.contains(bLabel)) continue;
            List<IrInst> insts = new ArrayList<>(orig.instructions());
            IrTerminator term = orig.terminator();
            while (term instanceof Br br) {
                String tLabel = br.target();
                if (tLabel.equals(bLabel) || tLabel.equals(entry) || merged.contains(tLabel)) break;
                if (predCount.getOrDefault(tLabel, 0) != 1) break;
                IrBlock target = outMap.getOrDefault(tLabel, byLabel.get(tLabel));
                if (target == null || !target.phis().isEmpty()) break;
                insts.addAll(target.instructions());
                term = target.terminator();
                outMap.remove(tLabel);
                merged.add(tLabel);
                mergedInto.put(tLabel, bLabel);
            }
            outMap.put(bLabel, new IrBlock(bLabel, orig.phis(), insts, term));
        }

        List<IrBlock> out = new ArrayList<>(outMap.values());
        if (mergedInto.isEmpty()) {
            return out;
        }
        List<IrBlock> rewritten = new ArrayList<>(out.size());
        for (IrBlock b : out) {
            if (b.phis().isEmpty()) {
                rewritten.add(b);
                continue;
            }
            List<IrPhi> newPhis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                List<IrIncoming> newIncomings = new ArrayList<>(phi.incomings().size());
                for (IrIncoming inc : phi.incomings()) {
                    String pred = inc.predLabel();
                    while (mergedInto.containsKey(pred)) {
                        pred = mergedInto.get(pred);
                    }
                    newIncomings.add(new IrIncoming(inc.value(), pred));
                }
                newPhis.add(new IrPhi(phi.dest(), phi.type(), newIncomings, phi.fastMathFlags()));
            }
            rewritten.add(new IrBlock(b.label(), newPhis, b.instructions(), b.terminator()));
        }
        return rewritten;
    }

    private static List<IrBlock> eliminateDeadCode(List<IrBlock> blocks) {
        Map<String, IrPhi> phiDefs = new HashMap<>();
        Map<String, IrInst> instDefs = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (IrBlock b : blocks) {
            for (IrPhi phi : b.phis()) {
                if (phiDefs.putIfAbsent(phi.dest(), phi) != null) {
                    ambiguous.add(phi.dest());
                }
            }
            for (IrInst inst : b.instructions()) {
                if (!isPure(inst)) continue;
                String dest = pureDest(inst);
                if (dest != null && (instDefs.putIfAbsent(dest, inst) != null || phiDefs.containsKey(dest))) {
                    ambiguous.add(dest);
                }
            }
        }
        for (String name : phiDefs.keySet()) {
            if (instDefs.containsKey(name)) {
                ambiguous.add(name);
            }
        }

        Set<String> live = new HashSet<>(ambiguous);
        Deque<String> work = new ArrayDeque<>();
        for (IrBlock b : blocks) {
            if (!ambiguous.isEmpty()) {
                for (IrPhi phi : b.phis()) {
                    if (ambiguous.contains(phi.dest())) {
                        for (IrIncoming inc : phi.incomings()) {
                            enqueueOperand(inc.value(), live, work);
                        }
                    }
                }
            }
            for (IrInst inst : b.instructions()) {
                if (!isPure(inst) || (!ambiguous.isEmpty() && ambiguous.contains(pureDest(inst)))) {
                    enqueueInstOperands(inst, live, work);
                }
            }
            switch (b.terminator()) {
                case Ret r -> enqueueOperand(r.value(), live, work);
                case CondBr cbr -> enqueueOperand(cbr.cond(), live, work);
                case Br ignored -> {}
                case Unreachable ignored -> {}
            }
        }

        while (!work.isEmpty()) {
            String name = work.removeFirst();
            if (ambiguous.contains(name)) continue;
            IrPhi phi = phiDefs.get(name);
            if (phi != null) {
                for (IrIncoming inc : phi.incomings()) {
                    enqueueOperand(inc.value(), live, work);
                }
                continue;
            }
            IrInst inst = instDefs.get(name);
            if (inst != null) {
                enqueueInstOperands(inst, live, work);
            }
        }

        List<IrBlock> out = new ArrayList<>(blocks.size());
        for (IrBlock b : blocks) {
            List<IrPhi> livePhis = new ArrayList<>(b.phis().size());
            for (IrPhi phi : b.phis()) {
                if (live.contains(phi.dest())) {
                    livePhis.add(phi);
                }
            }
            List<IrInst> liveInsts = new ArrayList<>(b.instructions().size());
            for (IrInst inst : b.instructions()) {
                if (isPure(inst)) {
                    String dest = pureDest(inst);
                    if (dest != null && !live.contains(dest)) {
                        continue;
                    }
                }
                liveInsts.add(inst);
            }
            out.add(new IrBlock(b.label(), livePhis, liveInsts, b.terminator()));
        }
        return out;
    }

    private static IrOperand resolve(IrOperand op, Map<String, IrOperand> subst) {
        IrOperand cur = op;
        Set<String> seen = null;
        int steps = 0;
        while (cur instanceof Var v) {
            IrOperand mapped = subst.get(v.name());
            if (mapped == null || mapped.equals(cur)) break;
            if (++steps > 16) {
                if (seen == null) {
                    seen = new HashSet<>();
                    IrOperand trace = op;
                    while (trace instanceof Var tv && !tv.name().equals(v.name())) {
                        seen.add(tv.name());
                        trace = subst.get(tv.name());
                    }
                }
                if (!seen.add(v.name())) break;
            }
            cur = mapped;
        }
        return cur;
    }

    private static IrOperand tryFoldBinOp(String op, IrType type, IrOperand lhs, IrOperand rhs, int flags) {
        if (type.isIntLike) {
            boolean is64 = type.isWideInt();
            if (lhs instanceof IntConst l && rhs instanceof IntConst r) {
                long lv = l.value();
                long rv = r.value();
                Long res = switch (op) {
                    case "add" -> lv + rv;
                    case "sub" -> lv - rv;
                    case "mul" -> lv * rv;
                    case "sdiv" -> {
                        long ls = type.narrowSigned(lv);
                        long rs = type.narrowSigned(rv);
                        if (rs == 0L || (ls == minSigned(type) && rs == -1L)) yield null;
                        yield ls / rs;
                    }
                    case "srem" -> {
                        long ls = type.narrowSigned(lv);
                        long rs = type.narrowSigned(rv);
                        if (rs == 0L || (ls == minSigned(type) && rs == -1L)) yield null;
                        yield ls % rs;
                    }
                    case "udiv" -> {
                        long lu = type.narrowUnsigned(lv);
                        long ru = type.narrowUnsigned(rv);
                        if (ru == 0L) yield null;
                        yield is64 ? Long.divideUnsigned(lu, ru)
                                : Integer.toUnsignedLong(Integer.divideUnsigned((int) lu, (int) ru));
                    }
                    case "urem" -> {
                        long lu = type.narrowUnsigned(lv);
                        long ru = type.narrowUnsigned(rv);
                        if (ru == 0L) yield null;
                        yield is64 ? Long.remainderUnsigned(lu, ru)
                                : Integer.toUnsignedLong(Integer.remainderUnsigned((int) lu, (int) ru));
                    }
                    case "and" -> lv & rv;
                    case "or" -> lv | rv;
                    case "xor" -> lv ^ rv;
                    case "shl" -> {
                        long shift = type.narrowUnsigned(rv);
                        if (shift >= type.bitWidth) yield null;
                        yield lv << (int) shift;
                    }
                    case "lshr" -> {
                        long shift = type.narrowUnsigned(rv);
                        if (shift >= type.bitWidth) yield null;
                        yield type.narrowUnsigned(lv) >>> (int) shift;
                    }
                    case "ashr" -> {
                        long shift = type.narrowUnsigned(rv);
                        if (shift >= type.bitWidth) yield null;
                        yield type.narrowSigned(lv) >> (int) shift;
                    }
                    default -> null;
                };
                if (res != null) {
                    return new IntConst(normalizeIntResult(type, res), type);
                }
            }
            if (rhs instanceof IntConst r) {
                long rv = type.narrowUnsigned(r.value());
                if (rv == 0L && (op.equals("add") || op.equals("sub") || op.equals("or") || op.equals("xor")
                        || op.equals("shl") || op.equals("lshr") || op.equals("ashr"))) {
                    return lhs;
                }
                if (rv == 0L && (op.equals("mul") || op.equals("and"))) {
                    return new IntConst(0L, type);
                }
                if (rv == 1L && (op.equals("mul") || op.equals("udiv") || (op.equals("sdiv") && type != IrType.I1))) {
                    return lhs;
                }
                if (rv == 1L && (op.equals("urem") || (op.equals("srem") && type != IrType.I1))) {
                    return new IntConst(0L, type);
                }
                if (rv == type.unsignedMask()) {
                    if (op.equals("and")) return lhs;
                    if (op.equals("or")) return new IntConst(normalizeIntResult(type, rv), type);
                }
            }
            if (lhs instanceof IntConst l) {
                long lv = type.narrowUnsigned(l.value());
                if (lv == 0L && (op.equals("add") || op.equals("or") || op.equals("xor"))) {
                    return rhs;
                }
                if (lv == 0L && (op.equals("mul") || op.equals("and"))) {
                    return new IntConst(0L, type);
                }
                if (lv == 1L && op.equals("mul")) {
                    return rhs;
                }
                if (lv == type.unsignedMask()) {
                    if (op.equals("and")) return rhs;
                    if (op.equals("or")) return new IntConst(normalizeIntResult(type, lv), type);
                }
            }
            if (lhs.equals(rhs)) {
                if (op.equals("sub") || op.equals("xor")) return new IntConst(0L, type);
                if (op.equals("and") || op.equals("or")) return lhs;
            }
        } else if (type == IrType.F32) {
            if (lhs instanceof FloatConst l && rhs instanceof FloatConst r) {
                float lf = (float) l.value();
                float rf = (float) r.value();
                float res = switch (op) {
                    case "fadd" -> lf + rf;
                    case "fsub" -> lf - rf;
                    case "fmul" -> lf * rf;
                    case "fdiv" -> lf / rf;
                    default -> Float.NaN;
                };
                if (!Float.isNaN(res)) {
                    return new FloatConst(res, type);
                }
            }
            boolean nsz = FastMath.has(flags, FastMath.NSZ);
            if (rhs instanceof FloatConst r) {
                if (op.equals("fadd") && (r.isNegativeZero() || (nsz && r.isPositiveZero()))) return lhs;
                if (op.equals("fsub") && (r.isPositiveZero() || (nsz && r.isNegativeZero()))) return lhs;
                if ((float) r.value() == 1.0f && (op.equals("fmul") || op.equals("fdiv"))) return lhs;
            }
            if (lhs instanceof FloatConst l) {
                if (op.equals("fadd") && (l.isNegativeZero() || (nsz && l.isPositiveZero()))) return rhs;
                if ((float) l.value() == 1.0f && op.equals("fmul")) return rhs;
            }
        } else if (type == IrType.F64) {
            if (lhs instanceof FloatConst l && rhs instanceof FloatConst r) {
                double lv = l.value();
                double rv = r.value();
                double res = switch (op) {
                    case "fadd" -> lv + rv;
                    case "fsub" -> lv - rv;
                    case "fmul" -> lv * rv;
                    case "fdiv" -> lv / rv;
                    default -> Double.NaN;
                };
                if (!Double.isNaN(res)) {
                    return new FloatConst(res, type);
                }
            }
            boolean nsz = FastMath.has(flags, FastMath.NSZ);
            if (rhs instanceof FloatConst r) {
                if (op.equals("fadd") && (r.isNegativeZero() || (nsz && r.isPositiveZero()))) return lhs;
                if (op.equals("fsub") && (r.isPositiveZero() || (nsz && r.isNegativeZero()))) return lhs;
                if (r.value() == 1.0 && (op.equals("fmul") || op.equals("fdiv"))) return lhs;
            }
            if (lhs instanceof FloatConst l) {
                if (op.equals("fadd") && (l.isNegativeZero() || (nsz && l.isPositiveZero()))) return rhs;
                if (l.value() == 1.0 && op.equals("fmul")) return rhs;
            }
        }
        return null;
    }

    private static IrOperand tryFoldIntCast(String op, IrType src, long v, IrType dst) {
        if (!dst.isIntLike) return null;
        return switch (op) {
            case "sext" -> new IntConst(normalizeIntResult(dst, src.narrowSigned(v)), dst);
            case "zext" -> new IntConst(normalizeIntResult(dst, src.narrowUnsigned(v)), dst);
            case "trunc" -> new IntConst(normalizeIntResult(dst, v), dst);
            case "ptrtoaddr", "ptrtoint" -> new IntConst(normalizeIntResult(dst, src.narrowUnsigned(v)), dst);
            case "inttoptr" -> new IntConst(normalizeIntResult(dst, src.narrowUnsigned(v)), dst);
            default -> null;
        };
    }

    private static boolean evalICmp(String pred, IrType type, long l, long r) {
        boolean is64 = type.isWideInt();
        long lv = is64 ? l : type.narrowSigned(l);
        long rv = is64 ? r : type.narrowSigned(r);
        long lu = is64 ? l : type.narrowUnsigned(l);
        long ru = is64 ? r : type.narrowUnsigned(r);
        return switch (pred) {
            case "eq" -> lv == rv;
            case "ne" -> lv != rv;
            case "slt" -> lv < rv;
            case "sle" -> lv <= rv;
            case "sgt" -> lv > rv;
            case "sge" -> lv >= rv;
            case "ult" -> (is64 ? Long.compareUnsigned(lu, ru) : Integer.compareUnsigned((int) lu, (int) ru)) < 0;
            case "ule" -> (is64 ? Long.compareUnsigned(lu, ru) : Integer.compareUnsigned((int) lu, (int) ru)) <= 0;
            case "ugt" -> (is64 ? Long.compareUnsigned(lu, ru) : Integer.compareUnsigned((int) lu, (int) ru)) > 0;
            case "uge" -> (is64 ? Long.compareUnsigned(lu, ru) : Integer.compareUnsigned((int) lu, (int) ru)) >= 0;
            default -> throw new IllegalArgumentException("Unsupported icmp pred: " + pred);
        };
    }

    private static boolean evalFCmp(String pred, IrType type, double l, double r) {
        double lv = type == IrType.F32 ? (float) l : l;
        double rv = type == IrType.F32 ? (float) r : r;
        boolean unordered = Double.isNaN(lv) || Double.isNaN(rv);
        return switch (pred) {
            case "oeq" -> !unordered && lv == rv;
            case "ueq" -> unordered || lv == rv;
            case "one" -> !unordered && lv != rv;
            case "une" -> unordered || lv != rv;
            case "olt" -> !unordered && lv < rv;
            case "ult" -> unordered || lv < rv;
            case "ole" -> !unordered && lv <= rv;
            case "ule" -> unordered || lv <= rv;
            case "ogt" -> !unordered && lv > rv;
            case "ugt" -> unordered || lv > rv;
            case "oge" -> !unordered && lv >= rv;
            case "uge" -> unordered || lv >= rv;
            case "ord" -> !unordered;
            case "uno" -> unordered;
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("Unsupported fcmp pred: " + pred);
        };
    }

    private static long normalizeIntResult(IrType type, long value) {
        return type == IrType.I1 ? (value & 1L) : type.narrowSigned(value);
    }

    private static long minSigned(IrType type) {
        return switch (type) {
            case I1 -> -1L;
            case I8 -> Byte.MIN_VALUE;
            case I16 -> Short.MIN_VALUE;
            case I32 -> Integer.MIN_VALUE;
            case I64, PTR -> Long.MIN_VALUE;
            default -> 0L;
        };
    }

    private static void enqueueOperand(IrOperand op, Set<String> live, Deque<String> work) {
        if (op instanceof Var v && live.add(v.name())) {
            work.add(v.name());
        }
    }

    private static void enqueueInstOperands(IrInst inst, Set<String> live, Deque<String> work) {
        switch (inst) {
            case BinOp b -> {
                enqueueOperand(b.lhs(), live, work);
                enqueueOperand(b.rhs(), live, work);
            }
            case FNeg fn -> enqueueOperand(fn.operand(), live, work);
            case ICmp c -> {
                enqueueOperand(c.lhs(), live, work);
                enqueueOperand(c.rhs(), live, work);
            }
            case FCmp c -> {
                enqueueOperand(c.lhs(), live, work);
                enqueueOperand(c.rhs(), live, work);
            }
            case Cast c -> enqueueOperand(c.value(), live, work);
            case Select s -> {
                enqueueOperand(s.cond(), live, work);
                enqueueOperand(s.trueVal(), live, work);
                enqueueOperand(s.falseVal(), live, work);
            }
            case Gep g -> {
                enqueueOperand(g.base(), live, work);
                enqueueOperand(g.index(), live, work);
            }
            case Load ld -> enqueueOperand(ld.addr(), live, work);
            case Store st -> {
                enqueueOperand(st.value(), live, work);
                enqueueOperand(st.addr(), live, work);
            }
            case Call c -> {
                for (IrOperand a : c.args()) {
                    enqueueOperand(a, live, work);
                }
            }
        }
    }

    private static boolean isPure(IrInst inst) {
        return switch (inst) {
            case Load ignored -> false;
            case Store ignored -> false;
            case Call ignored -> false;
            default -> true;
        };
    }

    private static String pureDest(IrInst inst) {
        return switch (inst) {
            case BinOp b -> b.dest();
            case FNeg fn -> fn.dest();
            case ICmp c -> c.dest();
            case FCmp c -> c.dest();
            case Cast c -> c.dest();
            case Select s -> s.dest();
            case Gep g -> g.dest();
            default -> null;
        };
    }
}
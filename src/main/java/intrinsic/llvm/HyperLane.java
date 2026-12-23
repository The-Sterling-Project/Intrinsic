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
import intrinsic.vector.IntrinsicFloat8;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class HyperLane {
    public static final int LANES = 8;
    private static final MethodHandle ADD_LOOP;
    private static final MethodHandle SUB_LOOP;
    private static final MethodHandle MUL_LOOP;
    private static final MethodHandle MIN_LOOP;
    private static final MethodHandle MAX_LOOP;
    private static final MethodHandle FMA_LOOP;
    private static final MethodHandle SUM_LOOP;

    static {
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            MethodType binType = MethodType.methodType(void.class, long.class, long.class, long.class, int.class);
            MethodType fmaType = MethodType.methodType(void.class, long.class, long.class, long.class, long.class, int.class);
            MethodType sumType = MethodType.methodType(float.class, long.class, int.class);
            ADD_LOOP = lookup.findStatic(IntrinsicFloat8.class, "addLoop", binType);
            SUB_LOOP = lookup.findStatic(IntrinsicFloat8.class, "subLoop", binType);
            MUL_LOOP = lookup.findStatic(IntrinsicFloat8.class, "mulLoop", binType);
            MIN_LOOP = lookup.findStatic(IntrinsicFloat8.class, "minLoop", binType);
            MAX_LOOP = lookup.findStatic(IntrinsicFloat8.class, "maxLoop", binType);
            FMA_LOOP = lookup.findStatic(IntrinsicFloat8.class, "fmaLoop", fmaType);
            SUM_LOOP = lookup.findStatic(IntrinsicFloat8.class, "sum", sumType);
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    public record Report(boolean vectorized, String pattern, int lanes, String reason) {
        public static Report skipped(String reason) {
            return new Report(false, "none", 1, reason);
        }

        public static Report matched(String pattern) {
            return new Report(true, pattern, LANES, "lowered to IntrinsicFloat8." + pattern + " (VectorSupport 8-lane)");
        }
    }

    public record Result(Optional<MethodHandle> handle, Report report) {}

    private record Cfg(
            IrBlock entry,
            IrBlock loop,
            Map<String, IrBlock> byLabel,
            Set<String> reachable,
            List<IrBlock> preGuardBlocks,
            IrBlock guard,
            boolean loopWhenTrue,
            String loopSide,
            String skipSide
    ) {}

    private record GuardedLoop(String indVar, String exitLabel) {}

    private record ExitResolution(IrBlock retBlock, String lastPred, Set<String> trampolineLabels) {}

    private HyperLane() {
    }

    public static MethodHandle vectorHandleForPattern(String pattern) {
        return switch (pattern) {
            case "sum" -> IntrinsicFloat8.hasVectorizedSum() ? SUM_LOOP : null;
            case "addLoop" -> IntrinsicFloat8.hasVectorizedAdd() ? ADD_LOOP : null;
            case "subLoop" -> IntrinsicFloat8.hasVectorizedSub() ? SUB_LOOP : null;
            case "mulLoop" -> IntrinsicFloat8.hasVectorizedMul() ? MUL_LOOP : null;
            case "minLoop" -> IntrinsicFloat8.hasVectorizedMin() ? MIN_LOOP : null;
            case "maxLoop" -> IntrinsicFloat8.hasVectorizedMax() ? MAX_LOOP : null;
            case "fmaLoop" -> IntrinsicFloat8.hasVectorizedFma() ? FMA_LOOP : null;
            default -> null;
        };
    }

    public static Result tryVectorize(IrFunction fn) {
        if (!IntrinsicFloat8.isVectorSupportAvailable()) {
            return new Result(Optional.empty(), Report.skipped("VectorSupport unavailable"));
        }

        Cfg cfg = analyzeCfg(fn);
        if (cfg == null) {
            return new Result(Optional.empty(), Report.skipped("no single guarded self-loop CFG"));
        }

        Result sumResult = tryMatchSum(fn, cfg);
        if (sumResult != null) return sumResult;

        Result fmaResult = tryMatchFma(fn, cfg);
        if (fmaResult != null) return fmaResult;

        Result binResult = tryMatchBinary(fn, cfg);
        if (binResult != null) return binResult;

        return new Result(Optional.empty(), Report.skipped("loop pattern not vectorizable by HyperLane"));
    }

    private static Result tryMatchSum(IrFunction fn, Cfg cfg) {
        if (!IntrinsicFloat8.hasVectorizedSum()) return null;
        if (fn.returnType() != IrType.F32 || fn.params().size() != 2) return null;
        IrParam pAddr = fn.params().get(0);
        IrParam pCount = fn.params().get(1);
        if (pAddr.type() != IrType.PTR || pCount.type() != IrType.I32) return null;
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null) return null;
        String indVar = g.indVar();

        IrPhi accPhi = null;
        String accBack = null;
        for (IrPhi phi : loop.phis()) {
            if (phi.type() == IrType.F32) {
                if (accPhi != null) return null;
                boolean hasNonSelf = false;
                boolean hasSelf = false;
                boolean allZeroInit = true;
                String back = null;
                for (IrIncoming inc : phi.incomings()) {
                    if (inc.predLabel().equals(loop.label())) {
                        hasSelf = true;
                        if (inc.value() instanceof Var v && (back == null || back.equals(v.name()))) {
                            back = v.name();
                        } else {
                            return null;
                        }
                    } else {
                        hasNonSelf = true;
                        if (!(inc.value() instanceof FloatConst fc) || !fc.isPositiveZero()) {
                            allZeroInit = false;
                            break;
                        }
                    }
                }
                if (!hasNonSelf || !hasSelf || !allZeroInit || back == null) return null;
                accPhi = phi;
                accBack = back;
            } else if (!phi.dest().equals(indVar)) {
                return null;
            }
        }
        if (accPhi == null || accBack == null) return null;

        Load f32Load = null;
        BinOp fadd = null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Store || inst instanceof Call || inst instanceof FNeg
                    || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F32 || !ld.isPlain() || f32Load != null) return null;
                f32Load = ld;
            } else if (inst instanceof BinOp b && b.type().isFloat()) {
                if (!b.op().equals("fadd") || b.type() != IrType.F32
                        || !FastMath.canReassociate(b.flags()) || fadd != null) {
                    return null;
                }
                fadd = b;
            }
        }
        if (f32Load == null || fadd == null) return null;
        if (!fadd.dest().equals(accBack)) return null;
        if (!usesBaseAndIndex(loop, f32Load.addr(), pAddr.name(), indVar)) return null;

        String phiName = accPhi.dest();
        String loadName = f32Load.dest();
        boolean validFadd = (isVar(fadd.lhs(), phiName) && isVar(fadd.rhs(), loadName))
                || (isVar(fadd.lhs(), loadName) && isVar(fadd.rhs(), phiName));
        if (!validFadd) return null;

        if (!exitReturnsAccumulator(cfg, g.exitLabel(), fadd.dest())) return null;
        if (!validateSkipPath(cfg, true, g.exitLabel())) return null;

        return new Result(Optional.of(SUM_LOOP), Report.matched("sum"));
    }

    private static Result tryMatchBinary(IrFunction fn, Cfg cfg) {
        if (fn.returnType() != IrType.VOID || fn.params().size() != 4) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pOut = fn.params().get(2);
        IrParam pCount = fn.params().get(3);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR
                || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) {
            return null;
        }
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null || loop.phis().size() != 1) return null;
        String indVar = g.indVar();

        int loadCount = 0;
        int lastLoadIdx = -1;
        int storeIdx = -1;
        Store store = null;
        Map<String, String> loadToBase = new HashMap<>();
        String matchedOp = null;
        String matchedDest = null;
        IrOperand opLhs = null;
        IrOperand opRhs = null;

        List<IrInst> insts = loop.instructions();
        for (int i = 0; i < insts.size(); i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp || isTrappingIntDiv(inst)) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F32 || !ld.isPlain()) return null;
                loadCount++;
                lastLoadIdx = i;
                String base = resolveBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || loadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F32 || !st.isPlain() || store != null) return null;
                store = st;
                storeIdx = i;
            } else if (inst instanceof BinOp b && b.type().isFloat()) {
                String op = switch (b.op()) {
                    case "fadd" -> "addLoop";
                    case "fsub" -> "subLoop";
                    case "fmul" -> "mulLoop";
                    default -> null;
                };
                if (op == null || b.type() != IrType.F32 || matchedOp != null) return null;
                matchedOp = op;
                matchedDest = b.dest();
                opLhs = b.lhs();
                opRhs = b.rhs();
            } else if (inst instanceof Call call) {
                if (call.dest() == null || call.retType() != IrType.F32 || call.args().size() != 2 || matchedOp != null) {
                    return null;
                }
                String c = call.callee();
                String op = c.equals("llvm.minnum.f32") ? "minLoop"
                        : c.equals("llvm.maxnum.f32") ? "maxLoop" : null;
                if (op == null) return null;
                // VectorSupport min/max are not NaN-equivalent to LLVM minnum/maxnum unless nnan is proven.
                if (!FastMath.has(call.fastMathFlags(), FastMath.NNAN)) return null;
                matchedOp = op;
                matchedDest = call.dest();
                opLhs = call.args().get(0);
                opRhs = call.args().get(1);
            }
        }
        if (loadCount != 2 || store == null || storeIdx <= lastLoadIdx || matchedOp == null || matchedDest == null) {
            return null;
        }
        if (!(opLhs instanceof Var lv) || !(opRhs instanceof Var rv)) return null;
        String baseL = loadToBase.get(lv.name());
        String baseR = loadToBase.get(rv.name());
        if (baseL == null || baseR == null) return null;

        boolean exactOrder = baseL.equals(pA.name()) && baseR.equals(pB.name());
        boolean swappedOrder = baseL.equals(pB.name()) && baseR.equals(pA.name());
        boolean commutative = !matchedOp.equals("subLoop");
        if (!exactOrder && !(commutative && swappedOrder)) {
            return null;
        }
        if (!usesBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        if (!isVar(store.value(), matchedDest)) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateSkipPath(cfg, false, g.exitLabel())) return null;

        MethodHandle mh = vectorHandleForPattern(matchedOp);
        if (mh == null) return null;
        return new Result(Optional.of(mh), Report.matched(matchedOp));
    }

    private static Result tryMatchFma(IrFunction fn, Cfg cfg) {
        if (!IntrinsicFloat8.hasVectorizedFma()) return null;
        if (fn.returnType() != IrType.VOID || fn.params().size() != 5) return null;
        IrParam pA = fn.params().get(0);
        IrParam pB = fn.params().get(1);
        IrParam pC = fn.params().get(2);
        IrParam pOut = fn.params().get(3);
        IrParam pCount = fn.params().get(4);
        if (pA.type() != IrType.PTR || pB.type() != IrType.PTR || pC.type() != IrType.PTR
                || pOut.type() != IrType.PTR || pCount.type() != IrType.I32) {
            return null;
        }
        if (!hasSafeEntryGuard(cfg, pCount.name())) return null;

        IrBlock loop = cfg.loop();
        GuardedLoop g = findGuardedLoop(cfg, pCount.name());
        if (g == null || loop.phis().size() != 1) return null;
        String indVar = g.indVar();

        int loadCount = 0;
        int lastLoadIdx = -1;
        int storeIdx = -1;
        Store store = null;
        Map<String, String> loadToBase = new HashMap<>();
        Call fmaCall = null;

        List<IrInst> insts = loop.instructions();
        for (int i = 0; i < insts.size(); i++) {
            IrInst inst = insts.get(i);
            if (inst instanceof FNeg || inst instanceof Select || inst instanceof FCmp
                    || isTrappingIntDiv(inst)
                    || (inst instanceof BinOp b && b.type().isFloat())) {
                return null;
            }
            if (inst instanceof Load ld) {
                if (ld.type() != IrType.F32 || !ld.isPlain()) return null;
                loadCount++;
                lastLoadIdx = i;
                String base = resolveBaseAndIndex(loop, ld.addr(), fn.params(), indVar);
                if (base == null || loadToBase.putIfAbsent(ld.dest(), base) != null) return null;
            } else if (inst instanceof Store st) {
                if (st.type() != IrType.F32 || !st.isPlain() || store != null) return null;
                store = st;
                storeIdx = i;
            } else if (inst instanceof Call call) {
                String c = call.callee();
                if (fmaCall == null && call.dest() != null && call.retType() == IrType.F32 && call.args().size() == 3
                        && (c.equals("llvm.fma.f32") || c.equals("llvm.fmuladd.f32"))) {
                    fmaCall = call;
                } else {
                    return null;
                }
            }
        }
        if (loadCount != 3 || store == null || storeIdx <= lastLoadIdx || fmaCall == null) return null;
        if (!(fmaCall.args().get(0) instanceof Var v0)
                || !(fmaCall.args().get(1) instanceof Var v1)
                || !(fmaCall.args().get(2) instanceof Var v2)) {
            return null;
        }
        String b0 = loadToBase.get(v0.name());
        String b1 = loadToBase.get(v1.name());
        String b2 = loadToBase.get(v2.name());
        if (b0 == null || b1 == null || b2 == null) return null;

        boolean mulMatches = (b0.equals(pA.name()) && b1.equals(pB.name()))
                || (b0.equals(pB.name()) && b1.equals(pA.name()));
        if (!mulMatches || !b2.equals(pC.name())) return null;
        if (!usesBaseAndIndex(loop, store.addr(), pOut.name(), indVar)) return null;
        if (!isVar(store.value(), fmaCall.dest())) return null;
        if (!isCleanVoidExit(cfg, g.exitLabel())) return null;
        if (!validateSkipPath(cfg, false, g.exitLabel())) return null;

        return new Result(Optional.of(FMA_LOOP), Report.matched("fmaLoop"));
    }

    private static Cfg analyzeCfg(IrFunction fn) {
        if (fn.blocks().isEmpty()) return null;
        Map<String, IrBlock> byLabel = new LinkedHashMap<>();
        for (IrBlock b : fn.blocks()) {
            if (byLabel.putIfAbsent(b.label(), b) != null) return null;
        }
        IrBlock entry = fn.blocks().get(0);
        Set<String> reachable = computeReachable(byLabel, entry.label());
        IrBlock loop = findSingleSelfLoop(byLabel, reachable);
        if (loop == null || entry.label().equals(loop.label())) return null;
        if (hasOtherCycle(byLabel, entry.label(), loop.label())) return null;

        for (String lbl : reachable) {
            if (lbl.equals(loop.label())) continue;
            IrBlock b = byLabel.get(lbl);
            if (b == null) return null;
            for (IrInst inst : b.instructions()) {
                if (isUnsafeNonLoopInst(inst)) return null;
            }
        }

        IrBlock cur = entry;
        List<IrBlock> preGuardBlocks = new ArrayList<>();
        Set<String> preGuardVisited = new HashSet<>();
        while (cur.terminator() instanceof Br br) {
            if (!preGuardVisited.add(cur.label())) return null;
            if (br.target().equals(loop.label())) return null;
            preGuardBlocks.add(cur);
            cur = byLabel.get(br.target());
            if (cur == null) return null;
        }
        if (cur.label().equals(loop.label()) || !(cur.terminator() instanceof CondBr cbr)) {
            return null;
        }
        preGuardBlocks.add(cur);

        boolean tToLoop = canReach(byLabel, cbr.trueTarget(), loop.label());
        boolean fToLoop = canReach(byLabel, cbr.falseTarget(), loop.label());
        if (tToLoop == fToLoop) return null;

        String loopSide = tToLoop ? cbr.trueTarget() : cbr.falseTarget();
        String skipSide = tToLoop ? cbr.falseTarget() : cbr.trueTarget();
        if (!reachesLoopUnconditionally(byLabel, loopSide, loop.label())) return null;

        return new Cfg(entry, loop, byLabel, reachable, preGuardBlocks, cur, tToLoop, loopSide, skipSide);
    }

    private static Set<String> computeReachable(Map<String, IrBlock> byLabel, String entryLabel) {
        Set<String> reachable = new HashSet<>();
        Deque<String> work = new ArrayDeque<>();
        reachable.add(entryLabel);
        work.add(entryLabel);
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            IrBlock b = byLabel.get(lbl);
            if (b == null) continue;
            for (String succ : successors(b.terminator())) {
                if (reachable.add(succ)) work.add(succ);
            }
        }
        return reachable;
    }

    private static IrBlock findSingleSelfLoop(Map<String, IrBlock> byLabel, Set<String> reachable) {
        IrBlock found = null;
        for (String lbl : reachable) {
            IrBlock b = byLabel.get(lbl);
            if (b == null) continue;
            if (b.terminator() instanceof Br br && br.target().equals(lbl)) {
                return null;
            }
            if (b.terminator() instanceof CondBr cbr) {
                boolean tSelf = cbr.trueTarget().equals(lbl);
                boolean fSelf = cbr.falseTarget().equals(lbl);
                if (tSelf && fSelf) return null;
                if (tSelf || fSelf) {
                    if (found != null) return null;
                    found = b;
                }
            }
        }
        return found;
    }

    private static boolean hasOtherCycle(Map<String, IrBlock> byLabel, String entryLabel, String loopLabel) {
        Map<String, Integer> color = new HashMap<>();
        Deque<String> stack = new ArrayDeque<>();
        Deque<Integer> idxStack = new ArrayDeque<>();
        color.put(entryLabel, 1);
        stack.push(entryLabel);
        idxStack.push(0);
        while (!stack.isEmpty()) {
            String u = stack.peek();
            int idx = idxStack.pop();
            IrBlock ub = byLabel.get(u);
            List<String> succs = ub == null ? List.of() : successors(ub.terminator());
            if (idx < succs.size()) {
                idxStack.push(idx + 1);
                String v = succs.get(idx);
                if (u.equals(loopLabel) && v.equals(loopLabel)) continue;
                int c = color.getOrDefault(v, 0);
                if (c == 1) return true;
                if (c == 0 && byLabel.containsKey(v)) {
                    color.put(v, 1);
                    stack.push(v);
                    idxStack.push(0);
                }
            } else {
                stack.pop();
                color.put(u, 2);
            }
        }
        return false;
    }

    private static List<String> successors(IrTerminator term) {
        return switch (term) {
            case Br br -> List.of(br.target());
            case CondBr cbr -> List.of(cbr.trueTarget(), cbr.falseTarget());
            case Ret ignored -> List.of();
            case Unreachable ignored -> List.of();
        };
    }

    private static boolean isTrappingIntDiv(IrInst inst) {
        if (inst instanceof BinOp b) {
            return switch (b.op()) {
                case "sdiv", "srem", "udiv", "urem" -> true;
                default -> false;
            };
        }
        return false;
    }

    private static boolean isUnsafeNonLoopInst(IrInst inst) {
        return inst instanceof Load || inst instanceof Store || inst instanceof Call || isTrappingIntDiv(inst);
    }

    private static boolean reachesLoopUnconditionally(Map<String, IrBlock> byLabel, String fromLabel, String loopLabel) {
        Set<String> seen = new HashSet<>();
        String cur = fromLabel;
        while (!cur.equals(loopLabel)) {
            if (!seen.add(cur)) return false;
            IrBlock b = byLabel.get(cur);
            if (b == null || !(b.terminator() instanceof Br br)) return false;
            cur = br.target();
        }
        return true;
    }

    private static boolean canReach(Map<String, IrBlock> byLabel, String fromLabel, String targetLabel) {
        Deque<String> work = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        work.add(fromLabel);
        visited.add(fromLabel);
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            if (lbl.equals(targetLabel)) return true;
            IrBlock b = byLabel.get(lbl);
            if (b == null) continue;
            for (String succ : successors(b.terminator())) {
                if (visited.add(succ)) work.add(succ);
            }
        }
        return false;
    }

    private static GuardedLoop findGuardedLoop(Cfg cfg, String countParam) {
        IrBlock loop = cfg.loop();
        CondBr cbr = (CondBr) loop.terminator();
        boolean loopsWhenTrue = cbr.trueTarget().equals(loop.label());
        String exitLabel = loopsWhenTrue ? cbr.falseTarget() : cbr.trueTarget();
        for (IrPhi phi : loop.phis()) {
            if (phi.type() != IrType.I32 && phi.type() != IrType.I64) continue;
            boolean startsAtZero = true;
            boolean hasNonSelf = false;
            boolean hasSelf = false;
            boolean invalidPhi = false;
            String backVal = null;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(loop.label())) {
                    hasSelf = true;
                    if (inc.value() instanceof Var v && (backVal == null || backVal.equals(v.name()))) {
                        backVal = v.name();
                    } else {
                        invalidPhi = true;
                        break;
                    }
                } else {
                    hasNonSelf = true;
                    if (!isIntConst(inc.value(), 0L)) {
                        startsAtZero = false;
                        break;
                    }
                }
            }
            if (invalidPhi || !hasNonSelf || !hasSelf || !startsAtZero || backVal == null || backVal.equals(phi.dest())) {
                continue;
            }
            int stepCount = 0;
            boolean validBound = false;
            for (IrInst inst : loop.instructions()) {
                if (inst instanceof BinOp b && b.dest().equals(backVal)) {
                    if (b.op().equals("add") && b.type() == phi.type()
                            && ((isVar(b.lhs(), phi.dest()) && isIntConst(b.rhs(), 1L))
                            || (isIntConst(b.lhs(), 1L) && isVar(b.rhs(), phi.dest())))) {
                        stepCount++;
                    } else {
                        stepCount = 2;
                    }
                }
                if (inst instanceof ICmp cmp && cmp.type() == phi.type() && isVar(cbr.cond(), cmp.dest())) {
                    if (isVar(cmp.lhs(), backVal)
                            && cmp.rhs() instanceof Var rv
                            && isSameOrExtOf(cfg, rv.name(), countParam, cmp.type())) {
                        if (loopsWhenTrue && (cmp.pred().equals("slt") || cmp.pred().equals("ult") || cmp.pred().equals("ne"))) {
                            validBound = true;
                        } else if (!loopsWhenTrue && (cmp.pred().equals("eq") || cmp.pred().equals("sge") || cmp.pred().equals("uge"))) {
                            validBound = true;
                        }
                    } else if (isVar(cmp.rhs(), backVal)
                            && cmp.lhs() instanceof Var lv
                            && isSameOrExtOf(cfg, lv.name(), countParam, cmp.type())) {
                        if (loopsWhenTrue && (cmp.pred().equals("sgt") || cmp.pred().equals("ugt") || cmp.pred().equals("ne"))) {
                            validBound = true;
                        } else if (!loopsWhenTrue && (cmp.pred().equals("eq") || cmp.pred().equals("sle") || cmp.pred().equals("ule"))) {
                            validBound = true;
                        }
                    }
                }
            }
            if (stepCount == 1 && validBound) return new GuardedLoop(phi.dest(), exitLabel);
        }
        return null;
    }

    private static boolean hasSafeEntryGuard(Cfg cfg, String countParam) {
        CondBr cbr = (CondBr) cfg.guard().terminator();
        return isPositiveCountGuard(cfg, cbr.cond(), countParam, cfg.loopWhenTrue());
    }

    private static boolean isPositiveCountGuard(Cfg cfg, IrOperand cond, String countParam, boolean loopWhenTrue) {
        if (!(cond instanceof Var cv)) return false;
        ICmp match = null;
        for (IrBlock b : cfg.preGuardBlocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof ICmp cmp && cmp.dest().equals(cv.name())) {
                    if (match != null) return false;
                    match = cmp;
                }
            }
        }
        if (match == null) return false;

        boolean lhsIsCount = match.lhs() instanceof Var lv
                && isSameOrSextOf(cfg.preGuardBlocks(), lv.name(), countParam, match.type());
        boolean rhsIsCount = match.rhs() instanceof Var rv
                && isSameOrSextOf(cfg.preGuardBlocks(), rv.name(), countParam, match.type());
        boolean lhsZero = isIntConst(match.lhs(), 0L);
        boolean rhsZero = isIntConst(match.rhs(), 0L);
        boolean lhsOne = isIntConst(match.lhs(), 1L);
        boolean rhsOne = isIntConst(match.rhs(), 1L);
        String pred = match.pred();

        if (lhsIsCount && rhsZero) {
            return loopWhenTrue ? pred.equals("sgt") : pred.equals("sle");
        }
        if (lhsZero && rhsIsCount) {
            return loopWhenTrue ? pred.equals("slt") : pred.equals("sge");
        }
        if (lhsIsCount && rhsOne) {
            return loopWhenTrue ? pred.equals("sge") : pred.equals("slt");
        }
        if (lhsOne && rhsIsCount) {
            return loopWhenTrue ? pred.equals("sle") : pred.equals("sgt");
        }
        return false;
    }

    private static boolean validateSkipPath(Cfg cfg, boolean isSum, String exitLabel) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        Set<String> trampolineLabels = er.trampolineLabels();
        String retLabel = er.retBlock().label();
        Deque<String> work = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        work.add(cfg.skipSide());
        visited.add(cfg.skipSide());
        while (!work.isEmpty()) {
            String lbl = work.removeFirst();
            if (lbl.equals(cfg.loop().label())) return false;
            if (trampolineLabels.contains(lbl)) return false;
            IrBlock b = cfg.byLabel().get(lbl);
            if (b == null) return false;
            switch (b.terminator()) {
                case Br br -> {
                    if (visited.add(br.target())) work.add(br.target());
                }
                case CondBr cbr -> {
                    if (visited.add(cbr.trueTarget())) work.add(cbr.trueTarget());
                    if (visited.add(cbr.falseTarget())) work.add(cbr.falseTarget());
                }
                case Unreachable ignored -> {
                    return false;
                }
                case Ret ret -> {
                    if (isSum) {
                        if (!lbl.equals(retLabel)
                                && (ret.type() != IrType.F32 || ret.value() == null || !returnsPositiveZero(b, ret.value()))) {
                            return false;
                        }
                    } else {
                        if (!b.phis().isEmpty() || ret.type() != IrType.VOID || ret.value() != null) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    private static boolean returnsPositiveZero(IrBlock block, IrOperand rv) {
        if (rv instanceof FloatConst fc) {
            return fc.isPositiveZero();
        }
        if (rv instanceof Var v) {
            for (IrPhi phi : block.phis()) {
                if (!phi.dest().equals(v.name())) continue;
                boolean sawIncoming = false;
                for (IrIncoming inc : phi.incomings()) {
                    sawIncoming = true;
                    if (!(inc.value() instanceof FloatConst fc) || !fc.isPositiveZero()) {
                        return false;
                    }
                }
                return sawIncoming;
            }
        }
        return false;
    }

    private static ExitResolution resolveExitBlock(Cfg cfg, String loopLabel, String exitLabel) {
        Set<String> visited = new HashSet<>();
        Set<String> trampolineLabels = new HashSet<>();
        String curLabel = exitLabel;
        String lastPred = loopLabel;
        while (true) {
            if (!visited.add(curLabel)) return null;
            IrBlock cur = cfg.byLabel().get(curLabel);
            if (cur == null) return null;
            if (cur.instructions().isEmpty() && cur.phis().isEmpty() && cur.terminator() instanceof Br br) {
                trampolineLabels.add(curLabel);
                lastPred = curLabel;
                curLabel = br.target();
                continue;
            }
            return new ExitResolution(cur, lastPred, trampolineLabels);
        }
    }

    private static boolean isCleanVoidExit(Cfg cfg, String exitLabel) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        IrBlock exit = er.retBlock();
        if (!exit.instructions().isEmpty() || !exit.phis().isEmpty()) return false;
        return exit.terminator() instanceof Ret ret && ret.type() == IrType.VOID && ret.value() == null;
    }

    private static boolean exitReturnsAccumulator(Cfg cfg, String exitLabel, String faddDest) {
        ExitResolution er = resolveExitBlock(cfg, cfg.loop().label(), exitLabel);
        if (er == null) return false;
        IrBlock exit = er.retBlock();
        if (!exit.instructions().isEmpty()) return false;
        if (!(exit.terminator() instanceof Ret ret) || ret.type() != IrType.F32 || ret.value() == null) return false;
        boolean skipReachesExit = canReach(cfg.byLabel(), cfg.skipSide(), exit.label());
        IrOperand rv = ret.value();
        if (isVar(rv, faddDest)) {
            return !skipReachesExit && exit.phis().isEmpty();
        }
        if (rv instanceof Var v) {
            if (exit.phis().size() != 1) return false;
            IrPhi phi = exit.phis().get(0);
            if (!phi.dest().equals(v.name())) return false;
            boolean sawLoopIncoming = false;
            boolean sawOtherIncoming = false;
            for (IrIncoming inc : phi.incomings()) {
                if (inc.predLabel().equals(er.lastPred())) {
                    if (!isVar(inc.value(), faddDest)) return false;
                    sawLoopIncoming = true;
                } else {
                    if (!(inc.value() instanceof FloatConst fc) || !fc.isPositiveZero()) return false;
                    sawOtherIncoming = true;
                }
            }
            return sawLoopIncoming && (!skipReachesExit || sawOtherIncoming);
        }
        return false;
    }

    private static boolean isSameOrSextOf(List<IrBlock> blocks, String varName, String targetParam, IrType expectedType) {
        if (varName.equals(targetParam)) {
            return expectedType == IrType.I32;
        }
        if (expectedType != IrType.I64) {
            return false;
        }
        Cast match = null;
        int defs = 0;
        for (IrBlock block : blocks) {
            for (IrPhi phi : block.phis()) {
                if (phi.dest().equals(varName)) return false;
            }
            for (IrInst inst : block.instructions()) {
                String dest = instDest(inst);
                if (dest == null || !dest.equals(varName)) continue;
                defs++;
                if (inst instanceof Cast c && c.op().equals("sext")
                        && c.srcType() == IrType.I32
                        && c.dstType() == IrType.I64
                        && isVar(c.value(), targetParam)) {
                    match = c;
                } else {
                    return false;
                }
            }
        }
        return defs == 1 && match != null;
    }

    private static boolean isSameOrExtOf(Cfg cfg, String varName, String targetParam, IrType expectedType) {
        if (varName.equals(targetParam)) {
            return expectedType == IrType.I32;
        }
        if (expectedType != IrType.I64) {
            return false;
        }
        Cast match = null;
        int defs = 0;
        for (String lbl : cfg.reachable()) {
            IrBlock block = cfg.byLabel().get(lbl);
            if (block == null) continue;
            for (IrPhi phi : block.phis()) {
                if (phi.dest().equals(varName)) return false;
            }
            for (IrInst inst : block.instructions()) {
                String dest = instDest(inst);
                if (dest == null || !dest.equals(varName)) continue;
                defs++;
                if (inst instanceof Cast c && (c.op().equals("zext") || c.op().equals("sext"))
                        && c.srcType() == IrType.I32
                        && c.dstType() == IrType.I64
                        && isVar(c.value(), targetParam)) {
                    match = c;
                } else {
                    return false;
                }
            }
        }
        return defs == 1 && match != null;
    }

    private static String instDest(IrInst inst) {
        return switch (inst) {
            case BinOp b -> b.dest();
            case FNeg fn -> fn.dest();
            case ICmp c -> c.dest();
            case FCmp c -> c.dest();
            case Cast c -> c.dest();
            case Select s -> s.dest();
            case Gep g -> g.dest();
            case Load ld -> ld.dest();
            case Store ignored -> null;
            case Call c -> c.dest();
        };
    }

    private static boolean usesBaseAndIndex(IrBlock loop, IrOperand addr, String paramName, String indVar) {
        if (!(addr instanceof Var av)) return false;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name())
                    && isVar(g.base(), paramName)
                    && isFloatElementIndex(loop, g, indVar)) {
                return true;
            }
        }
        return false;
    }

    private static String resolveBaseAndIndex(IrBlock loop, IrOperand addr, List<IrParam> params, String indVar) {
        if (!(addr instanceof Var av)) return null;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Gep g && g.dest().equals(av.name())
                    && g.base() instanceof Var bv
                    && isFloatElementIndex(loop, g, indVar)) {
                for (IrParam p : params) {
                    if (p.name().equals(bv.name()) && p.type() == IrType.PTR) {
                        return p.name();
                    }
                }
            }
        }
        return null;
    }

    private static boolean isFloatElementIndex(IrBlock loop, Gep g, String indVar) {
        if (g.strideBytes() == Float.BYTES && isVarOrExt(loop, g.index(), indVar)) {
            return true;
        }
        if (g.strideBytes() == 1 && g.index() instanceof Var iv) {
            return isScaledIndexVar(loop, iv.name(), indVar, Float.BYTES);
        }
        return false;
    }

    private static boolean isScaledIndexVar(IrBlock loop, String idxName, String indVar, int scaleBytes) {
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof BinOp b && b.dest().equals(idxName)) {
                if (b.op().equals("mul") && isIntConst(b.rhs(), scaleBytes) && isVarOrExt(loop, b.lhs(), indVar)) {
                    return true;
                }
                if (b.op().equals("mul") && isIntConst(b.lhs(), scaleBytes) && isVarOrExt(loop, b.rhs(), indVar)) {
                    return true;
                }
                if (b.op().equals("shl") && isPowerOfTwo(scaleBytes) && isIntConst(b.rhs(), Integer.numberOfTrailingZeros(scaleBytes))
                        && isVarOrExt(loop, b.lhs(), indVar)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isPowerOfTwo(int v) {
        return v > 0 && (v & (v - 1)) == 0;
    }

    private static boolean isVarOrExt(IrBlock loop, IrOperand op, String indVar) {
        if (!(op instanceof Var v)) return false;
        if (v.name().equals(indVar)) return true;
        for (IrInst inst : loop.instructions()) {
            if (inst instanceof Cast c && c.dest().equals(v.name())
                    && (c.op().equals("zext") || c.op().equals("sext"))
                    && c.srcType() == IrType.I32
                    && c.dstType() == IrType.I64
                    && isVar(c.value(), indVar)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIntConst(IrOperand op, long expected) {
        return op instanceof IntConst ic && ic.value() == expected;
    }

    private static boolean isVar(IrOperand op, String name) {
        return op instanceof Var v && v.name().equals(name);
    }
}
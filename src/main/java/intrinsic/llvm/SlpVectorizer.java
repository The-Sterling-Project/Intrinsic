package intrinsic.llvm;

import intrinsic.eval.ProfitabilityModel;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.FastMath;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Call;
import intrinsic.llvm.LlvmIr.FCmp;
import intrinsic.llvm.LlvmIr.FloatConst;
import intrinsic.llvm.LlvmIr.Gep;
import intrinsic.llvm.LlvmIr.ICmp;
import intrinsic.llvm.LlvmIr.IntConst;
import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrInst;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrTerminator;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.LlvmIr.Load;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.vector.ExprNode;
import intrinsic.vector.SlpKernelSpec;
import intrinsic.vector.SlpNode;
import intrinsic.vector.SlpStorePack;
import intrinsic.vector.VectorKernelGenerator;
import java.lang.invoke.MethodHandle;
import java.util.*;

public final class SlpVectorizer {
    private SlpVectorizer() {
    }

    private record AccessEvent(long byteOffset, int byteSize, int order) {}

    private record Addr(int ptrParamIndex, long byteOffset) {}

    private record StoreEntry(Store store, Addr addr, int order) {}

    private static final class BuildStats {
        int opsPerElem;
        int contigLoads;
        int gathers;
        int broadcasts;
        int reductions;
        int earliestLoadOrder = Integer.MAX_VALUE;
        final Set<Integer> readPtrParams = new HashSet<>();
        final Set<String> memoryPacks = new HashSet<>();
    }

    private static final class BlockContext {
        final IrFunction fn;
        final Map<String, IrInst> defs = new HashMap<>();
        final Map<String, Integer> instOrder = new HashMap<>();
        final Map<String, Integer> ptrParams = new HashMap<>();
        final Map<String, Integer> scalarParams = new HashMap<>();
        final List<StoreEntry> stores = new ArrayList<>();
        boolean hasUnresolvedStore = false;
        final Set<Integer> allWritePtrParams = new HashSet<>();
        final Map<Integer, Integer> firstStoreOrderByPtr = new HashMap<>();
        final Map<Integer, List<AccessEvent>> loadsByPtr = new HashMap<>();
        final Map<Integer, List<AccessEvent>> storesByPtr = new HashMap<>();
        boolean hasUnknownCall;
        boolean hasNonPlainLoad;

        BlockContext(IrFunction fn, IrBlock block) {
            this.fn = fn;
            List<IrParam> params = fn.params();
            for (int i = 0; i < params.size(); i++) {
                IrParam p = params.get(i);
                if (p.type() == IrType.PTR) {
                    ptrParams.put(p.name(), i);
                } else {
                    scalarParams.put(p.name(), i);
                }
            }
            List<IrInst> insts = block.instructions();
            for (int i = 0; i < insts.size(); i++) {
                IrInst inst = insts.get(i);
                if (inst instanceof BinOp b) {
                    defs.put(b.dest(), b);
                    instOrder.put(b.dest(), i);
                } else if (inst instanceof FCmp fc) {
                    defs.put(fc.dest(), fc);
                    instOrder.put(fc.dest(), i);
                } else if (inst instanceof ICmp ic) {
                    defs.put(ic.dest(), ic);
                    instOrder.put(ic.dest(), i);
                } else if (inst instanceof Select s) {
                    defs.put(s.dest(), s);
                    instOrder.put(s.dest(), i);
                } else if (inst instanceof Gep g) {
                    defs.put(g.dest(), g);
                    instOrder.put(g.dest(), i);
                } else if (inst instanceof Load l) {
                    if (!l.isPlain()) {
                        hasNonPlainLoad = true;
                    }
                    defs.put(l.dest(), l);
                    instOrder.put(l.dest(), i);
                    Addr addr = resolveAddr(l.addr());
                    if (addr != null) {
                        loadsByPtr.computeIfAbsent(addr.ptrParamIndex(), k -> new ArrayList<>())
                                .add(new AccessEvent(addr.byteOffset(), l.type().byteSize, i));
                    }
                } else if (inst instanceof Call c) {
                    if (c.dest() != null) {
                        defs.put(c.dest(), c);
                        instOrder.put(c.dest(), i);
                    }
                    if (!isSupportedIntrinsic(c.callee())) {
                        hasUnknownCall = true;
                    }
                } else if (inst instanceof Store st) {
                    Addr addr = resolveAddr(st.addr());
                    if (addr != null) {
                        stores.add(new StoreEntry(st, addr, i));
                        allWritePtrParams.add(addr.ptrParamIndex());
                        firstStoreOrderByPtr.merge(addr.ptrParamIndex(), i, Math::min);
                        storesByPtr.computeIfAbsent(addr.ptrParamIndex(), k -> new ArrayList<>())
                                .add(new AccessEvent(addr.byteOffset(), st.type().byteSize, i));
                    } else {
                        hasUnresolvedStore = true;
                    }
                }
            }
        }

        Addr resolveAddr(IrOperand operand) {
            if (!(operand instanceof Var v)) {
                return null;
            }
            Integer pIdx = ptrParams.get(v.name());
            if (pIdx != null) {
                return new Addr(pIdx, 0L);
            }
            IrInst def = defs.get(v.name());
            if (def instanceof Gep g && g.index() instanceof IntConst ic) {
                Addr base = resolveAddr(g.base());
                if (base != null) {
                    try {
                        long delta = Math.multiplyExact(ic.type().narrowSigned(ic.value()), (long) g.strideBytes());
                        long offset = Math.addExact(base.byteOffset(), delta);
                        return new Addr(base.ptrParamIndex(), offset);
                    } catch (ArithmeticException overflow) {
                        return null;
                    }
                }
            }
            return null;
        }
    }

    public static HyperLane.Result tryVectorize(IrFunction fn) {
        if (fn == null || fn.blocks().isEmpty()) {
            return null;
        }
        if (!isStraightLine(fn)) {
            return null;
        }

        IrBlock block = fn.blocks().get(0);
        if (fn.blocks().size() > 1) {
            // multi-block straight-line DAG without loops: pick the block carrying stores or return
            block = selectMainStraightLineBlock(fn);
            if (block == null) {
                return null;
            }
            for (IrBlock other : fn.blocks()) {
                if (other == block) continue;
                for (IrInst inst : other.instructions()) {
                    if (inst instanceof Store
                            || (inst instanceof Load l && !l.isPlain())
                            || (inst instanceof Call c && !isSupportedIntrinsic(c.callee()))) {
                        return null;
                    }
                }
            }
        }

        BlockContext ctx = new BlockContext(fn, block);
        if (ctx.hasUnknownCall || ctx.hasUnresolvedStore || ctx.hasNonPlainLoad) {
            return null;
        }

        int[] paramTags = buildParamTags(fn);
        if (paramTags == null) {
            return null;
        }

        List<SlpStorePack> storePacks = new ArrayList<>();
        Set<Store> consumedStores = new HashSet<>();
        VectorKernelGenerator.ElementType elemType = null;
        int maxLanes = 0;
        BuildStats totalStats = new BuildStats();
        Set<Integer> writePtrParams = new HashSet<>();

        // seed 1: adjacent store packs
        Map<String, List<StoreEntry>> byPtrAndType = new HashMap<>();
        for (StoreEntry se : ctx.stores) {
            if (!se.store().isPlain()) {
                continue;
            }
            VectorKernelGenerator.ElementType et = toElemType(se.store().type());
            if (et == null) {
                continue;
            }
            String key = se.addr().ptrParamIndex() + ":" + et.name();
            byPtrAndType.computeIfAbsent(key, k -> new ArrayList<>()).add(se);
        }

        List<String> keys = new ArrayList<>(byPtrAndType.keySet());
        keys.sort(String::compareTo);
        for (String key : keys) {
            List<StoreEntry> group = byPtrAndType.get(key);
            group.sort(Comparator.comparingLong(e -> e.addr().byteOffset()));
            VectorKernelGenerator.ElementType groupType = toElemType(group.get(0).store().type());
            int[] widths = (groupType == VectorKernelGenerator.ElementType.F32
                    || groupType == VectorKernelGenerator.ElementType.I32)
                    ? new int[]{8, 4} : new int[]{4};

            int pos = 0;
            while (pos < group.size()) {
                boolean matched = false;
                for (int wi = 0; wi < widths.length; wi++) {
                    int w = widths[wi];
                    if (pos + w > group.size()) {
                        continue;
                    }
                    long baseOff = group.get(pos).addr().byteOffset();
                    long step = Objects.requireNonNull(groupType).byteSize;
                    boolean contig = true;
                    for (int lane = 1; lane < w; lane++) {
                        if (group.get(pos + lane).addr().byteOffset() != baseOff + lane * step) {
                            contig = false;
                            break;
                        }
                    }
                    if (!contig) {
                        continue;
                    }
                    List<StoreEntry> slice = group.subList(pos, pos + w);
                    if (!hasNoInterveningStore(ctx, slice)) {
                        continue;
                    }

                    IrOperand[] vals = new IrOperand[w];
                    for (int lane = 0; lane < w; lane++) {
                        vals[lane] = slice.get(lane).store().value();
                    }

                    BuildStats stats = new BuildStats();
                    SlpNode root = buildSlpTree(ctx, vals, groupType, stats);
                    if (root == null) {
                        // check if each stored lane is itself a horizontal reduction (e.g. 4x4 mat-vec)
                        stats = new BuildStats();
                        root = tryBuildPackedReductions(ctx, vals, groupType, stats);
                    }
                    if (root != null) {
                        if (elemType == null) {
                            elemType = groupType;
                        }
                        if (elemType != groupType) {
                            continue;
                        }
                        int minOrder = Integer.MAX_VALUE;
                        int maxOrder = Integer.MIN_VALUE;
                        for (int lane = 0; lane < w; lane++) {
                            StoreEntry se = slice.get(lane);
                            consumedStores.add(se.store());
                            minOrder = Math.min(minOrder, se.order());
                            maxOrder = Math.max(maxOrder, se.order());
                        }
                        storePacks.add(new SlpStorePack(slice.get(0).addr().ptrParamIndex(), baseOff, w, root,
                                minOrder, maxOrder));
                        writePtrParams.add(slice.get(0).addr().ptrParamIndex());
                        maxLanes = Math.max(maxLanes, w);
                        totalStats.memoryPacks.add("S:" + slice.get(0).addr().ptrParamIndex() + ":" + baseOff);
                        mergeStats(totalStats, stats);
                        pos += w;
                        matched = true;
                        break;
                    }
                }
                if (!matched) {
                    pos++;
                }
            }
        }

        // seed 2: standalone horizontal reduction return
        SlpNode returnNode = null;
        int retTypeTag = -1;
        if (block.terminator() instanceof Ret(IrType type, IrOperand value) && value != null && type != IrType.VOID) {
            VectorKernelGenerator.ElementType retElem = toElemType(type);
            if (retElem != null && (elemType == null || elemType == retElem)) {
                BuildStats redStats = new BuildStats();
                SlpNode redNode = tryMatchHorizontalReduction(ctx, value, retElem, redStats);
                if (redNode != null) {
                    returnNode = redNode;
                    elemType = retElem;
                    retTypeTag = toParamTag(type);
                    maxLanes = Math.max(maxLanes, redNode.lanes);
                    mergeStats(totalStats, redStats);
                }
            }
        }

        if (storePacks.isEmpty() && returnNode == null) {
            return null;
        }
        if (returnNode == null && fn.returnType() != IrType.VOID) {
            return null;
        }
        if (elemType == null || maxLanes < 4) {
            return null;
        }
        // reject partial coverage when non-consumed plain stores remain in the block
        if (consumedStores.size() < ctx.stores.size()) {
            return null;
        }

        // preserve program instruction order across distinct store packs
        storePacks.sort(Comparator.comparingInt(SlpStorePack::minOrder));

        // check store-before-load aliasing safety and non-overlapping WAW store packs
        if (!isAliasSafe(ctx, totalStats, writePtrParams) || !hasOrderedWawStorePacks(fn, storePacks)) {
            return null;
        }

        boolean needsAliasCheck = needsAliasCheck(fn, totalStats.readPtrParams, writePtrParams);
        int opsPerElem = Math.max(1, totalStats.opsPerElem);
        int bytesMovedPerElem = Math.max(elemType.byteSize,
                (totalStats.contigLoads + totalStats.gathers + storePacks.size()) * elemType.byteSize);
        int liveInputs = Math.max(1, totalStats.contigLoads + totalStats.gathers);
        int liveConsts = totalStats.broadcasts;

        ProfitabilityModel.VectorProfitEstimate estimate = ProfitabilityModel.evaluateVectorKernel(
                new ProfitabilityModel.VectorKernelSpec(
                        toEvalElement(elemType),
                        ProfitabilityModel.OpClass.SLP_PACK,
                        maxLanes,
                        1,
                        opsPerElem,
                        bytesMovedPerElem,
                        liveInputs,
                        liveConsts,
                        needsAliasCheck,
                        totalStats.reductions > 0,
                        maxLanes));

        if (!estimate.profitable()) {
            return null;
        }
        int packCount = Math.max(1, storePacks.size() + (returnNode != null ? 1 : 0));
        int aliasGuards = (needsAliasCheck ? 1 : 0) + totalStats.gathers;
        int verticalOps = totalStats.reductions > 0
                ? Math.max(1, opsPerElem / totalStats.reductions)
                : opsPerElem;
        int memoryPackCount = totalStats.memoryPacks.size();
        if (!ProfitabilityModel.evaluateSlpBlock(
                toEvalElement(elemType),
                maxLanes,
                packCount,
                verticalOps,
                memoryPackCount,
                totalStats.reductions,
                aliasGuards)) {
            return null;
        }
        if (totalStats.gathers > 0 && opsPerElem < 2) {
            return null;
        }

        int[] readArr = toIntArray(totalStats.readPtrParams);
        int[] writeArr = toIntArray(writePtrParams);
        SlpKernelSpec spec = new SlpKernelSpec(
                elemType,
                paramTags,
                retTypeTag,
                maxLanes,
                storePacks.toArray(new SlpStorePack[0]),
                returnNode,
                needsAliasCheck,
                readArr,
                writeArr);

        try {
            Object emitter = emitterForElem(elemType);
            if (emitter == null) {
                return null;
            }
            MethodHandle mh = VectorKernelGenerator.emitSlpKernel(spec, (VectorKernelGenerator.IntrinsicEmitter) emitter);
            String pattern = "slp" + elemType.name() + "x" + maxLanes;
            String reason = "lowered straight-line block via SlpVectorizer (" + maxLanes + "-lane " + elemType.name() + ")";
            if (needsAliasCheck) {
                reason = reason + " (load-before-store safe)";
            }
            HyperLane.Report report = new HyperLane.Report(
                    true,
                    pattern,
                    maxLanes,
                    reason,
                    needsAliasCheck,
                    estimate.breakEvenN(),
                    estimate.arithmeticIntensity());
            return new HyperLane.Result(Optional.of(mh), report);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isStraightLine(IrFunction fn) {
        Map<String, IrBlock> byLabel = new HashMap<>();
        for (IrBlock b : fn.blocks()) {
            byLabel.put(b.label(), b);
        }
        Set<String> visiting = new HashSet<>();
        Set<String> visited = new HashSet<>();
        return !hasCycle(fn.blocks().get(0).label(), byLabel, visiting, visited);
    }

    private static boolean hasCycle(String label, Map<String, IrBlock> byLabel,
                                    Set<String> visiting, Set<String> visited) {
        if (visiting.contains(label)) {
            return true;
        }
        if (visited.contains(label)) {
            return false;
        }
        IrBlock b = byLabel.get(label);
        if (b == null) {
            return false;
        }
        visiting.add(label);
        IrTerminator t = b.terminator();
        if (t instanceof Br(String target)) {
            if (hasCycle(target, byLabel, visiting, visited)) return true;
        } else if (t instanceof LlvmIr.CondBr cb) {
            if (hasCycle(cb.trueTarget(), byLabel, visiting, visited)) return true;
            if (hasCycle(cb.falseTarget(), byLabel, visiting, visited)) return true;
        } else if (t instanceof LlvmIr.Switch sw) {
            if (hasCycle(sw.defaultTarget(), byLabel, visiting, visited)) return true;
            for (LlvmIr.SwitchCase c : sw.cases()) {
                if (hasCycle(c.target(), byLabel, visiting, visited)) return true;
            }
        }
        visiting.remove(label);
        visited.add(label);
        return false;
    }

    private static IrBlock selectMainStraightLineBlock(IrFunction fn) {
        Map<String, IrBlock> byLabel = new HashMap<>();
        for (IrBlock b : fn.blocks()) {
            if (!(b.terminator() instanceof Br) && !(b.terminator() instanceof Ret)) {
                return null;
            }
            if (!b.phis().isEmpty()) {
                return null;
            }
            byLabel.put(b.label(), b);
        }
        Set<String> reachable = new HashSet<>();
        IrBlock cur = fn.blocks().get(0);
        while (cur != null) {
            if (!reachable.add(cur.label())) {
                return null;
            }
            if (cur.terminator() instanceof Br(String target)) {
                cur = byLabel.get(target);
            } else {
                break;
            }
        }
        for (IrBlock b : fn.blocks()) {
            if (!reachable.contains(b.label())) {
                return null;
            }
        }
        IrBlock candidate = null;
        int blocksWithStores = 0;
        for (IrBlock b : fn.blocks()) {
            boolean hasStore = false;
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Store) {
                    hasStore = true;
                    break;
                }
            }
            if (hasStore) {
                blocksWithStores++;
                if (blocksWithStores > 1) {
                    return null;
                }
                candidate = b;
            } else if (candidate == null && b.terminator() instanceof Ret) {
                candidate = b;
            }
        }
        return candidate;
    }

    private static boolean hasNoInterveningStore(BlockContext ctx, List<StoreEntry> slice) {
        int minOrder = Integer.MAX_VALUE;
        int maxOrder = Integer.MIN_VALUE;
        Set<Store> sliceSet = new HashSet<>();
        for (StoreEntry se : slice) {
            sliceSet.add(se.store());
            minOrder = Math.min(minOrder, se.order());
            maxOrder = Math.max(maxOrder, se.order());
        }
        for (StoreEntry other : ctx.stores) {
            if (sliceSet.contains(other.store())) {
                continue;
            }
            if (other.order() > minOrder && other.order() < maxOrder) {
                return false;
            }
        }
        return true;
    }

    private static SlpNode tryBuildPackedReductions(BlockContext ctx, IrOperand[] vals,
                                                    VectorKernelGenerator.ElementType elemType,
                                                    BuildStats stats) {
        int w = vals.length;
        SlpNode[] laneNodes = new SlpNode[w];
        for (int i = 0; i < w; i++) {
            SlpNode r = tryMatchHorizontalReduction(ctx, vals[i], elemType, stats);
            if (r == null) {
                return null;
            }
            laneNodes[i] = r;
        }
        return SlpNode.packScalars(w, laneNodes);
    }

    private static SlpNode tryMatchHorizontalReduction(BlockContext ctx, IrOperand root,
                                                       VectorKernelGenerator.ElementType elemType,
                                                       BuildStats stats) {
        if (!(root instanceof Var v)) {
            return null;
        }
        IrInst def = ctx.defs.get(v.name());
        String reduceKind = extractReduceOp(def, elemType);
        if (reduceKind == null) {
            return null;
        }
        List<IrOperand> leaves = new ArrayList<>();
        collectReductionLeaves(ctx, root, reduceKind, elemType, leaves, new HashSet<>());
        int n = leaves.size();
        boolean validWidth = (elemType == VectorKernelGenerator.ElementType.F32
                || elemType == VectorKernelGenerator.ElementType.I32)
                ? (n == 8 || n == 4) : (n == 4);
        if (!validWidth) {
            return null;
        }
        int exprOp = reduceOpToExprOp(reduceKind);
        if (exprOp < 0) {
            return null;
        }
        SlpNode subtree = buildSlpTree(ctx, leaves.toArray(new IrOperand[0]), elemType, stats);
        if (subtree == null) {
            return null;
        }
        stats.reductions++;
        stats.opsPerElem += 1;
        return SlpNode.reduce(n, exprOp, subtree);
    }

    private static void collectReductionLeaves(BlockContext ctx, IrOperand op, String reduceKind,
                                               VectorKernelGenerator.ElementType elemType,
                                               List<IrOperand> out, Set<String> active) {
        if (op instanceof Var v && active.add(v.name())) {
            IrInst def = ctx.defs.get(v.name());
            String k = extractReduceOp(def, elemType);
            if (reduceKind.equals(k)) {
                if (def instanceof BinOp b) {
                    collectReductionLeaves(ctx, b.lhs(), reduceKind, elemType, out, active);
                    collectReductionLeaves(ctx, b.rhs(), reduceKind, elemType, out, active);
                    active.remove(v.name());
                    return;
                }
                if (def instanceof Call c && c.args().size() == 2) {
                    collectReductionLeaves(ctx, c.args().get(0), reduceKind, elemType, out, active);
                    collectReductionLeaves(ctx, c.args().get(1), reduceKind, elemType, out, active);
                    active.remove(v.name());
                    return;
                }
            }
            active.remove(v.name());
        }
        out.add(op);
    }

    private static String extractReduceOp(IrInst inst, VectorKernelGenerator.ElementType elemType) {
        if (inst instanceof BinOp b) {
            if (elemType == VectorKernelGenerator.ElementType.F32
                    || elemType == VectorKernelGenerator.ElementType.F64) {
                if (!FastMath.canReassociate(b.flags())) return null;
                if ("fadd".equals(b.op())) return "add";
                if ("fmul".equals(b.op())) return "mul";
            } else {
                if ("add".equals(b.op())) return "add";
                if ("mul".equals(b.op())) return "mul";
            }
        }
        if (inst instanceof Call c && c.args().size() == 2) {
            String callee = c.callee();
            if (callee.startsWith("llvm.smin.")) return "min";
            if (callee.startsWith("llvm.smax.")) return "max";
            if (FastMath.has(c.fastMathFlags(), FastMath.NNAN)) {
                if (callee.startsWith("llvm.minnum.")) return "min";
                if (callee.startsWith("llvm.maxnum.")) return "max";
            }
        }
        return null;
    }

    private static int reduceOpToExprOp(String reduceKind) {
        if ("add".equals(reduceKind)) return VectorKernelGenerator.EXPR_ADD;
        if ("mul".equals(reduceKind)) return VectorKernelGenerator.EXPR_MUL;
        if ("min".equals(reduceKind)) return VectorKernelGenerator.EXPR_MIN;
        if ("max".equals(reduceKind)) return VectorKernelGenerator.EXPR_MAX;
        return -1;
    }

    private static SlpNode buildSlpTree(BlockContext ctx, IrOperand[] ops,
                                        VectorKernelGenerator.ElementType elemType,
                                        BuildStats stats) {
        int w = ops.length;
        if (w == 0) {
            return null;
        }

        // check constant splat
        if (allSameConst(ops, elemType)) {
            stats.broadcasts++;
            return SlpNode.broadcastConst(w, constBits(ops[0], elemType));
        }

        // check scalar param splat
        if (allSameScalarParam(ctx, ops)) {
            Var v = (Var) ops[0];
            stats.broadcasts++;
            return SlpNode.broadcastParam(w, ctx.scalarParams.get(v.name()));
        }

        // all lanes must be Vars defined in this block
        IrInst[] defs = new IrInst[w];
        Set<String> packNames = new HashSet<>();
        for (int i = 0; i < w; i++) {
            if (!(ops[i] instanceof Var v)) {
                return null;
            }
            IrInst d = ctx.defs.get(v.name());
            if (d == null) {
                return null;
            }
            defs[i] = d;
            packNames.add(v.name());
        }

        // verify no lane in this pack depends on another lane in the same pack
        if (hasIntraPackDependency(ctx, defs, packNames)) {
            return null;
        }

        // leaf: loads (contiguous vector load or gather fallback)
        if (allLoads(defs)) {
            Addr[] addrs = new Addr[w];
            for (int i = 0; i < w; i++) {
                Load ld = (Load) defs[i];
                if (!ld.isPlain() || toElemType(ld.type()) != elemType) {
                    return null;
                }
                Addr a = ctx.resolveAddr(ld.addr());
                if (a == null) {
                    return null;
                }
                addrs[i] = a;
                stats.readPtrParams.add(a.ptrParamIndex());
                Integer ord = ctx.instOrder.get(ld.dest());
                if (ord != null && ord < stats.earliestLoadOrder) {
                    stats.earliestLoadOrder = ord;
                }
            }
            int basePtr = addrs[0].ptrParamIndex();
            long baseOff = addrs[0].byteOffset();
            long step = elemType.byteSize;
            boolean contig = true;
            for (int i = 1; i < w; i++) {
                if (addrs[i].ptrParamIndex() != basePtr || addrs[i].byteOffset() != baseOff + i * step) {
                    contig = false;
                    break;
                }
            }
            if (contig) {
                stats.contigLoads++;
                stats.memoryPacks.add("L:" + basePtr + ":" + baseOff);
                return SlpNode.loadContig(w, basePtr, baseOff);
            }
            // gather / pack fallback for non-contiguous resolved loads
            int[] ptrs = new int[w];
            long[] offs = new long[w];
            for (int i = 0; i < w; i++) {
                ptrs[i] = addrs[i].ptrParamIndex();
                offs[i] = addrs[i].byteOffset();
            }
            stats.gathers++;
            return SlpNode.gatherConst(w, ptrs, offs);
        }

        // internal: binary ops (with FMA fusion for fadd over fmul)
        if (allBinOpsSameOp(defs)) {
            BinOp first = (BinOp) defs[0];
            String op = first.op();
            int exprOp = mapBinOp(op, elemType);
            if (exprOp < 0) {
                return null;
            }
            if ("fadd".equals(op) && (elemType == VectorKernelGenerator.ElementType.F32
                    || elemType == VectorKernelGenerator.ElementType.F64)) {
                IrOperand[] mulA = new IrOperand[w];
                IrOperand[] mulB = new IrOperand[w];
                IrOperand[] addC = new IrOperand[w];
                boolean allFma = true;
                for (int i = 0; i < w; i++) {
                    BinOp bo = (BinOp) defs[i];
                    if (!FastMath.has(bo.flags(), FastMath.CONTRACT)) {
                        allFma = false;
                        break;
                    }
                    BinOp lhsMul = asBinOp(ctx, bo.lhs(), "fmul");
                    if (lhsMul != null) {
                        if (!FastMath.has(lhsMul.flags(), FastMath.CONTRACT)) {
                            allFma = false;
                            break;
                        }
                        mulA[i] = lhsMul.lhs();
                        mulB[i] = lhsMul.rhs();
                        addC[i] = bo.rhs();
                    } else {
                        BinOp rhsMul = asBinOp(ctx, bo.rhs(), "fmul");
                        if (rhsMul != null) {
                            if (!FastMath.has(rhsMul.flags(), FastMath.CONTRACT)) {
                                allFma = false;
                                break;
                            }
                            mulA[i] = rhsMul.lhs();
                            mulB[i] = rhsMul.rhs();
                            addC[i] = bo.lhs();
                        } else {
                            allFma = false;
                            break;
                        }
                    }
                }
                if (allFma) {
                    BuildStats fmaStats = new BuildStats();
                    SlpNode a = buildSlpTree(ctx, mulA, elemType, fmaStats);
                    SlpNode b = a != null ? buildSlpTree(ctx, mulB, elemType, fmaStats) : null;
                    SlpNode c = b != null ? buildSlpTree(ctx, addC, elemType, fmaStats) : null;
                    if (a != null && b != null && c != null) {
                        mergeStats(stats, fmaStats);
                        stats.opsPerElem += 2;
                        return SlpNode.fma(w, a, b, c);
                    }
                }
            }
            IrOperand[] lhs = new IrOperand[w];
            IrOperand[] rhs = new IrOperand[w];
            for (int i = 0; i < w; i++) {
                BinOp bo = (BinOp) defs[i];
                lhs[i] = bo.lhs();
                rhs[i] = bo.rhs();
            }
            SlpNode a = buildSlpTree(ctx, lhs, elemType, stats);
            SlpNode b = buildSlpTree(ctx, rhs, elemType, stats);
            if (a == null || b == null) {
                return null;
            }
            stats.opsPerElem += 1;
            return SlpNode.binary(w, exprOp, a, b);
        }

        // internal: intrinsic calls
        if (allCallsSameCallee(defs)) {
            Call first = (Call) defs[0];
            String callee = first.callee();
            int arity = first.args().size();
            if (arity == 3 && callee.startsWith("llvm.fma.")) {
                IrOperand[] aOps = extractArgs(defs, 0);
                IrOperand[] bOps = extractArgs(defs, 1);
                IrOperand[] cOps = extractArgs(defs, 2);
                SlpNode a = buildSlpTree(ctx, aOps, elemType, stats);
                SlpNode b = buildSlpTree(ctx, bOps, elemType, stats);
                SlpNode c = buildSlpTree(ctx, cOps, elemType, stats);
                if (a == null || b == null || c == null) return null;
                stats.opsPerElem += 2;
                return SlpNode.fma(w, a, b, c);
            }
            if ((arity == 1 && (callee.startsWith("llvm.sqrt.") || callee.startsWith("llvm.fabs.") || callee.startsWith("llvm.abs.")))
                    || (arity == 2 && callee.startsWith("llvm.abs.") && allArgConstI1(defs, 1))) {
                int unaryOp = callee.startsWith("llvm.sqrt.")
                        ? VectorKernelGenerator.EXPR_SQRT : VectorKernelGenerator.EXPR_ABS;
                SlpNode a = buildSlpTree(ctx, extractArgs(defs, 0), elemType, stats);
                if (a == null) return null;
                stats.opsPerElem += 1;
                return SlpNode.unary(w, unaryOp, a);
            }
            if (arity == 2 && (callee.startsWith("llvm.minnum.") || callee.startsWith("llvm.smin.")
                    || callee.startsWith("llvm.maxnum.") || callee.startsWith("llvm.smax."))) {
                boolean isFp = callee.startsWith("llvm.minnum.") || callee.startsWith("llvm.maxnum.");
                if (isFp) {
                    for (IrInst d : defs) {
                        if (!FastMath.has(((Call) d).fastMathFlags(), FastMath.NNAN)) return null;
                    }
                }
                int binOp = (callee.startsWith("llvm.minnum.") || callee.startsWith("llvm.smin."))
                        ? VectorKernelGenerator.EXPR_MIN : VectorKernelGenerator.EXPR_MAX;
                SlpNode a = buildSlpTree(ctx, extractArgs(defs, 0), elemType, stats);
                SlpNode b = buildSlpTree(ctx, extractArgs(defs, 1), elemType, stats);
                if (a == null || b == null) return null;
                stats.opsPerElem += 1;
                return SlpNode.binary(w, binOp, a, b);
            }
            return null;
        }

        // internal: fcmp / icmp
        if (allFCmpSamePred(defs, elemType)) {
            FCmp first = (FCmp) defs[0];
            int predTag = mapFCmpPred(first.pred());
            if (predTag < 0) return null;
            IrOperand[] lhs = new IrOperand[w];
            IrOperand[] rhs = new IrOperand[w];
            for (int i = 0; i < w; i++) {
                FCmp fc = (FCmp) defs[i];
                lhs[i] = fc.lhs();
                rhs[i] = fc.rhs();
            }
            SlpNode a = buildSlpTree(ctx, lhs, elemType, stats);
            SlpNode b = buildSlpTree(ctx, rhs, elemType, stats);
            if (a == null || b == null) return null;
            stats.opsPerElem += 1;
            return SlpNode.cmp(w, predTag, a, b);
        }
        if (allICmpSamePred(defs, elemType)) {
            ICmp first = (ICmp) defs[0];
            int predTag = mapICmpPred(first.pred());
            if (predTag < 0) return null;
            IrOperand[] lhs = new IrOperand[w];
            IrOperand[] rhs = new IrOperand[w];
            for (int i = 0; i < w; i++) {
                ICmp ic = (ICmp) defs[i];
                lhs[i] = ic.lhs();
                rhs[i] = ic.rhs();
            }
            SlpNode a = buildSlpTree(ctx, lhs, elemType, stats);
            SlpNode b = buildSlpTree(ctx, rhs, elemType, stats);
            if (a == null || b == null) return null;
            stats.opsPerElem += 1;
            return SlpNode.cmp(w, predTag, a, b);
        }

        // internal: select
        if (allSelects(defs)) {
            IrOperand[] conds = new IrOperand[w];
            IrOperand[] trues = new IrOperand[w];
            IrOperand[] falses = new IrOperand[w];
            for (int i = 0; i < w; i++) {
                Select s = (Select) defs[i];
                conds[i] = s.cond();
                trues[i] = s.trueVal();
                falses[i] = s.falseVal();
            }
            SlpNode c = buildSlpTree(ctx, conds, elemType, stats);
            SlpNode t = buildSlpTree(ctx, trues, elemType, stats);
            SlpNode f = buildSlpTree(ctx, falses, elemType, stats);
            if (c == null || t == null || f == null || !c.producesMask()) return null;
            stats.opsPerElem += 1;
            return SlpNode.select(w, c, t, f);
        }

        return null;
    }

    private static boolean hasIntraPackDependency(BlockContext ctx, IrInst[] defs, Set<String> packNames) {
        for (int i = 0; i < defs.length; i++) {
            String selfName = instDest(defs[i]);
            Set<String> visited = new HashSet<>();
            for (IrOperand child : directOperands(defs[i])) {
                if (dependsOnPack(ctx, child, selfName, packNames, visited)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean dependsOnPack(BlockContext ctx, IrOperand op, String selfName,
                                         Set<String> packNames, Set<String> visited) {
        if (!(op instanceof Var v)) {
            return false;
        }
        String name = v.name();
        if (packNames.contains(name) && !name.equals(selfName)) {
            return true;
        }
        if (!visited.add(name)) {
            return false;
        }
        IrInst def = ctx.defs.get(name);
        if (def == null) {
            return false;
        }
        for (IrOperand child : directOperands(def)) {
            if (dependsOnPack(ctx, child, selfName, packNames, visited)) {
                return true;
            }
        }
        return false;
    }

    private static String instDest(IrInst inst) {
        if (inst instanceof BinOp b) return b.dest();
        if (inst instanceof FCmp fc) return fc.dest();
        if (inst instanceof ICmp ic) return ic.dest();
        if (inst instanceof Select s) return s.dest();
        if (inst instanceof Load l) return l.dest();
        if (inst instanceof Call c) return c.dest();
        return null;
    }

    private static List<IrOperand> directOperands(IrInst inst) {
        if (inst instanceof BinOp b) return List.of(b.lhs(), b.rhs());
        if (inst instanceof FCmp fc) return List.of(fc.lhs(), fc.rhs());
        if (inst instanceof ICmp ic) return List.of(ic.lhs(), ic.rhs());
        if (inst instanceof Select s) return List.of(s.cond(), s.trueVal(), s.falseVal());
        if (inst instanceof Call c) return c.args();
        return List.of();
    }

    private static boolean isAliasSafe(BlockContext ctx, BuildStats stats, Set<Integer> writePtrParams) {
        for (Integer wPtr : writePtrParams) {
            List<AccessEvent> wEvents = ctx.storesByPtr.get(wPtr);
            if (wEvents == null || wEvents.isEmpty()) {
                continue;
            }
            List<AccessEvent> rEvents = ctx.loadsByPtr.get(wPtr);
            if (rEvents != null) {
                for (AccessEvent w : wEvents) {
                    for (AccessEvent r : rEvents) {
                        // Reject when a store to the same or overlapping offset precedes a load
                        if (w.order() < r.order() && offsetsOverlap(w.byteOffset(), w.byteSize(), r.byteOffset(), r.byteSize())) {
                            return false;
                        }
                    }
                }
            }
            // Reject store-before-load across distinct non-noalias pointers since SLP hoists loads
            IrParam wp = ctx.fn.params().get(wPtr);
            for (Integer rPtr : stats.readPtrParams) {
                if (rPtr.equals(wPtr)) {
                    continue;
                }
                IrParam rp = ctx.fn.params().get(rPtr);
                if (wp.noalias() || rp.noalias()) {
                    continue;
                }
                Integer firstStore = ctx.firstStoreOrderByPtr.get(wPtr);
                List<AccessEvent> otherLoads = ctx.loadsByPtr.get(rPtr);
                if (firstStore != null && otherLoads != null) {
                    for (AccessEvent r : otherLoads) {
                        if (firstStore < r.order()) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    private static boolean hasOrderedWawStorePacks(IrFunction fn, List<SlpStorePack> storePacks) {
        for (int i = 0; i < storePacks.size(); i++) {
            SlpStorePack a = storePacks.get(i);
            IrParam pa = fn.params().get(a.outPtrParamIndex());
            for (int j = i + 1; j < storePacks.size(); j++) {
                SlpStorePack b = storePacks.get(j);
                if (a.outPtrParamIndex() == b.outPtrParamIndex()) {
                    continue;
                }
                IrParam pb = fn.params().get(b.outPtrParamIndex());
                if (pa.noalias() || pb.noalias()) {
                    continue;
                }
                if (a.minOrder() <= b.maxOrder() && b.minOrder() <= a.maxOrder()) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean offsetsOverlap(long off1, int size1, long off2, int size2) {
        if (off1 < off2) {
            return Long.compareUnsigned(off2 - off1, size1) < 0;
        }
        if (off2 < off1) {
            return Long.compareUnsigned(off1 - off2, size2) < 0;
        }
        return true;
    }

    private static boolean needsAliasCheck(IrFunction fn, Set<Integer> readPtrs, Set<Integer> writePtrs) {
        for (Integer w : writePtrs) {
            IrParam wp = fn.params().get(w);
            for (Integer r : readPtrs) {
                if (w.equals(r)) {
                    continue;
                }
                IrParam rp = fn.params().get(r);
                if (!wp.noalias() && !rp.noalias()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean allSameConst(IrOperand[] ops, VectorKernelGenerator.ElementType elemType) {
        if (!(ops[0] instanceof FloatConst) && !(ops[0] instanceof IntConst)) {
            return false;
        }
        long bits0 = constBits(ops[0], elemType);
        for (int i = 1; i < ops.length; i++) {
            if (!(ops[i] instanceof FloatConst) && !(ops[i] instanceof IntConst)) {
                return false;
            }
            if (constBits(ops[i], elemType) != bits0) {
                return false;
            }
        }
        return true;
    }

    private static long constBits(IrOperand op, VectorKernelGenerator.ElementType elemType) {
        if (op instanceof FloatConst fc) {
            if (elemType == VectorKernelGenerator.ElementType.F32) {
                return Integer.toUnsignedLong(Float.floatToRawIntBits(fc.floatValue()));
            }
            return Double.doubleToRawLongBits(fc.value());
        }
        if (op instanceof IntConst ic) {
            if (elemType == VectorKernelGenerator.ElementType.I32) {
                return Integer.toUnsignedLong((int) ic.value());
            }
            return ic.value();
        }
        return 0L;
    }

    private static boolean allSameScalarParam(BlockContext ctx, IrOperand[] ops) {
        if (!(ops[0] instanceof Var v0) || !ctx.scalarParams.containsKey(v0.name())) {
            return false;
        }
        for (int i = 1; i < ops.length; i++) {
            if (!(ops[i] instanceof Var vi) || !v0.name().equals(vi.name())) {
                return false;
            }
        }
        return true;
    }

    private static boolean allLoads(IrInst[] defs) {
        for (IrInst d : defs) {
            if (!(d instanceof Load)) return false;
        }
        return true;
    }

    private static boolean allBinOpsSameOp(IrInst[] defs) {
        if (!(defs[0] instanceof BinOp b0)) return false;
        for (int i = 1; i < defs.length; i++) {
            if (!(defs[i] instanceof BinOp bi) || !b0.op().equals(bi.op())) return false;
        }
        return true;
    }

    private static boolean allCallsSameCallee(IrInst[] defs) {
        if (!(defs[0] instanceof Call c0)) return false;
        for (int i = 1; i < defs.length; i++) {
            if (!(defs[i] instanceof Call ci) || !c0.callee().equals(ci.callee())
                    || c0.args().size() != ci.args().size()) {
                return false;
            }
        }
        return true;
    }

    private static boolean allFCmpSamePred(IrInst[] defs, VectorKernelGenerator.ElementType elemType) {
        if (!(defs[0] instanceof FCmp f0) || toElemType(f0.type()) != elemType) return false;
        for (int i = 1; i < defs.length; i++) {
            if (!(defs[i] instanceof FCmp fi) || !f0.pred().equals(fi.pred()) || fi.type() != f0.type()) return false;
        }
        return true;
    }

    private static boolean allICmpSamePred(IrInst[] defs, VectorKernelGenerator.ElementType elemType) {
        if (!(defs[0] instanceof ICmp i0) || toElemType(i0.type()) != elemType) return false;
        for (int i = 1; i < defs.length; i++) {
            if (!(defs[i] instanceof ICmp ii) || !i0.pred().equals(ii.pred()) || ii.type() != i0.type()) return false;
        }
        return true;
    }

    private static boolean allSelects(IrInst[] defs) {
        for (IrInst d : defs) {
            if (!(d instanceof Select)) return false;
        }
        return true;
    }

    private static BinOp asBinOp(BlockContext ctx, IrOperand op, String expectedOp) {
        if (op instanceof Var v && ctx.defs.get(v.name()) instanceof BinOp b && expectedOp.equals(b.op())) {
            return b;
        }
        return null;
    }

    private static IrOperand[] extractArgs(IrInst[] defs, int argIndex) {
        IrOperand[] out = new IrOperand[defs.length];
        for (int i = 0; i < defs.length; i++) {
            out[i] = ((Call) defs[i]).args().get(argIndex);
        }
        return out;
    }

    private static boolean allArgConstI1(IrInst[] defs, int argIndex) {
        for (IrInst d : defs) {
            Call c = (Call) d;
            if (argIndex >= c.args().size()) {
                return false;
            }
            IrOperand arg = c.args().get(argIndex);
            if (!(arg instanceof IntConst ic) || ic.type() != IrType.I1) {
                return false;
            }
        }
        return true;
    }

    private static int mapBinOp(String op, VectorKernelGenerator.ElementType elemType) {
        if (elemType == VectorKernelGenerator.ElementType.F32
                || elemType == VectorKernelGenerator.ElementType.F64) {
            if ("fadd".equals(op)) return VectorKernelGenerator.EXPR_ADD;
            if ("fsub".equals(op)) return VectorKernelGenerator.EXPR_SUB;
            if ("fmul".equals(op)) return VectorKernelGenerator.EXPR_MUL;
            if ("fdiv".equals(op)) return VectorKernelGenerator.EXPR_DIV;
            return -1;
        }
        if ("add".equals(op)) return VectorKernelGenerator.EXPR_ADD;
        if ("sub".equals(op)) return VectorKernelGenerator.EXPR_SUB;
        if ("mul".equals(op)) return VectorKernelGenerator.EXPR_MUL;
        if ("and".equals(op)) return VectorKernelGenerator.EXPR_AND;
        if ("or".equals(op)) return VectorKernelGenerator.EXPR_OR;
        if ("xor".equals(op)) return VectorKernelGenerator.EXPR_XOR;
        return -1;
    }

    private static int mapFCmpPred(String pred) {
        if ("oeq".equals(pred)) return ExprNode.CMP_EQ;
        if ("ogt".equals(pred)) return ExprNode.CMP_GT;
        if ("olt".equals(pred)) return ExprNode.CMP_LT;
        if ("une".equals(pred)) return ExprNode.CMP_NE;
        if ("ole".equals(pred)) return ExprNode.CMP_LE;
        if ("oge".equals(pred)) return ExprNode.CMP_GE;
        return -1;
    }

    private static int mapICmpPred(String pred) {
        if ("eq".equals(pred)) return ExprNode.CMP_EQ;
        if ("ne".equals(pred)) return ExprNode.CMP_NE;
        if ("sgt".equals(pred)) return ExprNode.CMP_GT;
        if ("slt".equals(pred)) return ExprNode.CMP_LT;
        if ("sle".equals(pred)) return ExprNode.CMP_LE;
        if ("sge".equals(pred)) return ExprNode.CMP_GE;
        if ("ugt".equals(pred)) return ExprNode.CMP_UGT;
        if ("ult".equals(pred)) return ExprNode.CMP_ULT;
        if ("ule".equals(pred)) return ExprNode.CMP_ULE;
        if ("uge".equals(pred)) return ExprNode.CMP_UGE;
        return -1;
    }

    private static boolean isSupportedIntrinsic(String callee) {
        return callee.startsWith("llvm.fma.")
                || callee.startsWith("llvm.sqrt.")
                || callee.startsWith("llvm.fabs.")
                || callee.startsWith("llvm.abs.")
                || callee.startsWith("llvm.minnum.")
                || callee.startsWith("llvm.maxnum.")
                || callee.startsWith("llvm.smin.")
                || callee.startsWith("llvm.smax.");
    }

    private static int[] buildParamTags(IrFunction fn) {
        List<IrParam> params = fn.params();
        int[] tags = new int[params.size()];
        for (int i = 0; i < params.size(); i++) {
            IrParam p = params.get(i);
            if (p.isHeapArray()) {
                return null;
            }
            int tag = toParamTag(p.type());
            if (tag < 0) {
                return null;
            }
            tags[i] = tag;
        }
        return tags;
    }

    private static int toParamTag(IrType t) {
        if (t == IrType.PTR || t == IrType.I64) return VectorKernelGenerator.PT_LONG;
        if (t == IrType.I32) return VectorKernelGenerator.PT_INT;
        if (t == IrType.F32) return VectorKernelGenerator.PT_FLOAT;
        if (t == IrType.F64) return VectorKernelGenerator.PT_DOUBLE;
        return -1;
    }

    private static VectorKernelGenerator.ElementType toElemType(IrType t) {
        if (t == IrType.F32) return VectorKernelGenerator.ElementType.F32;
        if (t == IrType.F64) return VectorKernelGenerator.ElementType.F64;
        if (t == IrType.I32) return VectorKernelGenerator.ElementType.I32;
        if (t == IrType.I64) return VectorKernelGenerator.ElementType.I64;
        return null;
    }

    private static ProfitabilityModel.ElementClass toEvalElement(VectorKernelGenerator.ElementType t) {
        if (t == VectorKernelGenerator.ElementType.F32) return ProfitabilityModel.ElementClass.F32;
        if (t == VectorKernelGenerator.ElementType.F64) return ProfitabilityModel.ElementClass.F64;
        if (t == VectorKernelGenerator.ElementType.I32) return ProfitabilityModel.ElementClass.I32;
        return ProfitabilityModel.ElementClass.I64;
    }

    private static Object emitterForElem(VectorKernelGenerator.ElementType t) {
        if (t == VectorKernelGenerator.ElementType.F32) {
            return intrinsic.vector.IntrinsicFloat8.emitter();
        }
        if (t == VectorKernelGenerator.ElementType.F64) {
            return intrinsic.vector.IntrinsicDouble4.emitter();
        }
        if (t == VectorKernelGenerator.ElementType.I32) {
            return intrinsic.vector.IntrinsicInt8.emitter();
        }
        if (t == VectorKernelGenerator.ElementType.I64) {
            return intrinsic.vector.IntrinsicLong4.emitter();
        }
        return null;
    }

    private static void mergeStats(BuildStats dst, BuildStats src) {
        dst.opsPerElem += src.opsPerElem;
        dst.contigLoads += src.contigLoads;
        dst.gathers += src.gathers;
        dst.broadcasts += src.broadcasts;
        dst.reductions += src.reductions;
        dst.earliestLoadOrder = Math.min(dst.earliestLoadOrder, src.earliestLoadOrder);
        dst.readPtrParams.addAll(src.readPtrParams);
        dst.memoryPacks.addAll(src.memoryPacks);
    }

    private static int[] toIntArray(Set<Integer> s) {
        int[] arr = new int[s.size()];
        int i = 0;
        for (Integer v : s) {
            arr[i++] = v;
        }
        return arr;
    }
}

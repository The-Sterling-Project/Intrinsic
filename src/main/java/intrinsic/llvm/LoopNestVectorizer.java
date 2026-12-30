package intrinsic.llvm;

import intrinsic.eval.ProfitabilityModel;
import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.FastMath;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.Call;
import intrinsic.llvm.LlvmIr.Cast;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FCmp;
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
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.vector.Elementwise2DKernelSpec;
import intrinsic.vector.ExprNode;
import intrinsic.vector.GemmKernelSpec;
import intrinsic.vector.ScalarBinding;
import intrinsic.vector.Stencil2DKernelSpec;
import intrinsic.vector.VectorKernelGenerator;

import java.lang.invoke.MethodHandle;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class LoopNestVectorizer {
    private LoopNestVectorizer() {
    }

    private record NatLoop(
            String header,
            Set<String> blocks,
            String ivName,
            int initParam,
            int initConst,
            int boundParam,
            int boundConst,
            boolean strictLess
    ) {
        int size() {
            return blocks.size();
        }
    }

    private record LinearTerm(String ivName, int constDelta) {}

    private record Affine2D(int ptrParam, int ldParam, String rowIv, int dy, String colIv, int dx) {}

    private record Tap(int dy, int dx, long weightBits, int weightParam) {}

    private static final class FuncContext {
        final IrFunction fn;
        final Map<String, IrBlock> byLabel = new HashMap<>();
        final Map<String, IrInst> defs = new HashMap<>();
        final Map<String, IrPhi> phis = new HashMap<>();
        final Map<String, Integer> ptrParams = new HashMap<>();
        final Map<String, Integer> intParams = new HashMap<>();
        final Map<String, Integer> scalarParams = new HashMap<>();
        final Set<String> nonNegIvs = new HashSet<>();

        FuncContext(IrFunction fn) {
            this.fn = fn;
            List<IrParam> params = fn.params();
            for (int i = 0; i < params.size(); i++) {
                IrParam p = params.get(i);
                if (p.type() == IrType.PTR) {
                    ptrParams.put(p.name(), i);
                } else if (p.type() == IrType.I32) {
                    intParams.put(p.name(), i);
                    scalarParams.put(p.name(), i);
                } else if (p.type() == IrType.I64 || p.type() == IrType.F32 || p.type() == IrType.F64) {
                    scalarParams.put(p.name(), i);
                }
            }
            for (IrBlock b : fn.blocks()) {
                byLabel.put(b.label(), b);
                for (IrPhi phi : b.phis()) {
                    phis.put(phi.dest(), phi);
                }
                for (IrInst inst : b.instructions()) {
                    if (inst instanceof BinOp bo) defs.put(bo.dest(), bo);
                    else if (inst instanceof Cast c) defs.put(c.dest(), c);
                    else if (inst instanceof Gep g) defs.put(g.dest(), g);
                    else if (inst instanceof Load l) defs.put(l.dest(), l);
                    else if (inst instanceof FCmp fc) defs.put(fc.dest(), fc);
                    else if (inst instanceof ICmp ic) defs.put(ic.dest(), ic);
                    else if (inst instanceof Select s) defs.put(s.dest(), s);
                    else if (inst instanceof Call c && c.dest() != null) defs.put(c.dest(), c);
                }
            }
        }

        boolean isNonNegativeZextSrc(IrOperand src) {
            if (src instanceof IntConst ic) {
                return ic.type().narrowSigned(ic.value()) >= 0L;
            }
            if (src instanceof Var v) {
                return nonNegIvs.contains(v.name());
            }
            return false;
        }

        IrOperand stripCast(IrOperand op) {
            int guard = 0;
            while (op instanceof Var v && guard++ < 8) {
                IrInst d = defs.get(v.name());
                if (d instanceof Cast c && "sext".equals(c.op())) {
                    op = c.value();
                } else if (d instanceof Cast c && "zext".equals(c.op()) && isNonNegativeZextSrc(c.value())) {
                    op = c.value();
                } else {
                    break;
                }
            }
            return op;
        }

        LinearTerm asLinearTerm(IrOperand op, Set<String> ivNames) {
            op = stripCast(op);
            if (!(op instanceof Var v)) {
                return null;
            }
            if (ivNames.contains(v.name())) {
                return new LinearTerm(v.name(), 0);
            }
            IrInst d = defs.get(v.name());
            if (d instanceof BinOp bo && ("add".equals(bo.op()) || "sub".equals(bo.op()))) {
                int sign = "add".equals(bo.op()) ? 1 : -1;
                IrOperand l = stripCast(bo.lhs());
                IrOperand r = stripCast(bo.rhs());
                if (l instanceof Var lv && ivNames.contains(lv.name()) && r instanceof IntConst rc) {
                    long delta = sign * rc.value();
                    if (delta < Integer.MIN_VALUE || delta > Integer.MAX_VALUE) return null;
                    return new LinearTerm(lv.name(), (int) delta);
                }
                if (sign == 1 && r instanceof Var rv && ivNames.contains(rv.name()) && l instanceof IntConst lc) {
                    long delta = lc.value();
                    if (delta < Integer.MIN_VALUE || delta > Integer.MAX_VALUE) return null;
                    return new LinearTerm(rv.name(), (int) delta);
                }
            }
            return null;
        }

        Affine2D resolveAffine2D(IrOperand addr, Set<String> ivNames, int expectedStrideBytes) {
            if (!(addr instanceof Var v)) {
                return null;
            }
            IrInst d = defs.get(v.name());
            if (!(d instanceof Gep g)) {
                return null;
            }
            if (expectedStrideBytes <= 0 || g.strideBytes() != expectedStrideBytes) {
                return null;
            }
            IrOperand base = g.base();
            if (!(base instanceof Var bv) || !ptrParams.containsKey(bv.name())) {
                return null;
            }
            int ptrParam = ptrParams.get(bv.name());
            IrOperand idx = stripCast(g.index());
            if (!(idx instanceof Var iv) || !(defs.get(iv.name()) instanceof BinOp addBo) || !"add".equals(addBo.op())) {
                return null;
            }
            IrOperand lhs = stripCast(addBo.lhs());
            IrOperand rhs = stripCast(addBo.rhs());
            Affine2D a = matchRowMulPlusCol(ptrParam, lhs, rhs, ivNames);
            if (a != null) {
                return a;
            }
            return matchRowMulPlusCol(ptrParam, rhs, lhs, ivNames);
        }

        private Affine2D matchRowMulPlusCol(int ptrParam, IrOperand maybeMul, IrOperand maybeCol, Set<String> ivNames) {
            if (!(maybeMul instanceof Var mv) || !(defs.get(mv.name()) instanceof BinOp mulBo) || !"mul".equals(mulBo.op())) {
                return null;
            }
            LinearTerm col = asLinearTerm(maybeCol, ivNames);
            if (col == null) {
                return null;
            }
            IrOperand ml = stripCast(mulBo.lhs());
            IrOperand mr = stripCast(mulBo.rhs());
            Affine2D r1 = matchRowMul(ptrParam, ml, mr, col, ivNames);
            if (r1 != null) {
                return r1;
            }
            return matchRowMul(ptrParam, mr, ml, col, ivNames);
        }

        private Affine2D matchRowMul(int ptrParam, IrOperand maybeRow, IrOperand maybeLd, LinearTerm col, Set<String> ivNames) {
            if (!(maybeLd instanceof Var ldv) || !intParams.containsKey(ldv.name())) {
                return null;
            }
            LinearTerm row = asLinearTerm(maybeRow, ivNames);
            if (row == null) {
                return null;
            }
            return new Affine2D(ptrParam, intParams.get(ldv.name()), row.ivName(), row.constDelta(), col.ivName(), col.constDelta());
        }
    }

    public static HyperLane.Result tryVectorize(IrFunction fn) {
        if (fn == null || fn.returnType() != IrType.VOID || fn.blocks().size() < 2) {
            return null;
        }
        int[] paramTags = buildParamTags(fn);
        if (paramTags == null) {
            return null;
        }

        FuncContext ctx = new FuncContext(fn);
        List<NatLoop> loops = discoverLoops(ctx);
        if (loops.size() < 2) {
            return null;
        }

        // sort outermost-first by block count descending
        loops.sort(Comparator.comparingInt(NatLoop::size).reversed());

        if (loops.size() == 3) {
            NatLoop outer = loops.get(0);
            NatLoop mid = loops.get(1);
            NatLoop inner = loops.get(2);
            if (outer.blocks().containsAll(mid.blocks()) && mid.blocks().containsAll(inner.blocks())) {
                HyperLane.Result gemm = tryMatchGemm(ctx, paramTags, outer, mid, inner);
                if (gemm != null) {
                    return gemm;
                }
            }
        }

        if (loops.size() == 2) {
            NatLoop outer = loops.get(0);
            NatLoop inner = loops.get(1);
            if (outer.blocks().containsAll(inner.blocks())) {
                HyperLane.Result stencil = tryMatch2DStencil(ctx, paramTags, outer, inner);
                if (stencil != null) {
                    return stencil;
                }
                HyperLane.Result elem2d = tryMatch2DElementwise(ctx, paramTags, outer, inner);
                if (elem2d != null) {
                    return elem2d;
                }
            }
        }

        return null;
    }

    private static HyperLane.Result tryMatchGemm(FuncContext ctx, int[] paramTags,
                                                 NatLoop outer, NatLoop mid, NatLoop inner) {
        if (outer.boundParam() < 0 || mid.boundParam() < 0 || inner.boundParam() < 0) {
            return null;
        }
        if (outer.initParam() >= 0 || outer.initConst() != 0
                || mid.initParam() >= 0 || mid.initConst() != 0
                || inner.initParam() >= 0 || inner.initConst() != 0) {
            return null;
        }
        if (!outer.strictLess() || !mid.strictLess() || !inner.strictLess()) {
            return null;
        }

        Set<String> ivNames = Set.of(outer.ivName(), mid.ivName(), inner.ivName());
        List<Store> innerStores = collectStores(ctx, inner.blocks());
        List<Store> midStores = collectStores(ctx, diffBlocks(mid.blocks(), inner.blocks()));

        // Pattern C1: i-j-k reduction (store in mid loop after inner k loop)
        if (innerStores.isEmpty() && midStores.size() == 1) {
            if (!hasNoSideEffectsOutside(ctx, outer.blocks(), midStores.get(0))) return null;
            if (!isUnconditionalLoopBody(ctx, outer, mid) || !isUnconditionalLoopBody(ctx, mid, inner)
                    || !isUnconditionalSimpleLoop(ctx, inner)) return null;
            Store st = midStores.get(0);
            if (!st.isPlain()) return null;
            VectorKernelGenerator.ElementType et = toFloatElemType(st.type());
            if (et == null) return null;
            Affine2D cAddr = ctx.resolveAffine2D(st.addr(), ivNames, et.byteSize);
            if (cAddr == null || !cAddr.rowIv().equals(outer.ivName()) || !cAddr.colIv().equals(mid.ivName())
                    || cAddr.dy() != 0 || cAddr.dx() != 0) {
                return null;
            }
            if (!(st.value() instanceof Var accEndVar)) {
                return null;
            }
            // find reduction phi in inner header
            IrBlock innerHeader = ctx.byLabel.get(inner.header());
            IrPhi accPhi = null;
            for (IrPhi phi : innerHeader.phis()) {
                if (phi.type() == st.type() && !phi.dest().equals(inner.ivName())) {
                    accPhi = phi;
                    break;
                }
            }
            if (accPhi == null) return null;
            IrOperand initOp = null;
            IrOperand backOp = null;
            for (IrIncoming inc : accPhi.incomings()) {
                if (inner.blocks().contains(inc.predLabel())) {
                    backOp = inc.value();
                } else {
                    initOp = inc.value();
                }
            }
            if (initOp == null || backOp == null) return null;
            if (!accEndVar.name().equals(accPhi.dest())
                    && !(backOp instanceof Var bv && bv.name().equals(accEndVar.name()))) {
                return null;
            }

            boolean accumulate;
            if (initOp instanceof FloatConst fc && fc.value() == 0.0) {
                accumulate = false;
            } else if (initOp instanceof Var iv && ctx.defs.get(iv.name()) instanceof Load ld) {
                if (!ld.isPlain() || ld.type().byteSize != et.byteSize) return null;
                Affine2D loadC = ctx.resolveAffine2D(ld.addr(), ivNames, et.byteSize);
                if (!sameAffine(loadC, cAddr)) return null;
                accumulate = true;
            } else {
                return null;
            }

            IrInst backInst = backOp instanceof Var bv ? ctx.defs.get(bv.name()) : null;
            if (!(backInst instanceof BinOp addBo) || !"fadd".equals(addBo.op())) {
                return null;
            }
            if (!FastMath.canReassociate(addBo.flags())) {
                return new HyperLane.Result(Optional.empty(),
                        HyperLane.Report.skipped("GEMM reduction fadd lacks reassoc/fast-math flag"));
            }
            IrOperand mulOp = null;
            if (isVar(addBo.lhs(), accPhi.dest())) mulOp = addBo.rhs();
            else if (isVar(addBo.rhs(), accPhi.dest())) mulOp = addBo.lhs();
            if (!(mulOp instanceof Var mv) || !(ctx.defs.get(mv.name()) instanceof BinOp mulBo) || !"fmul".equals(mulBo.op())) {
                return null;
            }
            boolean fuseFma = FastMath.canContract(addBo.flags()) && FastMath.canContract(mulBo.flags());
            if (!(mulBo.lhs() instanceof Var lv) || !(mulBo.rhs() instanceof Var rv)) return null;
            if (!(ctx.defs.get(lv.name()) instanceof Load l1) || !(ctx.defs.get(rv.name()) instanceof Load l2)) return null;
            if (!l1.isPlain() || !l2.isPlain() || l1.type().byteSize != et.byteSize || l2.type().byteSize != et.byteSize) return null;
            Affine2D a1 = ctx.resolveAffine2D(l1.addr(), ivNames, et.byteSize);
            Affine2D a2 = ctx.resolveAffine2D(l2.addr(), ivNames, et.byteSize);
            Affine2D aAddr = null;
            Affine2D bAddr = null;
            if (a1 != null && a2 != null
                    && a1.rowIv().equals(outer.ivName()) && a1.colIv().equals(inner.ivName())
                    && a2.rowIv().equals(inner.ivName()) && a2.colIv().equals(mid.ivName())) {
                aAddr = a1;
                bAddr = a2;
            } else if (a1 != null && a2 != null
                    && a2.rowIv().equals(outer.ivName()) && a2.colIv().equals(inner.ivName())
                    && a1.rowIv().equals(inner.ivName()) && a1.colIv().equals(mid.ivName())) {
                aAddr = a2;
                bAddr = a1;
            }
            if (aAddr == null || aAddr.dy() != 0 || aAddr.dx() != 0 || bAddr.dy() != 0 || bAddr.dx() != 0) {
                return null;
            }
            return emitGemm(et, paramTags, aAddr, bAddr, cAddr, outer.boundParam(), mid.boundParam(), inner.boundParam(), accumulate, fuseFma);
        }

        // Pattern C2: i-k-j outer-product (store in inner j loop)
        if (innerStores.size() == 1 && midStores.isEmpty()) {
            if (!hasNoSideEffectsOutside(ctx, outer.blocks(), innerStores.get(0))) return null;
            if (!isUnconditionalLoopBody(ctx, outer, mid) || !isUnconditionalLoopBody(ctx, mid, inner)
                    || !isUnconditionalSimpleLoop(ctx, inner)) return null;
            Store st = innerStores.get(0);
            if (!st.isPlain()) return null;
            VectorKernelGenerator.ElementType et = toFloatElemType(st.type());
            if (et == null) return null;
            Affine2D cAddr = ctx.resolveAffine2D(st.addr(), ivNames, et.byteSize);
            if (cAddr == null || !cAddr.rowIv().equals(outer.ivName()) || !cAddr.colIv().equals(inner.ivName())
                    || cAddr.dy() != 0 || cAddr.dx() != 0) {
                return null;
            }
            if (!(st.value() instanceof Var sv) || !(ctx.defs.get(sv.name()) instanceof BinOp addBo) || !"fadd".equals(addBo.op())) {
                return null;
            }
            if (!FastMath.canReassociate(addBo.flags())) {
                return new HyperLane.Result(Optional.empty(),
                        HyperLane.Report.skipped("GEMM reduction fadd lacks reassoc/fast-math flag"));
            }
            IrOperand mulOp = null;
            if (isLoadOf(ctx, addBo.lhs(), ivNames, cAddr, et.byteSize)) mulOp = addBo.rhs();
            else if (isLoadOf(ctx, addBo.rhs(), ivNames, cAddr, et.byteSize)) mulOp = addBo.lhs();
            if (!(mulOp instanceof Var mv) || !(ctx.defs.get(mv.name()) instanceof BinOp mulBo) || !"fmul".equals(mulBo.op())) {
                return null;
            }
            boolean fuseFma = FastMath.canContract(addBo.flags()) && FastMath.canContract(mulBo.flags());
            if (!(mulBo.lhs() instanceof Var lv) || !(mulBo.rhs() instanceof Var rv)) return null;
            if (!(ctx.defs.get(lv.name()) instanceof Load l1) || !(ctx.defs.get(rv.name()) instanceof Load l2)) return null;
            if (!l1.isPlain() || !l2.isPlain() || l1.type().byteSize != et.byteSize || l2.type().byteSize != et.byteSize) return null;
            Affine2D a1 = ctx.resolveAffine2D(l1.addr(), ivNames, et.byteSize);
            Affine2D a2 = ctx.resolveAffine2D(l2.addr(), ivNames, et.byteSize);
            Affine2D aAddr = null;
            Affine2D bAddr = null;
            if (a1 != null && a2 != null
                    && a1.rowIv().equals(outer.ivName()) && a1.colIv().equals(mid.ivName())
                    && a2.rowIv().equals(mid.ivName()) && a2.colIv().equals(inner.ivName())) {
                aAddr = a1;
                bAddr = a2;
            } else if (a1 != null && a2 != null
                    && a2.rowIv().equals(outer.ivName()) && a2.colIv().equals(mid.ivName())
                    && a1.rowIv().equals(mid.ivName()) && a1.colIv().equals(inner.ivName())) {
                aAddr = a2;
                bAddr = a1;
            }
            if (aAddr == null || aAddr.dy() != 0 || aAddr.dx() != 0 || bAddr.dy() != 0 || bAddr.dx() != 0) {
                return null;
            }
            return emitGemm(et, paramTags, aAddr, bAddr, cAddr, outer.boundParam(), inner.boundParam(), mid.boundParam(), true, fuseFma);
        }

        return null;
    }

    private static HyperLane.Result emitGemm(VectorKernelGenerator.ElementType et, int[] paramTags,
                                             Affine2D aAddr, Affine2D bAddr, Affine2D cAddr,
                                             int mParam, int nParam, int kParam, boolean accumulate, boolean fuseFma) {
        int vecWidth = (et == VectorKernelGenerator.ElementType.F32) ? 8 : 4;
        ProfitabilityModel.HardwareProfile hp = ProfitabilityModel.HardwareProfile.DEFAULT_PROFILE;
        int byteSize = et.byteSize;
        int[] block = ProfitabilityModel.recommendGemmBlockParams(hp, byteSize, vecWidth);
        int mr = block[0];
        int nrVecs = block[1];
        int kc = block[2];
        int mc = block[3];

        // VectorKernelGenerator.emitTiledGemmKernel currently implements a fixed 4x(2*vecWidth) micro-kernel
        int generatorMr = 4;
        int generatorNrVecs = 2;
        if (mr != generatorMr || nrVecs != generatorNrVecs) {
            mr = generatorMr;
            nrVecs = generatorNrVecs;
            int nrElemsBounded = nrVecs * vecWidth;
            int l1BudgetBytes = (int) Math.max(4096, (hp.l1Bytes() * 3L) / 4L);
            int denomK = Math.max(1, (mr + nrElemsBounded) * byteSize);
            int rawKc = l1BudgetBytes / denomK;
            kc = Math.max(16, (rawKc / 16) * 16);
            int denomM = Math.max(1, kc * byteSize);
            int rawMc = (l1BudgetBytes / denomM) - nrElemsBounded;
            mc = Math.max(mr, (rawMc / mr) * mr);
            while (kc > 16 && (long) kc * ((long) mc + nrElemsBounded) * byteSize > l1BudgetBytes) {
                kc -= 16;
            }
            while (mc > mr && (long) kc * ((long) mc + nrElemsBounded) * byteSize > l1BudgetBytes) {
                mc -= mr;
            }
        }

        int nr = nrVecs * vecWidth;
        int tileK = Math.max(16, (kc / 8) * 8);
        int tileM = Math.max(mr, (mc / mr) * mr);
        int tileN = nr;
        // keep a modest N tile for the B panel while respecting the fixed micro-kernel width
        int l2BudgetBytes = Math.max(32 * 1024, hp.l2Bytes() / 2);
        int rawTileN = l2BudgetBytes / Math.max(1, tileK * byteSize * 2);
        tileN = Math.max(nr, (rawTileN / nr) * nr);
        tileN = Math.min(tileN, nr * 8);

        ProfitabilityModel.VectorProfitEstimate est = ProfitabilityModel.evaluateVectorKernel(
                new ProfitabilityModel.VectorKernelSpec(
                        toEvalElement(et),
                        ProfitabilityModel.OpClass.FMA_TERNARY,
                        vecWidth,
                        2,
                        2,
                        byteSize * 3,
                        2,
                        mr + nrVecs,
                        true,
                        false,
                        -1));

        GemmKernelSpec spec = new GemmKernelSpec(
                et, paramTags,
                aAddr.ptrParam(), bAddr.ptrParam(), cAddr.ptrParam(),
                mParam, nParam, kParam,
                aAddr.ldParam(), bAddr.ldParam(), cAddr.ldParam(),
                accumulate, tileM, tileN, tileK);

        try {
            Object emitter = emitterForElem(et);
            MethodHandle mh = VectorKernelGenerator.emitTiledGemmKernel(spec, (VectorKernelGenerator.IntrinsicEmitter) emitter, fuseFma);
            String pattern = "gemm" + et.name() + (accumulate ? "Acc" : "Overwrite");
            String reason = "lowered 3D GEMM to cache-tiled " + mr + "x" + nr + " micro-kernel (tile="
                    + tileM + "x" + tileN + "x" + tileK + ")";
            HyperLane.Report report = new HyperLane.Report(
                    true, pattern, vecWidth, reason, true, est.breakEvenN(), est.arithmeticIntensity());
            return new HyperLane.Result(Optional.of(mh), report);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static HyperLane.Result tryMatch2DStencil(FuncContext ctx, int[] paramTags, NatLoop outer, NatLoop inner) {
        if (!outer.strictLess() || !inner.strictLess()) {
            return null;
        }
        if (!isUnconditionalLoopBody(ctx, outer, inner) || !isUnconditionalSimpleLoop(ctx, inner)) {
            return null;
        }
        Set<String> ivNames = Set.of(outer.ivName(), inner.ivName());
        List<Store> stores = collectStores(ctx, inner.blocks());
        if (stores.size() != 1) {
            return null;
        }
        Store st = stores.get(0);
        if (!st.isPlain()) {
            return null;
        }
        if (!hasNoSideEffectsOutside(ctx, outer.blocks(), st)) {
            return null;
        }
        VectorKernelGenerator.ElementType et = toFloatElemType(st.type());
        if (et == null) {
            return null;
        }
        Affine2D outAddr = ctx.resolveAffine2D(st.addr(), ivNames, et.byteSize);
        if (outAddr == null || !outAddr.rowIv().equals(outer.ivName()) || !outAddr.colIv().equals(inner.ivName())
                || outAddr.dy() != 0 || outAddr.dx() != 0) {
            return null;
        }

        List<IrOperand> addTerms = new ArrayList<>();
        collectAddTerms(ctx, st.value(), addTerms, new HashSet<>());
        if (addTerms.size() < 2) {
            return null;
        }

        boolean fuseFma = allFaddsContract(ctx, st.value(), new HashSet<>());
        int inPtr = -1;
        int inStride = -1;
        List<Tap> taps = new ArrayList<>();
        boolean hasNonZeroOffset = false;
        for (IrOperand term : addTerms) {
            if (!(term instanceof Var tv) || !(ctx.defs.get(tv.name()) instanceof BinOp mul) || !"fmul".equals(mul.op())) {
                return null;
            }
            if (!FastMath.canContract(mul.flags())) {
                fuseFma = false;
            }
            Tap tap = matchStencilTap(ctx, mul.lhs(), mul.rhs(), ivNames, outer.ivName(), inner.ivName(), et);
            if (tap == null) {
                tap = matchStencilTap(ctx, mul.rhs(), mul.lhs(), ivNames, outer.ivName(), inner.ivName(), et);
            }
            if (tap == null) {
                return null;
            }
            Affine2D loadAddr = matchStencilLoadAddr(ctx, mul.lhs(), mul.rhs(), ivNames, outer.ivName(), inner.ivName(), et.byteSize);
            if (loadAddr == null) {
                return null;
            }
            if (inPtr < 0) {
                inPtr = loadAddr.ptrParam();
                inStride = loadAddr.ldParam();
            } else if (inPtr != loadAddr.ptrParam() || inStride != loadAddr.ldParam()) {
                return null;
            }
            if (tap.dy() != 0 || tap.dx() != 0) {
                hasNonZeroOffset = true;
            }
            taps.add(tap);
        }
        if (!hasNonZeroOffset) {
            return null;
        }

        int[] dys = new int[taps.size()];
        int[] dxs = new int[taps.size()];
        long[] wBits = new long[taps.size()];
        int[] wParams = new int[taps.size()];
        for (int t = 0; t < taps.size(); t++) {
            Tap tap = taps.get(t);
            dys[t] = tap.dy();
            dxs[t] = tap.dx();
            wBits[t] = tap.weightBits();
            wParams[t] = tap.weightParam();
        }

        int vecWidth = (et == VectorKernelGenerator.ElementType.F32) ? 8 : 4;
        int opsPerElem = taps.size() * 2;
        int bytesMoved = (taps.size() + 1) * et.byteSize;
        ProfitabilityModel.VectorProfitEstimate est = ProfitabilityModel.evaluateVectorKernel(
                new ProfitabilityModel.VectorKernelSpec(
                        toEvalElement(et),
                        ProfitabilityModel.OpClass.FMA_TERNARY,
                        vecWidth,
                        1,
                        opsPerElem,
                        bytesMoved,
                        2,
                        taps.size(),
                        true,
                        false,
                        -1));

        Stencil2DKernelSpec spec = new Stencil2DKernelSpec(
                et, paramTags,
                inPtr, inStride,
                outAddr.ptrParam(), outAddr.ldParam(),
                outer.initParam(), outer.initConst(),
                outer.boundParam(), outer.boundConst(),
                inner.initParam(), inner.initConst(),
                inner.boundParam(), inner.boundConst(),
                dys, dxs, wBits, wParams);

        try {
            Object emitter = emitterForElem(et);
            MethodHandle mh = VectorKernelGenerator.emit2DStencilKernel(spec, (VectorKernelGenerator.IntrinsicEmitter) emitter, fuseFma);
            String pattern = "stencil2D" + et.name() + "x" + taps.size();
            String reason = "lowered 2D " + taps.size() + "-tap stencil across inner x (" + vecWidth + "-lane)";
            HyperLane.Report report = new HyperLane.Report(
                    true, pattern, vecWidth, reason, true, est.breakEvenN(), est.arithmeticIntensity());
            return new HyperLane.Result(Optional.of(mh), report);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static HyperLane.Result tryMatch2DElementwise(FuncContext ctx, int[] paramTags, NatLoop outer, NatLoop inner) {
        if (outer.initParam() >= 0 || outer.initConst() != 0 || inner.initParam() >= 0 || inner.initConst() != 0) {
            return null;
        }
        if (outer.boundParam() < 0 || inner.boundParam() < 0 || !outer.strictLess() || !inner.strictLess()) {
            return null;
        }
        if (!isUnconditionalLoopBody(ctx, outer, inner) || !isUnconditionalSimpleLoop(ctx, inner)) {
            return null;
        }
        Set<String> ivNames = Set.of(outer.ivName(), inner.ivName());
        List<Store> stores = collectStores(ctx, inner.blocks());
        if (stores.size() != 1) {
            return null;
        }
        Store st = stores.get(0);
        if (!st.isPlain()) {
            return null;
        }
        if (!hasNoSideEffectsOutside(ctx, outer.blocks(), st)) {
            return null;
        }
        VectorKernelGenerator.ElementType et = toElemType(st.type());
        if (et == null) {
            return null;
        }
        Affine2D outAddr = ctx.resolveAffine2D(st.addr(), ivNames, et.byteSize);
        if (outAddr == null || !outAddr.rowIv().equals(outer.ivName()) || !outAddr.colIv().equals(inner.ivName())
                || outAddr.dy() != 0 || outAddr.dx() != 0) {
            return null;
        }

        List<Integer> inPtrs = new ArrayList<>();
        List<Integer> inLds = new ArrayList<>();
        Map<String, Integer> inSlotMap = new HashMap<>();
        List<ScalarBinding> scalars = new ArrayList<>();
        Map<String, Integer> scalarSlotMap = new HashMap<>();
        int[] opsCount = {0};

        ExprNode root = buildExpr2D(ctx, st.value(), et, ivNames, outer.ivName(), inner.ivName(),
                inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
        if (root == null || inPtrs.isEmpty()) {
            return null;
        }

        int vecWidth = (et == VectorKernelGenerator.ElementType.F32 || et == VectorKernelGenerator.ElementType.I32) ? 8 : 4;
        int opsPerElem = Math.max(1, opsCount[0]);
        int bytesMoved = (inPtrs.size() + 1) * et.byteSize;
        ProfitabilityModel.OpClass opClass = opsPerElem >= 2
                ? ProfitabilityModel.OpClass.FMA_TERNARY : ProfitabilityModel.OpClass.STREAMING_ALU;
        ProfitabilityModel.VectorProfitEstimate est = ProfitabilityModel.evaluateVectorKernel(
                new ProfitabilityModel.VectorKernelSpec(
                        toEvalElement(et),
                        opClass,
                        vecWidth,
                        1,
                        opsPerElem,
                        bytesMoved,
                        inPtrs.size(),
                        scalars.size(),
                        true,
                        false,
                        -1));

        Elementwise2DKernelSpec spec = new Elementwise2DKernelSpec(
                et, paramTags,
                toIntArray(inPtrs),
                toIntArray(inLds),
                scalars.toArray(new ScalarBinding[0]),
                root,
                outAddr.ptrParam(),
                outAddr.ldParam(),
                outer.boundParam(),
                inner.boundParam());

        try {
            Object emitter = emitterForElem(et);
            MethodHandle mh = VectorKernelGenerator.emit2DElementwiseKernel(spec, (VectorKernelGenerator.IntrinsicEmitter) emitter);
            String pattern = "elem2D" + et.name();
            String reason = "lowered 2D elementwise loop nest (" + vecWidth + "-lane inner, contiguous flattening)";
            HyperLane.Report report = new HyperLane.Report(
                    true, pattern, vecWidth, reason, true, est.breakEvenN(), est.arithmeticIntensity());
            return new HyperLane.Result(Optional.of(mh), report);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ExprNode buildExpr2D(FuncContext ctx, IrOperand op, VectorKernelGenerator.ElementType et,
                                        Set<String> ivNames, String rowIv, String colIv,
                                        List<Integer> inPtrs, List<Integer> inLds, Map<String, Integer> inSlotMap,
                                        List<ScalarBinding> scalars, Map<String, Integer> scalarSlotMap,
                                        int[] opsCount) {
        if (op instanceof FloatConst fc) {
            long bits = (et == VectorKernelGenerator.ElementType.F32)
                    ? Integer.toUnsignedLong(Float.floatToRawIntBits(fc.floatValue()))
                    : Double.doubleToRawLongBits(fc.value());
            String key = "c:" + bits;
            Integer idx = scalarSlotMap.get(key);
            if (idx == null) {
                idx = scalars.size();
                int kind = (et == VectorKernelGenerator.ElementType.F32)
                        ? VectorKernelGenerator.SCALAR_F32_CONST : VectorKernelGenerator.SCALAR_F64_CONST;
                scalars.add(new ScalarBinding(kind, -1, bits));
                scalarSlotMap.put(key, idx);
            }
            ExprNode n = ExprNode.constant(bits);
            n.scalarSlotIndex = idx;
            return n;
        }
        if (op instanceof IntConst ic) {
            long bits = (et == VectorKernelGenerator.ElementType.I32)
                    ? Integer.toUnsignedLong((int) ic.value()) : ic.value();
            String key = "c:" + bits;
            Integer idx = scalarSlotMap.get(key);
            if (idx == null) {
                idx = scalars.size();
                int kind = (et == VectorKernelGenerator.ElementType.I32)
                        ? VectorKernelGenerator.SCALAR_I32_CONST : VectorKernelGenerator.SCALAR_I64_CONST;
                scalars.add(new ScalarBinding(kind, -1, bits));
                scalarSlotMap.put(key, idx);
            }
            ExprNode n = ExprNode.constant(bits);
            n.scalarSlotIndex = idx;
            return n;
        }
        if (!(op instanceof Var v)) {
            return null;
        }
        if (ctx.scalarParams.containsKey(v.name())) {
            int pIdx = ctx.scalarParams.get(v.name());
            String key = "p:" + pIdx;
            Integer idx = scalarSlotMap.get(key);
            if (idx == null) {
                idx = scalars.size();
                int kind = scalarParamKind(et);
                scalars.add(new ScalarBinding(kind, pIdx, 0L));
                scalarSlotMap.put(key, idx);
            }
            return ExprNode.scalar(idx);
        }
        IrInst def = ctx.defs.get(v.name());
        if (def instanceof Load ld && ld.isPlain() && toElemType(ld.type()) == et) {
            Affine2D a = ctx.resolveAffine2D(ld.addr(), ivNames, et.byteSize);
            if (a == null || !a.rowIv().equals(rowIv) || !a.colIv().equals(colIv) || a.dy() != 0 || a.dx() != 0) {
                return null;
            }
            String key = a.ptrParam() + ":" + a.ldParam();
            Integer idx = inSlotMap.get(key);
            if (idx == null) {
                idx = inPtrs.size();
                inPtrs.add(a.ptrParam());
                inLds.add(a.ldParam());
                inSlotMap.put(key, idx);
            }
            return ExprNode.load(idx);
        }
        if (def instanceof BinOp bo) {
            int exprOp = mapBinOp(bo.op(), et);
            if (exprOp < 0) return null;
            if ("fadd".equals(bo.op()) && FastMath.has(bo.flags(), FastMath.CONTRACT)
                    && (et == VectorKernelGenerator.ElementType.F32 || et == VectorKernelGenerator.ElementType.F64)) {
                BinOp lhsMul = (bo.lhs() instanceof Var lv && ctx.defs.get(lv.name()) instanceof BinOp m && "fmul".equals(m.op())) ? m : null;
                BinOp rhsMul = (bo.rhs() instanceof Var rv && ctx.defs.get(rv.name()) instanceof BinOp m && "fmul".equals(m.op())) ? m : null;
                if (lhsMul != null && FastMath.has(lhsMul.flags(), FastMath.CONTRACT)) {
                    ExprNode a = buildExpr2D(ctx, lhsMul.lhs(), et, ivNames, rowIv, colIv, inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
                    ExprNode b = buildExpr2D(ctx, lhsMul.rhs(), et, ivNames, rowIv, colIv, inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
                    ExprNode c = buildExpr2D(ctx, bo.rhs(), et, ivNames, rowIv, colIv, inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
                    if (a != null && b != null && c != null) {
                        opsCount[0] += 2;
                        return ExprNode.fma(a, b, c);
                    }
                } else if (rhsMul != null && FastMath.has(rhsMul.flags(), FastMath.CONTRACT)) {
                    ExprNode a = buildExpr2D(ctx, rhsMul.lhs(), et, ivNames, rowIv, colIv, inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
                    ExprNode b = buildExpr2D(ctx, rhsMul.rhs(), et, ivNames, rowIv, colIv, inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
                    ExprNode c = buildExpr2D(ctx, bo.lhs(), et, ivNames, rowIv, colIv, inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
                    if (a != null && b != null && c != null) {
                        opsCount[0] += 2;
                        return ExprNode.fma(a, b, c);
                    }
                }
            }
            ExprNode a = buildExpr2D(ctx, bo.lhs(), et, ivNames, rowIv, colIv, inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
            ExprNode b = buildExpr2D(ctx, bo.rhs(), et, ivNames, rowIv, colIv, inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
            if (a == null || b == null) return null;
            opsCount[0] += 1;
            return ExprNode.binary(exprOp, a, b);
        }
        if (def instanceof Call c) {
            String callee = c.callee();
            if (c.args().size() == 3 && callee.startsWith("llvm.fma.")) {
                ExprNode a = buildExpr2D(ctx, c.args().get(0), et, ivNames, rowIv, colIv, inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
                ExprNode b = buildExpr2D(ctx, c.args().get(1), et, ivNames, rowIv, colIv, inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
                ExprNode d = buildExpr2D(ctx, c.args().get(2), et, ivNames, rowIv, colIv, inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
                if (a == null || b == null || d == null) return null;
                opsCount[0] += 2;
                return ExprNode.fma(a, b, d);
            }
            if (c.args().size() == 2 && (callee.startsWith("llvm.minnum.") || callee.startsWith("llvm.smin.")
                    || callee.startsWith("llvm.maxnum.") || callee.startsWith("llvm.smax."))) {
                boolean isFp = callee.startsWith("llvm.minnum.") || callee.startsWith("llvm.maxnum.");
                if (isFp && !FastMath.has(c.fastMathFlags(), FastMath.NNAN)) {
                    return null;
                }
                int bop = (callee.startsWith("llvm.minnum.") || callee.startsWith("llvm.smin."))
                        ? VectorKernelGenerator.EXPR_MIN : VectorKernelGenerator.EXPR_MAX;
                ExprNode a = buildExpr2D(ctx, c.args().get(0), et, ivNames, rowIv, colIv, inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
                ExprNode b = buildExpr2D(ctx, c.args().get(1), et, ivNames, rowIv, colIv, inPtrs, inLds, inSlotMap, scalars, scalarSlotMap, opsCount);
                if (a == null || b == null) return null;
                opsCount[0] += 1;
                return ExprNode.binary(bop, a, b);
            }
        }
        return null;
    }

    private static List<NatLoop> discoverLoops(FuncContext ctx) {
        List<IrBlock> blocks = ctx.fn.blocks();
        int n = blocks.size();
        Map<String, Integer> idxMap = new HashMap<>();
        for (int i = 0; i < n; i++) {
            idxMap.put(blocks.get(i).label(), i);
        }
        List<List<Integer>> preds = new ArrayList<>();
        List<List<Integer>> succs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            preds.add(new ArrayList<>());
            succs.add(new ArrayList<>());
        }
        for (int i = 0; i < n; i++) {
            IrTerminator t = blocks.get(i).terminator();
            if (t instanceof Br(String target)) {
                addEdge(i, idxMap.get(target), succs, preds);
            } else if (t instanceof CondBr cb) {
                addEdge(i, idxMap.get(cb.trueTarget()), succs, preds);
                addEdge(i, idxMap.get(cb.falseTarget()), succs, preds);
            } else if (t instanceof LlvmIr.Switch sw) {
                addEdge(i, idxMap.get(sw.defaultTarget()), succs, preds);
                for (LlvmIr.SwitchCase sc : sw.cases()) {
                    addEdge(i, idxMap.get(sc.target()), succs, preds);
                }
            }
        }

        // compute dominators via standard iterative bitset intersection
        BitSet[] dom = new BitSet[n];
        for (int i = 0; i < n; i++) {
            dom[i] = new BitSet(n);
            if (i == 0) dom[i].set(0);
            else dom[i].set(0, n);
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 1; i < n; i++) {
                BitSet next = new BitSet(n);
                boolean first = true;
                for (int p : preds.get(i)) {
                    if (first) {
                        next.or(dom[p]);
                        first = false;
                    } else {
                        next.and(dom[p]);
                    }
                }
                next.set(i);
                if (!next.equals(dom[i])) {
                    dom[i] = next;
                    changed = true;
                }
            }
        }

        Map<Integer, Set<String>> loopBlocksByHeader = new HashMap<>();
        for (int u = 0; u < n; u++) {
            for (int h : succs.get(u)) {
                if (dom[u].get(h)) {
                    Set<String> body = loopBlocksByHeader.computeIfAbsent(h, k -> new HashSet<>());
                    body.add(blocks.get(h).label());
                    Deque<Integer> work = new ArrayDeque<>();
                    if (body.add(blocks.get(u).label())) {
                        work.push(u);
                    }
                    while (!work.isEmpty()) {
                        int x = work.pop();
                        for (int p : preds.get(x)) {
                            if (body.add(blocks.get(p).label())) {
                                work.push(p);
                            }
                        }
                    }
                }
            }
        }

        List<NatLoop> result = new ArrayList<>();
        for (Map.Entry<Integer, Set<String>> e : loopBlocksByHeader.entrySet()) {
            IrBlock header = blocks.get(e.getKey());
            Set<String> body = e.getValue();
            NatLoop nl = analyzeLoopHeader(ctx, header, body);
            if (nl == null) {
                return List.of();
            }
            if (nl.initParam() < 0 && nl.initConst() >= 0 && nl.strictLess()) {
                ctx.nonNegIvs.add(nl.ivName());
            }
            result.add(nl);
        }
        return result;
    }

    private static NatLoop analyzeLoopHeader(FuncContext ctx, IrBlock header, Set<String> body) {
        if (!(header.terminator() instanceof CondBr cb)) {
            return null;
        }
        boolean trueInBody = body.contains(cb.trueTarget());
        boolean falseInBody = body.contains(cb.falseTarget());
        if (!trueInBody || falseInBody) {
            return null;
        }
        // Reject loops with any additional exit edge from body blocks
        for (String lbl : body) {
            if (lbl.equals(header.label())) continue;
            IrBlock b = ctx.byLabel.get(lbl);
            if (b == null) return null;
            IrTerminator t = b.terminator();
            if (t instanceof Br br) {
                if (!body.contains(br.target())) return null;
            } else if (t instanceof CondBr bcb) {
                if (!body.contains(bcb.trueTarget()) || !body.contains(bcb.falseTarget())) return null;
            } else {
                return null;
            }
        }
        if (!(cb.cond() instanceof Var cv) || !(ctx.defs.get(cv.name()) instanceof ICmp cmp)) {
            return null;
        }
        if (!"slt".equals(cmp.pred()) && !"sle".equals(cmp.pred())) {
            return null;
        }
        if (!(cmp.lhs() instanceof Var ivVar)) {
            return null;
        }
        IrPhi ivPhi = ctx.phis.get(ivVar.name());
        if (ivPhi == null || ivPhi.type() != IrType.I32 || ivPhi.incomings().size() != 2) {
            return null;
        }
        IrOperand initOp = null;
        IrOperand stepOp = null;
        for (IrIncoming inc : ivPhi.incomings()) {
            if (body.contains(inc.predLabel())) {
                stepOp = inc.value();
            } else {
                initOp = inc.value();
            }
        }
        if (!isUnitIncrement(ctx, stepOp, ivPhi.dest())) {
            return null;
        }

        int initParam = -1;
        int initConst = 0;
        if (initOp instanceof IntConst ic) {
            initConst = (int) ic.value();
        } else if (initOp instanceof Var iv && ctx.intParams.containsKey(iv.name())) {
            initParam = ctx.intParams.get(iv.name());
        } else {
            return null;
        }

        int boundParam = -1;
        int boundConst = 0;
        if (cmp.rhs() instanceof IntConst bc) {
            boundConst = (int) bc.value();
        } else if (cmp.rhs() instanceof Var bv && ctx.intParams.containsKey(bv.name())) {
            boundParam = ctx.intParams.get(bv.name());
        } else {
            return null;
        }
        boolean strictLess = "slt".equals(cmp.pred());
        if (!strictLess && boundParam < 0) {
            if (boundConst == Integer.MAX_VALUE) {
                return null;
            }
            boundConst += 1;
            strictLess = true;
        }
        return new NatLoop(header.label(), body, ivPhi.dest(), initParam, initConst, boundParam, boundConst, strictLess);
    }

    // Note: NSW is not required for strict `<` (slt) loops starting at 0 with step +1 because
    // the loop terminates at Integer.MAX_VALUE - 1 and cannot wrap; sle with bound >= MAX_VALUE
    // is rejected by matchLoopHeader / callers.
    private static boolean isUnitIncrement(FuncContext ctx, IrOperand stepOp, String ivName) {
        if (!(stepOp instanceof Var sv) || !(ctx.defs.get(sv.name()) instanceof BinOp bo) || !"add".equals(bo.op())) {
            return false;
        }
        if (isVar(bo.lhs(), ivName) && bo.rhs() instanceof IntConst c && c.value() == 1L) return true;
        return isVar(bo.rhs(), ivName) && bo.lhs() instanceof IntConst c2 && c2.value() == 1L;
    }

    private static void addEdge(int from, Integer to, List<List<Integer>> succs, List<List<Integer>> preds) {
        if (to == null) return;
        int t = to;
        succs.get(from).add(t);
        preds.get(t).add(from);
    }

    private static List<Store> collectStores(FuncContext ctx, Set<String> blockLabels) {
        List<Store> out = new ArrayList<>();
        for (String lbl : blockLabels) {
            IrBlock b = ctx.byLabel.get(lbl);
            if (b == null) continue;
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Store st) {
                    out.add(st);
                }
            }
        }
        return out;
    }

    private static Set<String> diffBlocks(Set<String> outer, Set<String> inner) {
        Set<String> diff = new HashSet<>(outer);
        diff.removeAll(inner);
        return diff;
    }

    private static boolean hasNoSideEffectsOutside(FuncContext ctx, Set<String> outerBlocks, Store allowedStore) {
        for (IrBlock b : ctx.fn.blocks()) {
            for (IrInst inst : b.instructions()) {
                if (inst instanceof Store st) {
                    if (st != allowedStore) return false;
                } else if (inst instanceof Load ld) {
                    if (!ld.isPlain()) return false;
                    if (!outerBlocks.contains(b.label())) return false;
                } else if (inst instanceof Call c) {
                    String callee = c.callee();
                    if (!outerBlocks.contains(b.label())) return false;
                    if (!callee.startsWith("llvm.fma.")
                            && !callee.startsWith("llvm.minnum.")
                            && !callee.startsWith("llvm.maxnum.")
                            && !callee.startsWith("llvm.smin.")
                            && !callee.startsWith("llvm.smax.")) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static void collectAddTerms(FuncContext ctx, IrOperand op, List<IrOperand> out, Set<String> seen) {
        if (op instanceof Var v && seen.add(v.name()) && ctx.defs.get(v.name()) instanceof BinOp bo
                && "fadd".equals(bo.op()) && FastMath.canReassociate(bo.flags())) {
            collectAddTerms(ctx, bo.lhs(), out, seen);
            collectAddTerms(ctx, bo.rhs(), out, seen);
            seen.remove(v.name());
            return;
        }
        out.add(op);
    }

    private static boolean allFaddsContract(FuncContext ctx, IrOperand op, Set<String> seen) {
        if (op instanceof Var v && seen.add(v.name()) && ctx.defs.get(v.name()) instanceof BinOp bo
                && "fadd".equals(bo.op())) {
            boolean ok = FastMath.canContract(bo.flags())
                    && allFaddsContract(ctx, bo.lhs(), seen)
                    && allFaddsContract(ctx, bo.rhs(), seen);
            seen.remove(v.name());
            return ok;
        }
        return true;
    }

    private static Tap matchStencilTap(FuncContext ctx, IrOperand maybeLoad, IrOperand maybeWeight,
                                       Set<String> ivNames, String rowIv, String colIv,
                                       VectorKernelGenerator.ElementType et) {
        if (!(maybeLoad instanceof Var lv) || !(ctx.defs.get(lv.name()) instanceof Load ld)
                || !ld.isPlain() || ld.type().byteSize != et.byteSize) {
            return null;
        }
        Affine2D a = ctx.resolveAffine2D(ld.addr(), ivNames, et.byteSize);
        if (a == null || !a.rowIv().equals(rowIv) || !a.colIv().equals(colIv)) {
            return null;
        }
        if (maybeWeight instanceof FloatConst fc) {
            long bits = (et == VectorKernelGenerator.ElementType.F32)
                    ? Integer.toUnsignedLong(Float.floatToRawIntBits(fc.floatValue()))
                    : Double.doubleToRawLongBits(fc.value());
            return new Tap(a.dy(), a.dx(), bits, -1);
        }
        if (maybeWeight instanceof Var wv && ctx.scalarParams.containsKey(wv.name())) {
            return new Tap(a.dy(), a.dx(), 0L, ctx.scalarParams.get(wv.name()));
        }
        return null;
    }

    private static Affine2D matchStencilLoadAddr(FuncContext ctx, IrOperand op1, IrOperand op2,
                                                 Set<String> ivNames, String rowIv, String colIv, int expectedStrideBytes) {
        if (op1 instanceof Var v1 && ctx.defs.get(v1.name()) instanceof Load l1 && l1.isPlain()) {
            Affine2D a = ctx.resolveAffine2D(l1.addr(), ivNames, expectedStrideBytes);
            if (a != null && a.rowIv().equals(rowIv) && a.colIv().equals(colIv)) return a;
        }
        if (op2 instanceof Var v2 && ctx.defs.get(v2.name()) instanceof Load l2 && l2.isPlain()) {
            Affine2D a = ctx.resolveAffine2D(l2.addr(), ivNames, expectedStrideBytes);
            if (a != null && a.rowIv().equals(rowIv) && a.colIv().equals(colIv)) return a;
        }
        return null;
    }

    private static boolean sameAffine(Affine2D a, Affine2D b) {
        return a != null && b != null
                && a.ptrParam() == b.ptrParam()
                && a.ldParam() == b.ldParam()
                && a.rowIv().equals(b.rowIv())
                && a.colIv().equals(b.colIv())
                && a.dy() == b.dy()
                && a.dx() == b.dx();
    }

    private static boolean isLoadOf(FuncContext ctx, IrOperand op, Set<String> ivNames, Affine2D target, int expectedStrideBytes) {
        if (op instanceof Var v && ctx.defs.get(v.name()) instanceof Load ld && ld.isPlain() && ld.type().byteSize == expectedStrideBytes) {
            return sameAffine(ctx.resolveAffine2D(ld.addr(), ivNames, expectedStrideBytes), target);
        }
        return false;
    }

    private static boolean isVar(IrOperand op, String name) {
        return op instanceof Var v && v.name().equals(name);
    }

    private static boolean isUnconditionalLoopBody(FuncContext ctx, NatLoop outer, NatLoop inner) {
        for (String lbl : diffBlocks(outer.blocks(), inner.blocks())) {
            if (lbl.equals(outer.header())) continue;
            IrBlock b = ctx.byLabel.get(lbl);
            if (b == null || !(b.terminator() instanceof Br)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isUnconditionalSimpleLoop(FuncContext ctx, NatLoop loop) {
        for (String lbl : loop.blocks()) {
            if (lbl.equals(loop.header())) continue;
            IrBlock b = ctx.byLabel.get(lbl);
            if (b == null || !(b.terminator() instanceof Br)) {
                return false;
            }
        }
        return true;
    }

    private static int[] buildParamTags(IrFunction fn) {
        List<IrParam> params = fn.params();
        int[] tags = new int[params.size()];
        for (int i = 0; i < params.size(); i++) {
            IrParam p = params.get(i);
            if (p.isHeapArray()) return null;
            IrType t = p.type();
            if (t == IrType.PTR || t == IrType.I64) tags[i] = VectorKernelGenerator.PT_LONG;
            else if (t == IrType.I32) tags[i] = VectorKernelGenerator.PT_INT;
            else if (t == IrType.F32) tags[i] = VectorKernelGenerator.PT_FLOAT;
            else if (t == IrType.F64) tags[i] = VectorKernelGenerator.PT_DOUBLE;
            else return null;
        }
        return tags;
    }

    private static int mapBinOp(String op, VectorKernelGenerator.ElementType et) {
        if (et == VectorKernelGenerator.ElementType.F32 || et == VectorKernelGenerator.ElementType.F64) {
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

    private static int scalarParamKind(VectorKernelGenerator.ElementType et) {
        if (et == VectorKernelGenerator.ElementType.F32) return VectorKernelGenerator.SCALAR_F32_PARAM;
        if (et == VectorKernelGenerator.ElementType.F64) return VectorKernelGenerator.SCALAR_F64_PARAM;
        if (et == VectorKernelGenerator.ElementType.I32) return VectorKernelGenerator.SCALAR_I32_PARAM;
        return VectorKernelGenerator.SCALAR_I64_PARAM;
    }

    private static VectorKernelGenerator.ElementType toFloatElemType(IrType t) {
        if (t == IrType.F32) return VectorKernelGenerator.ElementType.F32;
        if (t == IrType.F64) return VectorKernelGenerator.ElementType.F64;
        return null;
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
        if (t == VectorKernelGenerator.ElementType.F32) return intrinsic.vector.IntrinsicFloat8.emitter();
        if (t == VectorKernelGenerator.ElementType.F64) return intrinsic.vector.IntrinsicDouble4.emitter();
        if (t == VectorKernelGenerator.ElementType.I32) return intrinsic.vector.IntrinsicInt8.emitter();
        if (t == VectorKernelGenerator.ElementType.I64) return intrinsic.vector.IntrinsicLong4.emitter();
        return null;
    }

    private static int[] toIntArray(List<Integer> list) {
        int[] arr = new int[list.size()];
        for (int i = 0; i < list.size(); i++) {
            arr[i] = list.get(i);
        }
        return arr;
    }
}

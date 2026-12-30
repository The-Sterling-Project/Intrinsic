package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.BinOp;
import intrinsic.llvm.LlvmIr.Br;
import intrinsic.llvm.LlvmIr.CondBr;
import intrinsic.llvm.LlvmIr.FCmp;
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
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIr.Select;
import intrinsic.llvm.LlvmIr.Store;
import intrinsic.llvm.LlvmIr.Switch;
import intrinsic.llvm.LlvmIr.SwitchCase;
import intrinsic.llvm.LlvmIr.Unreachable;
import intrinsic.llvm.LlvmIr.Var;
import intrinsic.llvm.LlvmIr.Alloca;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Alive2TranslationValidationTest {
    private static final long SEED = 0xA11CE2L;
    private static final int KERNEL_COUNT = 64;
    private static final Path ALIVE_TV = Path.of("/home/exoduscoder9/IdeaProjects/alive2/build/alive-tv");
    private static final Path CORPUS_DIR = Path.of("build/alive2-corpus");

    @Test
    void generatedKernelsValidateWithAlive2() throws Exception {
        Files.createDirectories(CORPUS_DIR);
        SplittableRandom rnd = new SplittableRandom(SEED);
        List<IrFunction> kernels = generateKernels(rnd);

        assertEquals(KERNEL_COUNT, kernels.size());

        for (int i = 0; i < kernels.size(); i++) {
            IrFunction src = kernels.get(i);
            String srcIr = LlvmIrPrinter.print(src);
            IrFunction parsedSrc = LlvmIrParser.parse(srcIr).functions().get(0);
            assertNotNull(parsedSrc, "src round-trip parse failed for kernel " + i);

            IrFunction tgt = LlvmIrOptimizer.optimize(src);
            String tgtIr = LlvmIrPrinter.print(tgt);
            IrFunction parsedTgt = LlvmIrParser.parse(tgtIr).functions().get(0);
            assertNotNull(parsedTgt, "tgt round-trip parse failed for kernel " + i);

            String name = String.format("%02d_%s", i, src.name());
            Files.writeString(CORPUS_DIR.resolve("src_" + name + ".ll"), srcIr, StandardCharsets.UTF_8);
            Files.writeString(CORPUS_DIR.resolve("tgt_" + name + ".ll"), tgtIr, StandardCharsets.UTF_8);
        }

        if (!Files.isExecutable(ALIVE_TV)) {
            System.out.println("alive-tv not found at " + ALIVE_TV + ", skipping alive-tv execution");
            return;
        }

        for (int i = 0; i < kernels.size(); i++) {
            String name = String.format("%02d_%s", i, kernels.get(i).name());
            Path srcPath = CORPUS_DIR.resolve("src_" + name + ".ll");
            Path tgtPath = CORPUS_DIR.resolve("tgt_" + name + ".ll");
            runAliveTv(srcPath, tgtPath, name);
        }
    }

    private static void runAliveTv(Path src, Path tgt, String name) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(
                ALIVE_TV.toString(),
                "--smt-to=10000",
                "--src-unroll=4",
                "--tgt-unroll=4",
                "--disable-undef-input",
                "--disable-poison-input",
                src.toString(),
                tgt.toString());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        boolean finished = p.waitFor(120, TimeUnit.SECONDS);
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!finished) {
            p.destroyForcibly();
            fail("alive-tv timed out for " + name + "\n" + out);
        }
        if (out.contains("Transformation doesn't verify!") || out.contains("ERROR:")) {
            fail("alive-tv reported a problem for " + name + "\n" + out);
        }
        if (p.exitValue() != 0) {
            fail("alive-tv exited with code " + p.exitValue() + " for " + name + "\n" + out);
        }
        assertTrue(out.contains("0 incorrect transformations"),
                "Unexpected alive-tv result for " + name + "\n" + out);
    }

    private static List<IrFunction> generateKernels(SplittableRandom rnd) {
        List<IrFunction> out = new ArrayList<>();
        // 0-15: straight-line integer/float ALU, bitwise, icmp/fcmp, select, freeze, identities
        for (int i = 0; i < 8; i++) out.add(genIntAluKernel(rnd, "intalu_" + i, false));
        for (int i = 0; i < 4; i++) out.add(genIntAluKernel(rnd, "intalu_cse_" + i, true));
        for (int i = 0; i < 4; i++) out.add(genFloatKernel(rnd, "floatalu_" + i));

        // 16-31: alloca scalar/aggregate promotion (mem2reg/sroa)
        for (int i = 0; i < 6; i++) out.add(genAllocaScalarKernel(rnd, "mem2reg_" + i));
        for (int i = 0; i < 6; i++) out.add(genAllocaArrayKernel(rnd, "sroa_arr_" + i));
        for (int i = 0; i < 4; i++) out.add(genAllocaStructLikeKernel(rnd, "sroa_struct_" + i));

        // 32-47: diamond/switch CFGs for SCCP/CfgSimplify
        for (int i = 0; i < 6; i++) out.add(genDiamondKernel(rnd, "diamond_" + i));
        for (int i = 0; i < 4; i++) out.add(genSwitchKernel(rnd, "switch_" + i));
        for (int i = 0; i < 6; i++) out.add(genConstBranchKernel(rnd, "sccp_cfg_" + i));

        // 48-63: bounded counted loops for loop passes + ADCE
        for (int i = 0; i < 6; i++) out.add(genCountedLoopKernel(rnd, "loop_sum_" + i));
        for (int i = 0; i < 4; i++) out.add(genCountedLoopStoreKernel(rnd, "loop_store_" + i));
        for (int i = 0; i < 3; i++) out.add(genDeadLoopKernel(rnd, "dead_loop_" + i));
        for (int i = 0; i < 3; i++) out.add(genLoopWithInvariantKernel(rnd, "loop_licm_" + i));

        return out;
    }

    private static IrFunction genIntAluKernel(SplittableRandom rnd, String name, boolean withCse) {
        List<IrInst> insts = new ArrayList<>();
        Var a = new Var("%a", IrType.I32);
        Var b = new Var("%b", IrType.I32);
        insts.add(new BinOp("%t0", "add", IrType.I32, a, new IntConst(rnd.nextInt(1, 8), IrType.I32)));
        insts.add(new BinOp("%t1", "add", IrType.I32, new Var("%t0", IrType.I32), new IntConst(rnd.nextInt(1, 8), IrType.I32)));
        if (withCse) {
            insts.add(new BinOp("%t2", "add", IrType.I32, a, new IntConst(5, IrType.I32)));
            insts.add(new BinOp("%t3", "add", IrType.I32, a, new IntConst(5, IrType.I32)));
            insts.add(new BinOp("%t4", "xor", IrType.I32, new Var("%t2", IrType.I32), new Var("%t3", IrType.I32)));
            insts.add(new BinOp("%t5", "or", IrType.I32, new Var("%t1", IrType.I32), new Var("%t4", IrType.I32)));
            IrBlock entry = new IrBlock("entry", List.of(), insts, new Ret(IrType.I32, new Var("%t5", IrType.I32)));
            return new IrFunction(name, IrType.I32, List.of(new IrParam(IrType.I32, "%a"), new IrParam(IrType.I32, "%b")), List.of(entry));
        }
        insts.add(new BinOp("%t2", "sub", IrType.I32, new Var("%t1", IrType.I32), b));
        insts.add(new ICmp("%cmp", "sgt", IrType.I32, new Var("%t2", IrType.I32), new IntConst(0, IrType.I32)));
        insts.add(new Select("%sel", IrType.I32, new Var("%cmp", IrType.I1), new Var("%t2", IrType.I32), b));
        IrBlock entry = new IrBlock("entry", List.of(), insts, new Ret(IrType.I32, new Var("%sel", IrType.I32)));
        return new IrFunction(name, IrType.I32, List.of(new IrParam(IrType.I32, "%a"), new IrParam(IrType.I32, "%b")), List.of(entry));
    }

    private static IrFunction genFloatKernel(SplittableRandom rnd, String name) {
        List<IrInst> insts = new ArrayList<>();
        Var a = new Var("%a", IrType.F32);
        Var b = new Var("%b", IrType.F32);
        insts.add(new BinOp("%t0", "fadd", IrType.F32, a, b));
        insts.add(new Freeze("%t1", IrType.F32, new Var("%t0", IrType.F32)));
        String pred = switch (rnd.nextInt(3)) {
            case 0 -> "olt";
            case 1 -> "ogt";
            default -> "oeq";
        };
        insts.add(new FCmp("%cmp", pred, IrType.F32, new Var("%t1", IrType.F32), b));
        insts.add(new Select("%sel", IrType.F32, new Var("%cmp", IrType.I1), new Var("%t1", IrType.F32), a));
        IrBlock entry = new IrBlock("entry", List.of(), insts, new Ret(IrType.F32, new Var("%sel", IrType.F32)));
        return new IrFunction(name, IrType.F32, List.of(new IrParam(IrType.F32, "%a"), new IrParam(IrType.F32, "%b")), List.of(entry));
    }

    private static IrFunction genAllocaScalarKernel(SplittableRandom rnd, String name) {
        // stack scalar alloca/load/store pattern that mem2reg should promote
        List<IrInst> entryInsts = new ArrayList<>();
        entryInsts.add(new Alloca("%slot", IrType.I32, 1, 4));
        entryInsts.add(new Alloca("%acc", IrType.I32, 1, 4));
        entryInsts.add(new Store(IrType.I32, new Var("%x", IrType.I32), new Var("%slot", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        entryInsts.add(new Store(IrType.I32, new IntConst(0, IrType.I32), new Var("%acc", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        entryInsts.add(new ICmp("%cond", "sgt", IrType.I32, new Var("%x", IrType.I32), new IntConst(0, IrType.I32)));
        CondBr br = new CondBr(new Var("%cond", IrType.I1), "then", "else");

        List<IrInst> thenInsts = new ArrayList<>();
        thenInsts.add(new Load("%v1", IrType.I32, new Var("%slot", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        thenInsts.add(new BinOp("%add", "add", IrType.I32, new Var("%v1", IrType.I32), new IntConst(rnd.nextInt(1, 10), IrType.I32)));
        thenInsts.add(new Store(IrType.I32, new Var("%add", IrType.I32), new Var("%acc", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        IrTerminator thenBr = new Br("merge");

        List<IrInst> elseInsts = new ArrayList<>();
        elseInsts.add(new Load("%v2", IrType.I32, new Var("%slot", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        elseInsts.add(new BinOp("%sub", "sub", IrType.I32, new Var("%v2", IrType.I32), new IntConst(rnd.nextInt(1, 10), IrType.I32)));
        elseInsts.add(new Store(IrType.I32, new Var("%sub", IrType.I32), new Var("%acc", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        IrTerminator elseBr = new Br("merge");

        List<IrInst> mergeInsts = new ArrayList<>();
        mergeInsts.add(new Load("%out", IrType.I32, new Var("%acc", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        Ret ret = new Ret(IrType.I32, new Var("%out", IrType.I32));

        List<IrBlock> blocks = List.of(
                new IrBlock("entry", List.of(), entryInsts, br),
                new IrBlock("then", List.of(), thenInsts, thenBr),
                new IrBlock("else", List.of(), elseInsts, elseBr),
                new IrBlock("merge", List.of(), mergeInsts, ret));
        return new IrFunction(name, IrType.I32, List.of(new IrParam(IrType.I32, "%x")), blocks);
    }

    private static IrFunction genAllocaArrayKernel(SplittableRandom rnd, String name) {
        // [3 x float] local array with constant GEP indices, promotable by SROA/mem2reg
        List<IrInst> insts = new ArrayList<>();
        insts.add(new Alloca("%arr", IrType.F32, 3, 4));
        insts.add(new Gep("%p0", 4, new Var("%arr", IrType.PTR), new IntConst(0, IrType.I64)));
        insts.add(new Gep("%p1", 4, new Var("%arr", IrType.PTR), new IntConst(1, IrType.I64)));
        insts.add(new Gep("%p2", 4, new Var("%arr", IrType.PTR), new IntConst(2, IrType.I64)));
        insts.add(new Store(IrType.F32, new Var("%x", IrType.F32), new Var("%p0", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        insts.add(new Store(IrType.F32, new Var("%y", IrType.F32), new Var("%p1", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        insts.add(new Store(IrType.F32, new Var("%z", IrType.F32), new Var("%p2", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        insts.add(new Load("%l0", IrType.F32, new Var("%p0", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        insts.add(new Load("%l1", IrType.F32, new Var("%p1", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        insts.add(new Load("%l2", IrType.F32, new Var("%p2", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        insts.add(new BinOp("%s0", "fadd", IrType.F32, new Var("%l0", IrType.F32), new Var("%l1", IrType.F32)));
        insts.add(new BinOp("%s1", "fadd", IrType.F32, new Var("%s0", IrType.F32), new Var("%l2", IrType.F32)));
        IrBlock entry = new IrBlock("entry", List.of(), insts, new Ret(IrType.F32, new Var("%s1", IrType.F32)));
        return new IrFunction(name, IrType.F32,
                List.of(new IrParam(IrType.F32, "%x"), new IrParam(IrType.F32, "%y"), new IrParam(IrType.F32, "%z")),
                List.of(entry));
    }

    private static IrFunction genAllocaStructLikeKernel(SplittableRandom rnd, String name) {
        // struct-like {float,float,float} modeled as i8 aggregate alloca + byte GEPs
        List<IrInst> insts = new ArrayList<>();
        insts.add(new Alloca("%obj", IrType.I8, 12, 4));
        insts.add(new Gep("%p0", 1, new Var("%obj", IrType.PTR), new IntConst(0, IrType.I64)));
        insts.add(new Gep("%p1", 1, new Var("%obj", IrType.PTR), new IntConst(4, IrType.I64)));
        insts.add(new Gep("%p2", 1, new Var("%obj", IrType.PTR), new IntConst(8, IrType.I64)));
        insts.add(new Store(IrType.F32, new Var("%x", IrType.F32), new Var("%p0", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        insts.add(new Store(IrType.F32, new Var("%y", IrType.F32), new Var("%p1", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        insts.add(new Store(IrType.F32, new Var("%z", IrType.F32), new Var("%p2", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        insts.add(new Load("%a", IrType.F32, new Var("%p0", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        insts.add(new Load("%b", IrType.F32, new Var("%p1", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        insts.add(new Load("%c", IrType.F32, new Var("%p2", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        insts.add(new BinOp("%s0", "fadd", IrType.F32, new Var("%a", IrType.F32), new Var("%b", IrType.F32)));
        insts.add(new BinOp("%s1", "fadd", IrType.F32, new Var("%s0", IrType.F32), new Var("%c", IrType.F32)));
        IrBlock entry = new IrBlock("entry", List.of(), insts, new Ret(IrType.F32, new Var("%s1", IrType.F32)));
        return new IrFunction(name, IrType.F32,
                List.of(new IrParam(IrType.F32, "%x"), new IrParam(IrType.F32, "%y"), new IrParam(IrType.F32, "%z")),
                List.of(entry));
    }

    private static IrFunction genDiamondKernel(SplittableRandom rnd, String name) {
        List<IrInst> entryInsts = new ArrayList<>();
        entryInsts.add(new ICmp("%cmp", rnd.nextBoolean() ? "sgt" : "slt", IrType.I32, new Var("%x", IrType.I32), new Var("%y", IrType.I32)));
        IrTerminator br = new CondBr(new Var("%cmp", IrType.I1), "then", "else");

        List<IrInst> thenInsts = new ArrayList<>();
        thenInsts.add(new BinOp("%t", "add", IrType.I32, new Var("%x", IrType.I32), new IntConst(rnd.nextInt(1, 10), IrType.I32)));
        List<IrInst> elseInsts = new ArrayList<>();
        elseInsts.add(new BinOp("%e", "sub", IrType.I32, new Var("%x", IrType.I32), new IntConst(rnd.nextInt(1, 10), IrType.I32)));

        IrPhi phi = new IrPhi("%p", IrType.I32, List.of(
                new IrIncoming(new Var("%t", IrType.I32), "then"),
                new IrIncoming(new Var("%e", IrType.I32), "else")));

        List<IrBlock> blocks = List.of(
                new IrBlock("entry", List.of(), entryInsts, br),
                new IrBlock("then", List.of(), thenInsts, new Br("merge")),
                new IrBlock("else", List.of(), elseInsts, new Br("merge")),
                new IrBlock("merge", List.of(phi), List.of(), new Ret(IrType.I32, new Var("%p", IrType.I32))));
        return new IrFunction(name, IrType.I32,
                List.of(new IrParam(IrType.I32, "%x"), new IrParam(IrType.I32, "%y")), blocks);
    }

    private static IrFunction genSwitchKernel(SplittableRandom rnd, String name) {
        List<IrInst> entryInsts = new ArrayList<>();
        int base = rnd.nextInt(0, 3);
        entryInsts.add(new BinOp("%k", "and", IrType.I32, new Var("%x", IrType.I32), new IntConst(3, IrType.I32)));
        Switch sw = new Switch(IrType.I32, new Var("%k", IrType.I32), "d", List.of(
                new SwitchCase(0, "c0"),
                new SwitchCase(1, "c1"),
                new SwitchCase(2, "c2")));

        IrBlock c0 = new IrBlock("c0", List.of(), List.of(new BinOp("%v0", "add", IrType.I32, new Var("%x", IrType.I32), new IntConst(10, IrType.I32))), new Br("m"));
        IrBlock c1 = new IrBlock("c1", List.of(), List.of(new BinOp("%v1", "add", IrType.I32, new Var("%x", IrType.I32), new IntConst(20, IrType.I32))), new Br("m"));
        IrBlock c2 = new IrBlock("c2", List.of(), List.of(new BinOp("%v2", "add", IrType.I32, new Var("%x", IrType.I32), new IntConst(30, IrType.I32))), new Br("m"));
        IrBlock d = new IrBlock("d", List.of(), List.of(new BinOp("%vd", "add", IrType.I32, new Var("%x", IrType.I32), new IntConst(40, IrType.I32))), new Br("m"));
        IrPhi phi = new IrPhi("%r", IrType.I32, List.of(
                new IrIncoming(new Var("%v0", IrType.I32), "c0"),
                new IrIncoming(new Var("%v1", IrType.I32), "c1"),
                new IrIncoming(new Var("%v2", IrType.I32), "c2"),
                new IrIncoming(new Var("%vd", IrType.I32), "d")));
        IrBlock m = new IrBlock("m", List.of(phi), List.of(), new Ret(IrType.I32, new Var("%r", IrType.I32)));

        return new IrFunction(name, IrType.I32, List.of(new IrParam(IrType.I32, "%x")),
                List.of(new IrBlock("entry", List.of(), entryInsts, sw), c0, c1, c2, d, m));
    }

    private static IrFunction genConstBranchKernel(SplittableRandom rnd, String name) {
        // constant condition so SCCP/CfgSimplify can fold
        int c1 = rnd.nextInt(1, 20);
        int c2 = rnd.nextInt(1, 20);
        boolean take = rnd.nextBoolean();
        List<IrInst> entryInsts = new ArrayList<>();
        entryInsts.add(new ICmp("%cond", take ? "eq" : "ne", IrType.I32, new IntConst(c1, IrType.I32), new IntConst(c1, IrType.I32)));
        CondBr br = new CondBr(new Var("%cond", IrType.I1), "then", "else");
        IrBlock thenB = new IrBlock("then", List.of(), List.of(new BinOp("%t", "add", IrType.I32, new Var("%x", IrType.I32), new IntConst(c2, IrType.I32))), new Br("merge"));
        IrBlock elseB = new IrBlock("else", List.of(), List.of(new BinOp("%e", "mul", IrType.I32, new Var("%x", IrType.I32), new IntConst(7, IrType.I32))), new Br("merge"));
        IrPhi phi = new IrPhi("%p", IrType.I32, List.of(
                new IrIncoming(new Var("%t", IrType.I32), "then"),
                new IrIncoming(new Var("%e", IrType.I32), "else")));
        IrBlock merge = new IrBlock("merge", List.of(phi), List.of(new BinOp("%r", "add", IrType.I32, new Var("%p", IrType.I32), new IntConst(1, IrType.I32))),
                new Ret(IrType.I32, new Var("%r", IrType.I32)));
        return new IrFunction(name, IrType.I32, List.of(new IrParam(IrType.I32, "%x")),
                List.of(new IrBlock("entry", List.of(), entryInsts, br), thenB, elseB, merge));
    }

    private static IrFunction genCountedLoopKernel(SplittableRandom rnd, String name) {
        // bounded counted loop, n fixed to 4 in entry to keep alive-tv unroll bounded
        // exercises loop rotate, indvars, licm/adce opportunities, and vectorizer-facing shape
        List<IrInst> entryInsts = new ArrayList<>();
        // use param %n but bound it with a min-like select: n2 = select (n > 4), 4, n  then clamp negative
        entryInsts.add(new ICmp("%gt4", "sgt", IrType.I32, new Var("%n", IrType.I32), new IntConst(4, IrType.I32)));
        entryInsts.add(new Select("%n4", IrType.I32, new Var("%gt4", IrType.I1), new IntConst(4, IrType.I32), new Var("%n", IrType.I32)));
        entryInsts.add(new ICmp("%lt0", "slt", IrType.I32, new Var("%n4", IrType.I32), new IntConst(0, IrType.I32)));
        entryInsts.add(new Select("%nb", IrType.I32, new Var("%lt0", IrType.I1), new IntConst(0, IrType.I32), new Var("%n4", IrType.I32)));
        entryInsts.add(new ICmp("%has", "sgt", IrType.I32, new Var("%nb", IrType.I32), new IntConst(0, IrType.I32)));
        CondBr entryBr = new CondBr(new Var("%has", IrType.I1), "loop", "exit");

        IrPhi iPhi = new IrPhi("%i", IrType.I32, List.of(
                new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                new IrIncoming(new Var("%inc", IrType.I32), "loop")));
        IrPhi sumPhi = new IrPhi("%sum", IrType.I32, List.of(
                new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                new IrIncoming(new Var("%next", IrType.I32), "loop")));
        List<IrInst> loopInsts = new ArrayList<>();
        loopInsts.add(new BinOp("%next", "add", IrType.I32, new Var("%sum", IrType.I32), new Var("%i", IrType.I32)));
        loopInsts.add(new BinOp("%inc", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32)));
        loopInsts.add(new ICmp("%cmp", "slt", IrType.I32, new Var("%inc", IrType.I32), new Var("%nb", IrType.I32)));
        CondBr loopBr = new CondBr(new Var("%cmp", IrType.I1), "loop", "exit");

        IrPhi outPhi = new IrPhi("%out", IrType.I32, List.of(
                new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                new IrIncoming(new Var("%next", IrType.I32), "loop")));

        return new IrFunction(name, IrType.I32, List.of(new IrParam(IrType.I32, "%n")), List.of(
                new IrBlock("entry", List.of(), entryInsts, entryBr),
                new IrBlock("loop", List.of(iPhi, sumPhi), loopInsts, loopBr),
                new IrBlock("exit", List.of(outPhi), List.of(), new Ret(IrType.I32, new Var("%out", IrType.I32)))));
    }

    private static IrFunction genCountedLoopStoreKernel(SplittableRandom rnd, String name) {
        // loop that stores i into a[i], bounded to 4 iterations, exercises memory + indvars
        List<IrInst> entryInsts = new ArrayList<>();
        entryInsts.add(new ICmp("%gt4", "sgt", IrType.I32, new Var("%n", IrType.I32), new IntConst(4, IrType.I32)));
        entryInsts.add(new Select("%n4", IrType.I32, new Var("%gt4", IrType.I1), new IntConst(4, IrType.I32), new Var("%n", IrType.I32)));
        entryInsts.add(new ICmp("%lt0", "slt", IrType.I32, new Var("%n4", IrType.I32), new IntConst(0, IrType.I32)));
        entryInsts.add(new Select("%nb", IrType.I32, new Var("%lt0", IrType.I1), new IntConst(0, IrType.I32), new Var("%n4", IrType.I32)));
        entryInsts.add(new ICmp("%has", "sgt", IrType.I32, new Var("%nb", IrType.I32), new IntConst(0, IrType.I32)));
        CondBr entryBr = new CondBr(new Var("%has", IrType.I1), "loop", "exit");

        IrPhi iPhi = new IrPhi("%i", IrType.I32, List.of(
                new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                new IrIncoming(new Var("%inc", IrType.I32), "loop")));
        List<IrInst> loopInsts = new ArrayList<>();
        loopInsts.add(new intrinsic.llvm.LlvmIr.Cast("%idx", "zext", IrType.I32, new Var("%i", IrType.I32), IrType.I64));
        loopInsts.add(new Gep("%ptr", 4, new Var("%a", IrType.PTR), new Var("%idx", IrType.I64)));
        loopInsts.add(new Store(IrType.I32, new Var("%i", IrType.I32), new Var("%ptr", IrType.PTR), false, LlvmIr.AtomicOrdering.NONE, 4));
        loopInsts.add(new BinOp("%inc", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32)));
        loopInsts.add(new ICmp("%cmp", "slt", IrType.I32, new Var("%inc", IrType.I32), new Var("%nb", IrType.I32)));
        CondBr loopBr = new CondBr(new Var("%cmp", IrType.I1), "loop", "exit");

        return new IrFunction(name, IrType.VOID,
                List.of(new IrParam(IrType.PTR, "%a", true), new IrParam(IrType.I32, "%n")), List.of(
                new IrBlock("entry", List.of(), entryInsts, entryBr),
                new IrBlock("loop", List.of(iPhi), loopInsts, loopBr),
                new IrBlock("exit", List.of(), List.of(), new Ret(IrType.VOID, null))));
    }

    private static IrFunction genDeadLoopKernel(SplittableRandom rnd, String name) {
        // dead loop whose result is unused, ADCE/CfgSimplify should clean up
        // n is bounded to 4 to keep alive-tv unrolling bounded
        List<IrInst> entryInsts = new ArrayList<>();
        entryInsts.add(new ICmp("%gt4", "sgt", IrType.I32, new Var("%n", IrType.I32), new IntConst(4, IrType.I32)));
        entryInsts.add(new Select("%n4", IrType.I32, new Var("%gt4", IrType.I1), new IntConst(4, IrType.I32), new Var("%n", IrType.I32)));
        entryInsts.add(new ICmp("%lt0", "slt", IrType.I32, new Var("%n4", IrType.I32), new IntConst(0, IrType.I32)));
        entryInsts.add(new Select("%nb", IrType.I32, new Var("%lt0", IrType.I1), new IntConst(0, IrType.I32), new Var("%n4", IrType.I32)));
        entryInsts.add(new ICmp("%has", "sgt", IrType.I32, new Var("%nb", IrType.I32), new IntConst(0, IrType.I32)));
        CondBr entryBr = new CondBr(new Var("%has", IrType.I1), "loop", "exit");

        IrPhi iPhi = new IrPhi("%i", IrType.I32, List.of(
                new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                new IrIncoming(new Var("%inc", IrType.I32), "loop")));
        IrPhi accPhi = new IrPhi("%acc", IrType.I32, List.of(
                new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                new IrIncoming(new Var("%accn", IrType.I32), "loop")));
        List<IrInst> loopInsts = new ArrayList<>();
        loopInsts.add(new BinOp("%accn", "add", IrType.I32, new Var("%acc", IrType.I32), new Var("%i", IrType.I32)));
        loopInsts.add(new BinOp("%inc", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32)));
        loopInsts.add(new ICmp("%cmp", "slt", IrType.I32, new Var("%inc", IrType.I32), new Var("%nb", IrType.I32)));
        CondBr loopBr = new CondBr(new Var("%cmp", IrType.I1), "loop", "exit");

        return new IrFunction(name, IrType.I32, List.of(new IrParam(IrType.I32, "%n")), List.of(
                new IrBlock("entry", List.of(), entryInsts, entryBr),
                new IrBlock("loop", List.of(iPhi, accPhi), loopInsts, loopBr),
                new IrBlock("exit", List.of(), List.of(), new Ret(IrType.I32, new IntConst(42, IrType.I32)))));
    }

    private static IrFunction genLoopWithInvariantKernel(SplittableRandom rnd, String name) {
        // loop with a loop-invariant computation (add of params) that LICM can hoist
        List<IrInst> entryInsts = new ArrayList<>();
        entryInsts.add(new ICmp("%gt4", "sgt", IrType.I32, new Var("%n", IrType.I32), new IntConst(4, IrType.I32)));
        entryInsts.add(new Select("%n4", IrType.I32, new Var("%gt4", IrType.I1), new IntConst(4, IrType.I32), new Var("%n", IrType.I32)));
        entryInsts.add(new ICmp("%lt0", "slt", IrType.I32, new Var("%n4", IrType.I32), new IntConst(0, IrType.I32)));
        entryInsts.add(new Select("%nb", IrType.I32, new Var("%lt0", IrType.I1), new IntConst(0, IrType.I32), new Var("%n4", IrType.I32)));
        entryInsts.add(new ICmp("%has", "sgt", IrType.I32, new Var("%nb", IrType.I32), new IntConst(0, IrType.I32)));
        CondBr entryBr = new CondBr(new Var("%has", IrType.I1), "loop", "exit");

        IrPhi iPhi = new IrPhi("%i", IrType.I32, List.of(
                new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                new IrIncoming(new Var("%inc", IrType.I32), "loop")));
        IrPhi sumPhi = new IrPhi("%sum", IrType.I32, List.of(
                new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                new IrIncoming(new Var("%next", IrType.I32), "loop")));
        List<IrInst> loopInsts = new ArrayList<>();
        // invariant: %inv = add %a, %b (does not depend on loop vars)
        loopInsts.add(new BinOp("%inv", "add", IrType.I32, new Var("%a", IrType.I32), new Var("%b", IrType.I32)));
        loopInsts.add(new BinOp("%add1", "add", IrType.I32, new Var("%sum", IrType.I32), new Var("%inv", IrType.I32)));
        loopInsts.add(new BinOp("%next", "add", IrType.I32, new Var("%add1", IrType.I32), new Var("%i", IrType.I32)));
        loopInsts.add(new BinOp("%inc", "add", IrType.I32, new Var("%i", IrType.I32), new IntConst(1, IrType.I32)));
        loopInsts.add(new ICmp("%cmp", "slt", IrType.I32, new Var("%inc", IrType.I32), new Var("%nb", IrType.I32)));
        CondBr loopBr = new CondBr(new Var("%cmp", IrType.I1), "loop", "exit");

        IrPhi outPhi = new IrPhi("%out", IrType.I32, List.of(
                new IrIncoming(new IntConst(0, IrType.I32), "entry"),
                new IrIncoming(new Var("%next", IrType.I32), "loop")));
        return new IrFunction(name, IrType.I32,
                List.of(new IrParam(IrType.I32, "%a"), new IrParam(IrType.I32, "%b"), new IrParam(IrType.I32, "%n")),
                List.of(new IrBlock("entry", List.of(), entryInsts, entryBr),
                        new IrBlock("loop", List.of(iPhi, sumPhi), loopInsts, loopBr),
                        new IrBlock("exit", List.of(outPhi), List.of(), new Ret(IrType.I32, new Var("%out", IrType.I32)))));
    }
}

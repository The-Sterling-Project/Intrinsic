package intrinsic.llvm;

import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.IrOperand;
import intrinsic.llvm.LlvmIr.IrParam;
import intrinsic.llvm.LlvmIr.IrType;
import intrinsic.llvm.pass.AdcePass;
import intrinsic.llvm.pass.CfgSimplifyPass;
import intrinsic.llvm.pass.CorrelatedValuePropagationPass;
import intrinsic.llvm.pass.DeadCodeEliminationPass;
import intrinsic.llvm.pass.DseAndStoreForwardPass;
import intrinsic.llvm.pass.EarlyCsePass;
import intrinsic.llvm.pass.FoldAndPropagatePass;
import intrinsic.llvm.pass.GvnPass;
import intrinsic.llvm.pass.IndVarSimplifyPass;
import intrinsic.llvm.pass.InstCombinePass;
import intrinsic.llvm.pass.IrPassContext;
import intrinsic.llvm.pass.JumpThreadingPass;
import intrinsic.llvm.pass.LicmAndUnswitchPass;
import intrinsic.llvm.pass.LoopIdiomPass;
import intrinsic.llvm.pass.LoopRotatePass;
import intrinsic.llvm.pass.LoopUnrollPass;
import intrinsic.llvm.pass.Mem2RegPass;
import intrinsic.llvm.pass.PassPipelineScheduler;
import intrinsic.llvm.pass.PassPipelineScheduler.ScheduledPass;
import intrinsic.llvm.pass.PassPipelineScheduler.ScheduleResult;
import intrinsic.llvm.pass.ReassociatePass;
import intrinsic.llvm.pass.SccpPass;
import intrinsic.llvm.pass.SroaPass;
import intrinsic.llvm.LlvmIr.IrModule;
import intrinsic.llvm.pass.InlinerPass;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class LlvmIrOptimizer {
    private LlvmIrOptimizer() {
    }

    public static IrModule optimizeModule(IrModule module) {
        return optimizeModule(module, null, Map.of());
    }

    public static IrModule optimizeModule(IrModule module, String entryFunctionName, Map<String, IrOperand> entryConstants) {
        IrModule inlined = InlinerPass.inlineModule(module, entryFunctionName, entryConstants);
        List<IrFunction> out = new ArrayList<>(inlined.functions().size());
        for (IrFunction fn : inlined.functions()) {
            if (fn.blocks().isEmpty()) {
                out.add(fn);
            } else if (fn.name().equals(entryFunctionName) && entryConstants != null && !entryConstants.isEmpty()) {
                out.add(specializeAndOptimize(fn, entryConstants));
            } else {
                out.add(optimize(fn));
            }
        }
        return new IrModule(out);
    }

    public static IrFunction optimize(IrFunction fn) {
        return specializeAndOptimize(fn, Map.of());
    }

    public static IrFunction specializeAndOptimize(IrFunction fn, Map<String, IrOperand> constants) {
        OptimizationResult result = specializeAndOptimizeWithSchedule(fn, constants);
        return result.function();
    }

    public static OptimizationResult optimizeWithSchedule(IrFunction fn) {
        return specializeAndOptimizeWithSchedule(fn, Map.of());
    }

    public static OptimizationResult specializeAndOptimizeWithSchedule(IrFunction fn, Map<String, IrOperand> constants) {
        List<IrParam> remainingParams = new ArrayList<>();
        Map<String, IrOperand> subst = new HashMap<>();
        if (constants != null && !constants.isEmpty()) {
            Map<String, IrType> paramTypes = new HashMap<>();
            for (IrParam p : fn.params()) {
                paramTypes.put(p.name(), p.type());
            }
            for (String key : constants.keySet()) {
                if (!paramTypes.containsKey(key)) {
                    throw new IllegalArgumentException("Unknown constant key: " + key + " (expected leading % and to match a function parameter)");
                }
            }
            for (IrParam p : fn.params()) {
                IrOperand bound = constants.get(p.name());
                if (bound != null) {
                    if (bound.type() != p.type()) {
                        throw new IllegalArgumentException("Constant type mismatch for " + p.name() + ": expected " + p.type() + ", got " + bound.type());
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
            IrFunction empty = new IrFunction(fn.name(), fn.returnType(), remainingParams, List.of(),
                    fn.alwaysInline(), fn.inlineHint(), fn.noInline());
            ScheduleResult schedule = new ScheduleResult(List.of(), 0, 0, true, List.of());
            return new OptimizationResult(empty, schedule);
        }

        List<IrBlock> blocks = SroaPass.splitAggregates(fn.blocks());
        blocks = Mem2RegPass.promoteMemoryToRegister(blocks, subst);
        ScheduleResult schedule = PassPipelineScheduler.run(blocks, remainingParams, subst, defaultPipeline());
        IrFunction optimized = new IrFunction(fn.name(), fn.returnType(), remainingParams, schedule.blocks(),
                fn.alwaysInline(), fn.inlineHint(), fn.noInline());
        return new OptimizationResult(optimized, schedule);
    }

    public record OptimizationResult(IrFunction function, ScheduleResult schedule) {
    }

    static List<ScheduledPass> defaultPipeline() {
        int p = 0;
        return List.of(
                pass("SccpPass", p++, PassPipelineScheduler.ASPECT_ALL, false, false,
                        (blocks, params, subst) -> FoldAndPropagatePass.foldAndPropagate(
                                SccpPass.run(blocks, params, subst), subst)),
                pass("CorrelatedValuePropagationPass", p++, PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CONSTANTS | PassPipelineScheduler.ASPECT_CFG, false, false,
                        (blocks, params, subst) -> CorrelatedValuePropagationPass.run(blocks, subst, params)),
                pass("InstCombinePass", p++, PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CONSTANTS, false, false,
                        (blocks, params, subst) -> InstCombinePass.combine(blocks, subst)),
                pass("DseAndStoreForwardPass", p++, PassPipelineScheduler.ASPECT_MEMORY | PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CFG, false, true,
                        (blocks, params, subst) -> DseAndStoreForwardPass.run(blocks, subst, params)),
                pass("JumpThreadingPass", p++, PassPipelineScheduler.ASPECT_CFG | PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CONSTANTS, false, false,
                        (blocks, params, subst) -> new JumpThreadingPass().run(blocks, new IrPassContext(subst, params))),
                pass("CfgSimplifyPass", p++, PassPipelineScheduler.ASPECT_CFG | PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CONSTANTS, false, false,
                        (blocks, params, subst) -> {
                            List<IrBlock> out = CfgSimplifyPass.pruneUnreachableBlocks(blocks);
                            out = CfgSimplifyPass.collapseSinglePhis(out, subst);
                            out = FoldAndPropagatePass.foldAndPropagate(out, subst);
                            out = CfgSimplifyPass.mergeLinearBlocks(out);
                            return out;
                        }),
                pass("LoopRotatePass", p++, PassPipelineScheduler.ASPECT_LOOPS | PassPipelineScheduler.ASPECT_CFG | PassPipelineScheduler.ASPECT_SSA, true, false,
                        (blocks, params, subst) -> {
                            List<IrBlock> out = LoopRotatePass.rotateLoops(blocks, subst);
                            out = CfgSimplifyPass.pruneUnreachableBlocks(out);
                            out = CfgSimplifyPass.collapseSinglePhis(out, subst);
                            out = FoldAndPropagatePass.foldAndPropagate(out, subst);
                            out = CfgSimplifyPass.mergeLinearBlocks(out);
                            return out;
                        }),
                pass("IndVarSimplifyPass", p++, PassPipelineScheduler.ASPECT_LOOPS | PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CONSTANTS, true, false,
                        (blocks, params, subst) -> IndVarSimplifyPass.simplify(blocks, params, subst)),
                pass("LicmAndUnswitchPass", p++, PassPipelineScheduler.ASPECT_LOOPS | PassPipelineScheduler.ASPECT_CFG | PassPipelineScheduler.ASPECT_MEMORY | PassPipelineScheduler.ASPECT_SSA, true, false,
                        (blocks, params, subst) -> LicmAndUnswitchPass.run(blocks, params, subst)),
                pass("LoopUnrollPass", p++, PassPipelineScheduler.ASPECT_LOOPS | PassPipelineScheduler.ASPECT_CFG | PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CONSTANTS, true, false,
                        (blocks, params, subst) -> {
                            List<IrBlock> out = LoopUnrollPass.unroll(blocks);
                            out = CfgSimplifyPass.pruneUnreachableBlocks(out);
                            out = FoldAndPropagatePass.foldAndPropagate(out, subst);
                            out = CfgSimplifyPass.mergeLinearBlocks(out);
                            out = CfgSimplifyPass.pruneUnreachableBlocks(out);
                            out = CfgSimplifyPass.collapseSinglePhis(out, subst);
                            out = FoldAndPropagatePass.foldAndPropagate(out, subst);
                            out = CfgSimplifyPass.mergeLinearBlocks(out);
                            return out;
                        }),
                pass("ReassociatePass", p++, PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CONSTANTS, false, false,
                        (blocks, params, subst) -> ReassociatePass.reassociate(blocks, params, subst)),
                pass("EarlyCsePass", p++, PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CONSTANTS | PassPipelineScheduler.ASPECT_MEMORY, false, false,
                        (blocks, params, subst) -> {
                            List<IrBlock> out = FoldAndPropagatePass.foldAndPropagate(blocks, subst);
                            return EarlyCsePass.earlyCse(out, subst);
                        }),
                pass("GvnPass", p++, PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CONSTANTS | PassPipelineScheduler.ASPECT_MEMORY | PassPipelineScheduler.ASPECT_CFG, false, false,
                        (blocks, params, subst) -> GvnPass.run(blocks, subst, params)),
                pass("DseAndStoreForwardPass", p++, PassPipelineScheduler.ASPECT_MEMORY | PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CFG, false, true,
                        (blocks, params, subst) -> {
                            List<IrBlock> out = DseAndStoreForwardPass.run(blocks, subst, params);
                            return FoldAndPropagatePass.foldAndPropagate(out, subst);
                        }),
                pass("LoopIdiomPass", p++, PassPipelineScheduler.ASPECT_LOOPS | PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CFG | PassPipelineScheduler.ASPECT_CONSTANTS, true, false,
                        (blocks, params, subst) -> {
                            List<IrBlock> out = LoopIdiomPass.recognizeLoopIdioms(blocks, subst);
                            out = CfgSimplifyPass.pruneUnreachableBlocks(out);
                            return out;
                        }),
                pass("AdcePass", p++, PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CFG | PassPipelineScheduler.ASPECT_MEMORY, false, false,
                        (blocks, params, subst) -> {
                            List<IrBlock> out = CfgSimplifyPass.pruneUnreachableBlocks(blocks);
                            out = AdcePass.run(out);
                            out = CfgSimplifyPass.pruneUnreachableBlocks(out);
                            return out;
                        }),
                pass("DeadCodeEliminationPass", p++, PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CFG, false, false,
                        (blocks, params, subst) -> DeadCodeEliminationPass.eliminateDeadCode(blocks))
        );
    }

    private static ScheduledPass pass(String name,
                                      int priority,
                                      int readsMask,
                                      boolean requiresLoops,
                                      boolean requiresMemory,
                                      PassPipelineScheduler.PassAction action) {
        return new ScheduledPass(name, priority, readsMask, requiresLoops, requiresMemory, action);
    }
}

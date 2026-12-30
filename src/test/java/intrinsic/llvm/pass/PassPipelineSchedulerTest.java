package intrinsic.llvm.pass;

import intrinsic.llvm.LlvmIr.IrBlock;
import intrinsic.llvm.LlvmIr.IrFunction;
import intrinsic.llvm.LlvmIr.Ret;
import intrinsic.llvm.LlvmIrOptimizer;
import intrinsic.llvm.LlvmIrOptimizer.OptimizationResult;
import intrinsic.llvm.LlvmIrParser;
import intrinsic.llvm.pass.PassPipelineScheduler.PassAction;
import intrinsic.llvm.pass.PassPipelineScheduler.ScheduleResult;
import intrinsic.llvm.pass.PassPipelineScheduler.ScheduledPass;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PassPipelineSchedulerTest {

    @Test
    void downstreamToUpstreamWakeupCollapsesToConstantReturn() {
        String ir = """
                define i32 @f(i32 %x) {
                entry:
                  %p = alloca i32, align 4
                  store i32 %x, ptr %p, align 4
                  %v = load i32, ptr %p, align 4
                  %cmp = icmp eq i32 %v, %x
                  br i1 %cmp, label %then, label %else
                then:
                  br label %merge
                else:
                  br label %merge
                merge:
                  %r = phi i32 [ 1, %then ], [ 2, %else ]
                  ret i32 %r
                }
                """;
        OptimizationResult result = LlvmIrOptimizer.specializeAndOptimizeWithSchedule(
                LlvmIrParser.parse(ir).functions().get(0), Map.of());
        IrFunction opt = result.function();
        ScheduleResult schedule = result.schedule();

        assertTrue(schedule.converged());
        assertTrue(schedule.totalPassRuns() > 0);
        assertEquals(1, opt.blocks().size());
        IrBlock only = opt.blocks().get(0);
        assertTrue(only.instructions().isEmpty());
        assertTrue(only.terminator() instanceof Ret ret
                && ret.value() instanceof intrinsic.llvm.LlvmIr.IntConst c
                && c.value() == 1);

        List<String> trace = schedule.executedPassTrace();
        assertTrue(trace.contains("SccpPass"));
        assertTrue(trace.contains("CorrelatedValuePropagationPass"));
        assertTrue(trace.contains("CfgSimplifyPass"));
        assertTrue(trace.contains("DeadCodeEliminationPass"));
        int dse = trace.lastIndexOf("DseAndStoreForwardPass");
        int cvpAfterDse = trace.subList(dse + 1, trace.size()).indexOf("CorrelatedValuePropagationPass");
        assertTrue(cvpAfterDse >= 0, "downstream constant forwarding must wake upstream CVP, trace=" + trace);
        int instCombineAfterCvp = trace.subList(dse + 1, trace.size()).indexOf("InstCombinePass");
        int jumpThreadAfterInstCombine = trace.subList(dse + 1, trace.size()).indexOf("JumpThreadingPass");
        int cfgAfterJump = trace.subList(dse + 1, trace.size()).indexOf("CfgSimplifyPass");
        int dceAfterCfg = trace.subList(dse + 1, trace.size()).indexOf("DeadCodeEliminationPass");
        assertTrue(instCombineAfterCvp >= 0, "trace=" + trace);
        assertTrue(jumpThreadAfterInstCombine > instCombineAfterCvp, "trace=" + trace);
        assertTrue(cfgAfterJump > jumpThreadAfterInstCombine, "trace=" + trace);
        assertTrue(dceAfterCfg > cfgAfterJump, "trace=" + trace);
    }

    @Test
    void loopFreeAndMemoryFreeKernelSkipsPreconditionedPasses() {
        String ir = """
                define i32 @f(i32 %a, i32 %b) {
                entry:
                  %sum = add i32 %a, %b
                  %sum2 = add i32 %a, %b
                  %r = add i32 %sum, %sum2
                  ret i32 %r
                }
                """;
        OptimizationResult result = LlvmIrOptimizer.specializeAndOptimizeWithSchedule(
                LlvmIrParser.parse(ir).functions().get(0), Map.of());
        ScheduleResult schedule = result.schedule();

        assertTrue(schedule.converged());
        List<String> trace = schedule.executedPassTrace();
        assertFalse(trace.contains("LoopRotatePass"));
        assertFalse(trace.contains("IndVarSimplifyPass"));
        assertFalse(trace.contains("LicmAndUnswitchPass"));
        assertFalse(trace.contains("LoopUnrollPass"));
        assertFalse(trace.contains("LoopIdiomPass"));
        assertFalse(trace.contains("DseAndStoreForwardPass"));
        assertTrue(schedule.skippedPassChecks() > 0);
    }

    @Test
    void antiOscillationCycleGuardConvergesWithoutBudgetBurn() {
        List<IrBlock> stateA = LlvmIrParser.parse("""
                define i32 @f() {
                entry:
                  ret i32 1
                }
                """).functions().get(0).blocks();
        List<IrBlock> stateB = LlvmIrParser.parse("""
                define i32 @f() {
                entry:
                  ret i32 2
                }
                """).functions().get(0).blocks();

        PassAction toggle = (blocks, params, subst) -> {
            IrBlock only = blocks.get(0);
            Ret ret = (Ret) only.terminator();
            intrinsic.llvm.LlvmIr.IntConst c = (intrinsic.llvm.LlvmIr.IntConst) ret.value();
            return c.value() == 1 ? stateB : stateA;
        };

        List<ScheduledPass> passes = List.of(
                new ScheduledPass("ToggleA", 0, PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CONSTANTS, false, false, toggle),
                new ScheduledPass("ToggleB", 1, PassPipelineScheduler.ASPECT_SSA | PassPipelineScheduler.ASPECT_CONSTANTS, false, false, toggle)
        );

        ScheduleResult result = PassPipelineScheduler.run(stateA, List.of(), new HashMap<>(), passes, 128);

        assertTrue(result.converged());
        assertTrue(result.totalPassRuns() < 10);
        assertTrue(result.skippedPassChecks() >= 1);
        assertTrue(result.executedPassTrace().size() <= 4);
    }
}

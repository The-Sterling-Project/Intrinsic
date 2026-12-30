package intrinsic.eval;

import intrinsic.eval.ProfitabilityModel.ElementClass;
import intrinsic.eval.ProfitabilityModel.HardwareProfile;
import intrinsic.eval.ProfitabilityModel.OpClass;
import intrinsic.eval.ProfitabilityModel.VectorKernelSpec;
import intrinsic.eval.ProfitabilityModel.VectorProfitEstimate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class ProfitabilityModelTest {

    private static final HardwareProfile X86 = HardwareProfile.of(
            "x86_64",
            16,
            2,
            2,
            32 * 1024,
            64.0,
            512 * 1024,
            32.0,
            8 * 1024 * 1024,
            16.0,
            6.0);

    private static final HardwareProfile AARCH64 = HardwareProfile.of(
            "aarch64",
            32,
            2,
            2,
            32 * 1024,
            64.0,
            512 * 1024,
            32.0,
            8 * 1024 * 1024,
            16.0,
            6.0);

    @Test
    void detectsHardwareProfileWithExpectedShape() {
        HardwareProfile detected = HardwareProfile.detect();
        assertNotNull(detected);
        assertNotNull(detected.arch());
        assertTrue(detected.physicalVecRegs() == 16 || detected.physicalVecRegs() == 32);
        assertEquals(2, detected.reservedScratchRegs());
        assertEquals(2, detected.executionPorts());
        assertTrue(detected.l1Bytes() > 0);
        assertTrue(detected.l2Bytes() >= detected.l1Bytes());
        assertTrue(detected.l3Bytes() >= detected.l2Bytes());
        if ("x86_64".equals(detected.arch()) && detected.physicalVecRegs() == 32) {
            assertEquals(128.0, detected.l1BytesPerCycle());
        } else {
            assertEquals(64.0, detected.l1BytesPerCycle());
        }
        assertEquals(32.0, detected.l2BytesPerCycle());
        assertEquals(16.0, detected.l3BytesPerCycle());
        assertEquals(6.0, detected.dramBytesPerCycle());
    }

    @Test
    void parsesSysfsCacheSizeStrings() {
        assertEquals(32 * 1024, ProfitabilityModel.parseCacheSizeBytes("32K"));
        assertEquals(1024 * 1024, ProfitabilityModel.parseCacheSizeBytes("1024K"));
        assertEquals(96 * 1024 * 1024, ProfitabilityModel.parseCacheSizeBytes("96M"));
        assertEquals(32 * 1024, ProfitabilityModel.parseCacheSizeBytes("32K\n"));
        assertEquals(512 * 1024, ProfitabilityModel.parseCacheSizeBytes("512K"));
        assertEquals(-1, ProfitabilityModel.parseCacheSizeBytes(""));
        assertEquals(-1, ProfitabilityModel.parseCacheSizeBytes(null));
        assertEquals(-1, ProfitabilityModel.parseCacheSizeBytes("garbage"));
    }

    @Test
    void monotonicInTripCountAndArithmeticIntensity() {
        VectorKernelSpec addLoopSmall = new VectorKernelSpec(
                ElementClass.F32, OpClass.STREAMING_ALU, 8, 4,
                1, 12, 2, 0, false, false, 16);
        VectorKernelSpec addLoopMedium = new VectorKernelSpec(
                ElementClass.F32, OpClass.STREAMING_ALU, 8, 4,
                1, 12, 2, 0, false, false, 256);
        VectorKernelSpec addLoopLarge = new VectorKernelSpec(
                ElementClass.F32, OpClass.STREAMING_ALU, 8, 4,
                1, 12, 2, 0, false, false, 1024);

        VectorProfitEstimate e16 = ProfitabilityModel.evaluateVectorKernel(addLoopSmall, X86);
        VectorProfitEstimate e256 = ProfitabilityModel.evaluateVectorKernel(addLoopMedium, X86);
        VectorProfitEstimate e1024 = ProfitabilityModel.evaluateVectorKernel(addLoopLarge, X86);

        assertTrue(e16.estimatedSpeedup() <= e256.estimatedSpeedup() + 1e-9);
        assertTrue(e256.estimatedSpeedup() <= e1024.estimatedSpeedup() + 1e-9);

        VectorKernelSpec addLoop = new VectorKernelSpec(
                ElementClass.F32, OpClass.STREAMING_ALU, 8, 4,
                1, 12, 2, 0, false, false, 1024);
        VectorKernelSpec fmaLoop = new VectorKernelSpec(
                ElementClass.F32, OpClass.FMA_TERNARY, 8, 4,
                2, 12, 3, 0, false, false, 1024);
        VectorKernelSpec dotI8 = new VectorKernelSpec(
                ElementClass.I8, OpClass.REDUCTION_ADD_DOT, 32, 4,
                2, 2, 2, 0, false, true, 1024);

        VectorProfitEstimate addEst = ProfitabilityModel.evaluateVectorKernel(addLoop, X86);
        VectorProfitEstimate fmaEst = ProfitabilityModel.evaluateVectorKernel(fmaLoop, X86);
        VectorProfitEstimate dotEst = ProfitabilityModel.evaluateVectorKernel(dotI8, X86);

        assertTrue(fmaEst.arithmeticIntensity() > addEst.arithmeticIntensity());
        assertTrue(dotEst.arithmeticIntensity() > addEst.arithmeticIntensity());
        assertTrue(fmaEst.estimatedSpeedup() > addEst.estimatedSpeedup());
        assertTrue(dotEst.estimatedSpeedup() > addEst.estimatedSpeedup());
    }

    @Test
    void cacheTierTransitionsStepDownBandwidthAndCapDramUnroll() {
        // exact boundary checks
        assertEquals("L1", ProfitabilityModel.evaluateVectorKernel(specForBytes(32 * 1024, 16, OpClass.STREAMING_ALU, 1), X86).cacheTier());
        assertEquals("L2", ProfitabilityModel.evaluateVectorKernel(specForBytes(32 * 1024 + 16, 16, OpClass.STREAMING_ALU, 1), X86).cacheTier());
        assertEquals("L2", ProfitabilityModel.evaluateVectorKernel(specForBytes(512 * 1024, 16, OpClass.STREAMING_ALU, 1), X86).cacheTier());
        assertEquals("L3", ProfitabilityModel.evaluateVectorKernel(specForBytes(512 * 1024 + 16, 16, OpClass.STREAMING_ALU, 1), X86).cacheTier());
        assertEquals("L3", ProfitabilityModel.evaluateVectorKernel(specForBytes(8 * 1024 * 1024, 16, OpClass.STREAMING_ALU, 1), X86).cacheTier());
        assertEquals("DRAM", ProfitabilityModel.evaluateVectorKernel(specForBytes(8 * 1024 * 1024 + 16, 16, OpClass.STREAMING_ALU, 1), X86).cacheTier());

        // 1 op per 16 bytes moved, AI = 0.0625 (bandwidth bound, below 0.15)
        VectorKernelSpec l1 = specForBytes(16 * 1024, 16, OpClass.STREAMING_ALU, 1);
        VectorKernelSpec l2 = specForBytes(64 * 1024, 16, OpClass.STREAMING_ALU, 1);
        VectorKernelSpec l3 = specForBytes(1024 * 1024, 16, OpClass.STREAMING_ALU, 1);
        VectorKernelSpec dram = specForBytes(16 * 1024 * 1024, 16, OpClass.STREAMING_ALU, 1);

        VectorProfitEstimate eL1 = ProfitabilityModel.evaluateVectorKernel(l1, X86);
        VectorProfitEstimate eL2 = ProfitabilityModel.evaluateVectorKernel(l2, X86);
        VectorProfitEstimate eL3 = ProfitabilityModel.evaluateVectorKernel(l3, X86);
        VectorProfitEstimate eDram = ProfitabilityModel.evaluateVectorKernel(dram, X86);

        assertEquals("L1", eL1.cacheTier());
        assertEquals("L2", eL2.cacheTier());
        assertEquals("L3", eL3.cacheTier());
        assertEquals("DRAM", eDram.cacheTier());

        assertTrue(eL1.estimatedSpeedup() >= eL2.estimatedSpeedup());
        assertTrue(eL2.estimatedSpeedup() >= eL3.estimatedSpeedup());
        assertTrue(eL3.estimatedSpeedup() >= eDram.estimatedSpeedup());

        // bandwidth-bound streaming kernel on DRAM caps unroll at 2
        assertTrue(eDram.recommendedUnroll() <= 2);
        assertTrue(eDram.arithmeticIntensity() < 0.15);
    }

    @Test
    void registerPressureStepsUnrollDown() {
        // budget on x86 is 16 - 2 = 14, liveVecRegs = liveInputVecs + liveConstVecs + U
        VectorKernelSpec lowPressure = new VectorKernelSpec(
                ElementClass.F32, OpClass.FMA_TERNARY, 8, 4,
                1, 12, 8, 0, false, false, 1024);
        VectorKernelSpec mediumPressure = new VectorKernelSpec(
                ElementClass.F32, OpClass.FMA_TERNARY, 8, 4,
                1, 12, 11, 0, false, false, 1024);
        VectorKernelSpec highPressure = new VectorKernelSpec(
                ElementClass.F32, OpClass.FMA_TERNARY, 8, 4,
                1, 12, 13, 0, false, false, 1024);

        VectorProfitEstimate low = ProfitabilityModel.evaluateVectorKernel(lowPressure, X86);
        VectorProfitEstimate medium = ProfitabilityModel.evaluateVectorKernel(mediumPressure, X86);
        VectorProfitEstimate high = ProfitabilityModel.evaluateVectorKernel(highPressure, X86);

        assertEquals(4, low.recommendedUnroll());
        assertEquals(2, medium.recommendedUnroll());
        assertEquals(1, high.recommendedUnroll());

        assertTrue(low.peakLiveVecRegs() <= 14);
        assertTrue(medium.peakLiveVecRegs() <= 14);
        assertTrue(high.peakLiveVecRegs() <= 14);
    }

    @Test
    void breakEvenCrossoverHoldsForEveryKernelType() {
        OpClass[] all = OpClass.values();
        for (int i = 0; i < all.length; i++) {
            OpClass op = all[i];
            VectorKernelSpec spec = representativeSpec(op);
            VectorProfitEstimate base = ProfitabilityModel.evaluateVectorKernel(spec, X86);

            assertNotEquals(Integer.MAX_VALUE, base.breakEvenN(),
                    "breakEvenN should be finite for " + op);
            assertTrue(base.breakEvenN() >= 0, "breakEvenN must be non-negative for " + op);

            VectorKernelSpec below = withKnownTripCount(spec, base.breakEvenN() - 1);
            VectorKernelSpec above = withKnownTripCount(spec, base.breakEvenN() + spec.lanes());

            VectorProfitEstimate belowEst = ProfitabilityModel.evaluateVectorKernel(below, X86);
            VectorProfitEstimate aboveEst = ProfitabilityModel.evaluateVectorKernel(above, X86);

            assertFalse(belowEst.profitable(),
                    "expected not profitable below break-even for " + op + " at N=" + (base.breakEvenN() - 1));
            assertTrue(aboveEst.profitable(),
                    "expected profitable above break-even for " + op + " at N=" + (base.breakEvenN() + spec.lanes()));
        }
    }

    @Test
    void scalarReplacementRejectsDeepWideStructAndAcceptsSmallStruct() {
        ProfitabilityModel.ScalarReplacementEstimate reject = ProfitabilityModel.evaluateScalarReplacement(
                16, 1, 3, 32);
        ProfitabilityModel.ScalarReplacementEstimate accept = ProfitabilityModel.evaluateScalarReplacement(
                3, 1, 1, 6);

        assertFalse(reject.profitable());
        assertTrue(accept.profitable());
        assertTrue(accept.savedCycles() > accept.spillPenaltyCycles());
    }

    @Test
    void monomorphizationRejectsBloatAndAcceptsHotBimorphicSite() {
        ProfitabilityModel.MonomorphizationEstimate reject = ProfitabilityModel.evaluateMonomorphization(
                5, 200, 2);
        ProfitabilityModel.MonomorphizationEstimate accept = ProfitabilityModel.evaluateMonomorphization(
                2, 120, 2);

        assertFalse(reject.profitable());
        assertTrue(accept.profitable());
        assertTrue(accept.devirtGainCycles() > 0.0);
    }

    @Test
    void loopIdiomRejectsTinyTripCountAndAcceptsLargerKnownTripCount() {
        ProfitabilityModel.LoopIdiomEstimate reject = ProfitabilityModel.evaluateLoopIdiom("bitCount", 2);
        ProfitabilityModel.LoopIdiomEstimate accept = ProfitabilityModel.evaluateLoopIdiom("numberOfTrailingZeros", 32);

        assertFalse(reject.profitable());
        assertTrue(accept.profitable());
        assertTrue(accept.breakEvenN() > 0);
    }

    @Test
    void expressionTreeSavingsArePositiveWhenDepthOrNodesReduced() {
        ProfitabilityModel.ExpressionTreeEstimate gain = ProfitabilityModel.evaluateExpressionTree(12, 8, 4, 2);
        ProfitabilityModel.ExpressionTreeEstimate none = ProfitabilityModel.evaluateExpressionTree(4, 2, 2, 0);

        assertTrue(gain.profitable());
        assertTrue(gain.latencySavingsCycles() > 0.0);
        assertFalse(none.profitable());
        assertEquals(0.0, none.latencySavingsCycles());
    }

    private static VectorKernelSpec specForBytes(int workingSetBytes, int bytesMovedPerElem, OpClass opClass, int opsPerElem) {
        int n = Math.max(1, workingSetBytes / bytesMovedPerElem);
        return new VectorKernelSpec(
                ElementClass.F32,
                opClass,
                8,
                4,
                opsPerElem,
                bytesMovedPerElem,
                2,
                0,
                false,
                false,
                n);
    }

    private static VectorKernelSpec withKnownTripCount(VectorKernelSpec spec, int knownTripCount) {
        return new VectorKernelSpec(
                spec.elemType(),
                spec.opClass(),
                spec.lanes(),
                spec.requestedUnroll(),
                spec.opsPerElem(),
                spec.bytesMovedPerElem(),
                spec.liveInputVecs(),
                spec.liveConstVecs(),
                spec.hasAliasGuard(),
                spec.hasHorizontalReduction(),
                knownTripCount);
    }

    private static VectorKernelSpec representativeSpec(OpClass opClass) {
        if (opClass == OpClass.STREAMING_ALU) {
            return new VectorKernelSpec(ElementClass.F32, opClass, 8, 4, 1, 12, 2, 0, false, false, -1);
        }
        if (opClass == OpClass.FMA_TERNARY) {
            return new VectorKernelSpec(ElementClass.F32, opClass, 8, 4, 2, 12, 3, 0, false, false, -1);
        }
        if (opClass == OpClass.REDUCTION_ADD_DOT) {
            return new VectorKernelSpec(ElementClass.I32, opClass, 8, 4, 2, 8, 2, 0, false, true, -1);
        }
        if (opClass == OpClass.REDUCTION_MIN_MAX) {
            return new VectorKernelSpec(ElementClass.F32, opClass, 8, 4, 1, 4, 1, 0, false, true, -1);
        }
        if (opClass == OpClass.WIDENING_DOT) {
            return new VectorKernelSpec(ElementClass.I8, opClass, 16, 4, 2, 2, 2, 0, false, true, -1);
        }
        if (opClass == OpClass.DIV_SQRT) {
            return new VectorKernelSpec(ElementClass.F32, opClass, 8, 4, 1, 8, 1, 0, false, false, -1);
        }
        if (opClass == OpClass.STRIDED_GATHER) {
            return new VectorKernelSpec(ElementClass.F32, opClass, 8, 4, 1, 16, 2, 0, true, false, -1);
        }
        if (opClass == OpClass.PREFIX_SCAN) {
            return new VectorKernelSpec(ElementClass.I32, opClass, 8, 2, 2, 8, 2, 0, false, false, -1);
        }
        if (opClass == OpClass.SLP_PACK) {
            return new VectorKernelSpec(ElementClass.F32, opClass, 4, 1, 2, 12, 2, 1, false, false, -1);
        }
        throw new IllegalArgumentException("Unhandled op class: " + opClass);
    }

    @Test
    void avx512ProfileAllowsHigherUnrollWithoutSpill() {
        HardwareProfile avx512 = HardwareProfile.of(
                "x86_64",
                32,
                2,
                2,
                32 * 1024,
                128.0,
                512 * 1024,
                32.0,
                8 * 1024 * 1024,
                16.0,
                6.0);

        // budget 14 on AVX2 => live 11+4=15 spills, steps down to 2, budget 30 on AVX-512 => fits at 4
        VectorKernelSpec pressure = new VectorKernelSpec(
                ElementClass.F32, OpClass.FMA_TERNARY, 8, 4,
                1, 12, 11, 0, false, false, 1024);

        VectorProfitEstimate avx2 = ProfitabilityModel.evaluateVectorKernel(pressure, X86);
        VectorProfitEstimate avx512Est = ProfitabilityModel.evaluateVectorKernel(pressure, avx512);

        assertEquals(2, avx2.recommendedUnroll());
        assertEquals(4, avx512Est.recommendedUnroll());
        assertTrue(avx2.peakLiveVecRegs() <= 14);
        assertTrue(avx512Est.peakLiveVecRegs() <= 30);
        assertTrue(avx512Est.profitable());
    }

    @Test
    void recommendGemmBlockParamsScalesWithRegisterBudget() {
        HardwareProfile avx2 = X86;
        HardwareProfile avx512 = HardwareProfile.of(
                "x86_64", 32, 2, 2, 32 * 1024, 128.0, 1024 * 1024, 32.0, 16 * 1024 * 1024, 16.0, 6.0);

        int[] p16 = ProfitabilityModel.recommendGemmBlockParams(avx2, 4, 8);
        assertEquals(4, p16[0]);
        assertEquals(2, p16[1]);
        assertTrue((p16[0] * p16[1]) + p16[0] + p16[1] <= 14);
        assertTrue(p16[2] >= 16);
        assertTrue(p16[3] >= p16[0]);
        long l1Budget16 = (32L * 1024L * 3L) / 4L;
        assertTrue(((long) p16[2] * ((long) p16[3] + (long) p16[1] * 8L) * 4L) <= l1Budget16);

        int[] p32 = ProfitabilityModel.recommendGemmBlockParams(avx512, 4, 16);
        int mr = p32[0];
        int nrVecs = p32[1];
        assertTrue((mr * nrVecs) + mr + nrVecs <= 30);
        assertTrue((mr * nrVecs) >= 16);
        assertTrue(
                (mr == 6 && nrVecs == 3)
                        || (mr == 8 && nrVecs == 2)
                        || (mr == 5 && nrVecs == 4)
                        || (mr == 4 && nrVecs == 5),
                "expected a high-utilization 32-reg blocking, got " + mr + "x" + nrVecs);
        assertTrue(p32[2] >= 16);
        assertTrue(p32[3] >= mr);
        long l1Budget32 = (32L * 1024L * 3L) / 4L;
        assertTrue(((long) p32[2] * ((long) p32[3] + (long) nrVecs * 16L) * 4L) <= l1Budget32);
    }

    @Test
    void loadStorePortRooflineAndPrefetcherContentionAffectEstimate() {
        VectorKernelSpec base = new VectorKernelSpec(
                ElementClass.F32, OpClass.STREAMING_ALU, 8, 4,
                1, 12, 2, 0, false, false, 1024);
        VectorKernelSpec manyInputs = new VectorKernelSpec(
                ElementClass.F32, OpClass.STREAMING_ALU, 8, 4,
                1, 28, 6, 0, false, false, 1024);

        VectorProfitEstimate baseEst = ProfitabilityModel.evaluateVectorKernel(base, X86);
        VectorProfitEstimate manyInputsEst = ProfitabilityModel.evaluateVectorKernel(manyInputs, X86);

        // extra load ports and >4 concurrent streams should make the many-input case less profitable
        assertTrue(manyInputsEst.estimatedSpeedup() < baseEst.estimatedSpeedup());
        assertTrue(manyInputsEst.breakEvenN() >= baseEst.breakEvenN());
    }

    @Test
    void dtlbPenaltyAppliesForLargeWorkingSets() {
        // just over 256KB working set (64-entry * 4KB dTLB reach)
        VectorKernelSpec justOverDtlb = new VectorKernelSpec(
                ElementClass.F32, OpClass.STREAMING_ALU, 8, 4,
                1, 16, 2, 0, false, false, (256 * 1024 / 16) + 1);
        // just under 256KB
        VectorKernelSpec underDtlb = new VectorKernelSpec(
                ElementClass.F32, OpClass.STREAMING_ALU, 8, 4,
                1, 16, 2, 0, false, false, (256 * 1024 / 16) - 1);
        // over 8MB working set (L2 STLB reach)
        VectorKernelSpec overStlb = new VectorKernelSpec(
                ElementClass.F32, OpClass.STREAMING_ALU, 8, 4,
                1, 16, 2, 0, false, false, (8 * 1024 * 1024 / 16) + 1);

        VectorProfitEstimate under = ProfitabilityModel.evaluateVectorKernel(underDtlb, X86);
        VectorProfitEstimate overDtlbEst = ProfitabilityModel.evaluateVectorKernel(justOverDtlb, X86);
        VectorProfitEstimate overStlbEst = ProfitabilityModel.evaluateVectorKernel(overStlb, X86);

        assertTrue(overDtlbEst.estimatedSpeedup() <= under.estimatedSpeedup() + 1e-9);
        assertTrue(overStlbEst.estimatedSpeedup() <= overDtlbEst.estimatedSpeedup() + 1e-9);
        assertTrue(overStlbEst.breakEvenN() >= overDtlbEst.breakEvenN());
    }
}

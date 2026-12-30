package intrinsic.eval;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class AdaptiveDispatchTest {

    private static final AtomicInteger SLOW_SINK = new AtomicInteger();
    private static final AtomicInteger PHASE_CALLS = new AtomicInteger();
    private static volatile long SINK;

    @BeforeEach
    void reset() {
        AdaptiveDispatch.resetCacheForTest();
        PHASE_CALLS.set(0);
    }

    public static int slowThenFastInt(int len) {
        if (PHASE_CALLS.getAndIncrement() < 1000) {
            return slowInt(len);
        }
        return fastInt(len);
    }

    public static int fastInt(int len) {
        return len + 1;
    }

    public static int slowInt(int len) {
        int x = SLOW_SINK.get();
        for (int i = 0; i < 40000; i++) {
            x = x + (i ^ (x >>> 1));
        }
        SLOW_SINK.lazySet(x);
        return len + 1;
    }

    public static int scalarOnlyInt(int len) {
        return len * 2;
    }

    public static int vectorOnlyInt(int len) {
        return len * 2;
    }

    public static long fastLong(long base, int len) {
        return base + len;
    }

    public static long slowLong(long base, int len) {
        int x = SLOW_SINK.get();
        for (int i = 0; i < 40000; i++) {
            x = x + (i ^ (x >>> 1));
        }
        SLOW_SINK.lazySet(x);
        return base + len;
    }

    @Test
    void bucketPartitioningFollowsBreakEvenAndLargeThreshold() throws Throwable {
        AdaptiveDispatch.resetCacheForTest();
        MethodHandle scalar = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "scalarOnlyInt",
                MethodType.methodType(int.class, int.class));
        MethodHandle vector = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "vectorOnlyInt",
                MethodType.methodType(int.class, int.class));
        MethodType type = MethodType.methodType(int.class, int.class);

        // breakEven 32 => tiny when len < 32, medium when 32..4096, large when > 4096
        MethodHandle h = AdaptiveDispatch.createAdaptiveHandle("bucket-test", type, scalar, vector, 0, 32);
        // just ensure it is callable for representatives of each bucket
        assertEquals(8, (int) h.invokeExact(4));
        assertEquals(256, (int) h.invokeExact(128));
        assertEquals(10000, (int) h.invokeExact(5000));
    }

    @Test
    void settlesToVectorWhenVectorIsFaster() throws Throwable {
        AdaptiveDispatch.resetCacheForTest();
        MethodHandle scalar = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "slowInt",
                MethodType.methodType(int.class, int.class));
        MethodHandle vector = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "fastInt",
                MethodType.methodType(int.class, int.class));
        MethodType type = MethodType.methodType(int.class, int.class);

        MethodHandle h = AdaptiveDispatch.createAdaptiveHandle("vector-wins", type, scalar, vector, 0, 16);

        // Warm up past C2 warmup threshold, then settle all three buckets
        for (int i = 0; i < 8300; i++) {
            assertEquals(5, (int) h.invokeExact(4));      // TINY
            assertEquals(129, (int) h.invokeExact(128));  // MEDIUM
            assertEquals(5001, (int) h.invokeExact(5000)); // LARGE
        }

        assertTrue(AdaptiveDispatch.isSettled("vector-wins"));
        AdaptiveDispatch.Policy policy = AdaptiveDispatch.policyFor("vector-wins");
        assertNotNull(policy);
        assertEquals(AdaptiveDispatch.Winner.VECTOR, policy.tinyWinner());
        assertEquals(AdaptiveDispatch.Winner.VECTOR, policy.mediumWinner());
        assertEquals(AdaptiveDispatch.Winner.VECTOR, policy.largeWinner());
        assertEquals(0, policy.learnedCutoff());
    }

    @Test
    void settlesToScalarWhenScalarIsFaster() throws Throwable {
        AdaptiveDispatch.resetCacheForTest();
        MethodHandle scalar = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "fastInt",
                MethodType.methodType(int.class, int.class));
        MethodHandle vector = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "slowInt",
                MethodType.methodType(int.class, int.class));
        MethodType type = MethodType.methodType(int.class, int.class);

        MethodHandle h = AdaptiveDispatch.createAdaptiveHandle("scalar-wins", type, scalar, vector, 0, 16);

        for (int i = 0; i < 8300; i++) {
            assertEquals(5, (int) h.invokeExact(4));
            assertEquals(129, (int) h.invokeExact(128));
            assertEquals(5001, (int) h.invokeExact(5000));
        }

        assertTrue(AdaptiveDispatch.isSettled("scalar-wins"));
        AdaptiveDispatch.Policy policy = AdaptiveDispatch.policyFor("scalar-wins");
        assertNotNull(policy);
        assertEquals(AdaptiveDispatch.Winner.SCALAR, policy.tinyWinner());
        assertEquals(AdaptiveDispatch.Winner.SCALAR, policy.mediumWinner());
        assertEquals(AdaptiveDispatch.Winner.SCALAR, policy.largeWinner());
        assertEquals(Integer.MAX_VALUE, policy.learnedCutoff());
    }

    @Test
    void cachedPolicySkipsProbingOnSubsequentHandleCreation() throws Throwable {
        AdaptiveDispatch.resetCacheForTest();
        MethodHandle scalar = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "fastInt",
                MethodType.methodType(int.class, int.class));
        MethodHandle vector = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "slowInt",
                MethodType.methodType(int.class, int.class));
        MethodType type = MethodType.methodType(int.class, int.class);

        MethodHandle first = AdaptiveDispatch.createAdaptiveHandle("cached", type, scalar, vector, 0, 16);
        for (int i = 0; i < 8300; i++) {
            int a = (int) first.invokeExact(4);
            int b = (int) first.invokeExact(128);
            int c = (int) first.invokeExact(5000);
            assertEquals(5, a);
            assertEquals(129, b);
            assertEquals(5001, c);
        }
        assertTrue(AdaptiveDispatch.isSettled("cached"));

        // second handle should use cached policy immediately
        MethodHandle second = AdaptiveDispatch.createAdaptiveHandle("cached", type, scalar, vector, 0, 16);
        assertEquals(5, (int) second.invokeExact(4));
        assertEquals(129, (int) second.invokeExact(128));
        assertEquals(5001, (int) second.invokeExact(5000));
        assertTrue(AdaptiveDispatch.isSettled("cached"));
    }

    @Test
    void mixedPolicyRewiresToGuardedCutoff() throws Throwable {
        AdaptiveDispatch.resetCacheForTest();
        // force a mixed policy, tiny scalar and medium/large vector, so cutoff should be break-even boundary (8 by default in helper)
        AdaptiveDispatch.forceSettleForTest(
                "mixed",
                AdaptiveDispatch.Winner.SCALAR,
                AdaptiveDispatch.Winner.VECTOR,
                AdaptiveDispatch.Winner.VECTOR);

        assertTrue(AdaptiveDispatch.isSettled("mixed"));
        int cutoff = AdaptiveDispatch.learnedCutoff("mixed");
        assertTrue(cutoff > 0 && cutoff < Integer.MAX_VALUE);

        MethodHandle scalar = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "scalarOnlyInt",
                MethodType.methodType(int.class, int.class));
        MethodHandle vector = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "vectorOnlyInt",
                MethodType.methodType(int.class, int.class));
        MethodType type = MethodType.methodType(int.class, int.class);

        MethodHandle h = AdaptiveDispatch.createAdaptiveHandle("mixed", type, scalar, vector, 0, 16);
        // both implementations return len*2, so result is same, but handle must be callable across boundary
        assertEquals(8, (int) h.invokeExact(4));
        assertEquals(256, (int) h.invokeExact(128));
        assertEquals(10000, (int) h.invokeExact(5000));
    }

    @Test
    void guardedCutoffSelectsScalarBelowAndVectorAtOrAbove() throws Throwable {
        AdaptiveDispatch.resetCacheForTest();
        MethodHandle scalar = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "scalarOnlyInt",
                MethodType.methodType(int.class, int.class));
        MethodHandle vector = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "vectorOnlyInt",
                MethodType.methodType(int.class, int.class));
        MethodType type = MethodType.methodType(int.class, int.class);

        // Use distinct behaviors to observe which side was chosen
        MethodHandle scalarMarked = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "markedScalar",
                MethodType.methodType(int.class, int.class));
        MethodHandle vectorMarked = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "markedVector",
                MethodType.methodType(int.class, int.class));

        AdaptiveDispatch.forceSettleForTest(
                "guarded",
                AdaptiveDispatch.Winner.SCALAR,
                AdaptiveDispatch.Winner.VECTOR,
                AdaptiveDispatch.Winner.VECTOR);
        int cutoff = AdaptiveDispatch.learnedCutoff("guarded");
        MethodHandle h = AdaptiveDispatch.createAdaptiveHandle("guarded", type, scalarMarked, vectorMarked, 0, cutoff);

        int below = (int) h.invokeExact(Math.max(0, cutoff - 1));
        int at = (int) h.invokeExact(cutoff);
        assertEquals(100000 + Math.max(0, cutoff - 1), below);
        assertEquals(200000 + cutoff, at);
    }

    public static int markedScalar(int len) {
        return 100000 + len;
    }

    public static int markedVector(int len) {
        return 200000 + len;
    }

    public static void scalarVoid(long a, long b, long c, int len) {
        SINK += a + b + c + len;
    }

    public static void vectorVoid(long a, long b, long c, int len) {
        SINK += a + b + c + len;
    }

    public static float scalarFloat(long base, int len) {
        return (float) (base + len);
    }

    public static float vectorFloat(long base, int len) {
        return (float) (base + len);
    }

    @Test
    void warmupIgnoresSlowInitialVectorCallsAndConvergesToVector() throws Throwable {
        AdaptiveDispatch.resetCacheForTest();
        PHASE_CALLS.set(0);
        MethodHandle scalar = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "slowInt",
                MethodType.methodType(int.class, int.class));
        MethodHandle vector = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "slowThenFastInt",
                MethodType.methodType(int.class, int.class));
        MethodType type = MethodType.methodType(int.class, int.class);

        MethodHandle h = AdaptiveDispatch.createAdaptiveHandle("warmup-vector-wins", type, scalar, vector, 0, 16);

        // Below warmup threshold, SPRT must not settle yet
        for (int i = 0; i < 4000; i++) {
            assertEquals(5, (int) h.invokeExact(4));
            assertEquals(129, (int) h.invokeExact(128));
            assertEquals(5001, (int) h.invokeExact(5000));
        }
        assertFalse(AdaptiveDispatch.isSettled("warmup-vector-wins"));

        for (int i = 0; i < 4300; i++) {
            assertEquals(5, (int) h.invokeExact(4));
            assertEquals(129, (int) h.invokeExact(128));
            assertEquals(5001, (int) h.invokeExact(5000));
        }

        assertTrue(AdaptiveDispatch.isSettled("warmup-vector-wins"));
        AdaptiveDispatch.Policy policy = AdaptiveDispatch.policyFor("warmup-vector-wins");
        assertNotNull(policy);
        assertEquals(AdaptiveDispatch.Winner.VECTOR, policy.mediumWinner());
        assertEquals(AdaptiveDispatch.Winner.VECTOR, policy.largeWinner());
    }

    @Test
    void resetCacheClearsState() throws Throwable {
        AdaptiveDispatch.forceSettleForTest(
                "reset-me",
                AdaptiveDispatch.Winner.SCALAR,
                AdaptiveDispatch.Winner.SCALAR,
                AdaptiveDispatch.Winner.SCALAR);
        assertTrue(AdaptiveDispatch.isSettled("reset-me"));
        AdaptiveDispatch.resetCacheForTest();
        assertFalse(AdaptiveDispatch.isSettled("reset-me"));
        assertEquals(-1, AdaptiveDispatch.learnedCutoff("reset-me"));
    }

    @Test
    void timerOverheadIsCalibratedAndNonNegative() {
        assertTrue(AdaptiveDispatch.TIMER_OVERHEAD_NANOS >= 0L);
        assertTrue(AdaptiveDispatch.TIMER_OVERHEAD_NANOS < 1_000_000_000L);
    }

    @Test
    void empiricalVarianceSprtConvergesWithConsistentSamples() throws Throwable {
        AdaptiveDispatch.resetCacheForTest();
        MethodHandle scalar = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "slowInt",
                MethodType.methodType(int.class, int.class));
        MethodHandle vector = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "fastInt",
                MethodType.methodType(int.class, int.class));
        MethodType type = MethodType.methodType(int.class, int.class);

        MethodHandle h = AdaptiveDispatch.createAdaptiveHandle("empirical-var", type, scalar, vector, 0, 16);

        for (int i = 0; i < 8300; i++) {
            assertEquals(129, (int) h.invokeExact(128));
            assertEquals(5001, (int) h.invokeExact(5000));
            assertEquals(5, (int) h.invokeExact(4));
        }

        assertTrue(AdaptiveDispatch.isSettled("empirical-var"));
        AdaptiveDispatch.Policy policy = AdaptiveDispatch.policyFor("empirical-var");
        assertNotNull(policy);
        assertEquals(AdaptiveDispatch.Winner.VECTOR, policy.mediumWinner());
        assertEquals(AdaptiveDispatch.Winner.VECTOR, policy.largeWinner());
        assertEquals(0, policy.learnedCutoff());
    }

    @Test
    void probingAllocatesZeroBytesOnCallingThreadOnceWarmed() throws Throwable {
        com.sun.management.ThreadMXBean bean =
                (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().threadId();

        MethodType voidType = MethodType.methodType(void.class, long.class, long.class, long.class, int.class);
        MethodType floatType = MethodType.methodType(float.class, long.class, int.class);
        MethodHandle scalarV = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "scalarVoid", voidType);
        MethodHandle vectorV = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "vectorVoid", voidType);
        MethodHandle scalarF = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "scalarFloat", floatType);
        MethodHandle vectorF = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "vectorFloat", floatType);

        for (int round = 0; round < 6; round++) {
            AdaptiveDispatch.resetCacheForTest();
            MethodHandle hv = AdaptiveDispatch.createAdaptiveHandle("alloc-void-" + round, voidType, scalarV, vectorV, 3, 16);
            MethodHandle hf = AdaptiveDispatch.createAdaptiveHandle("alloc-float-" + round, floatType, scalarF, vectorF, 1, 16);
            for (int i = 0; i < 9000; i++) {
                hv.invokeExact(1L, 2L, 3L, 4);
                hv.invokeExact(1L, 2L, 3L, 128);
                hv.invokeExact(1L, 2L, 3L, 5000);
                float fv = (float) hf.invokeExact(10L, 4);
                fv += (float) hf.invokeExact(10L, 128);
                fv += (float) hf.invokeExact(10L, 5000);
                SINK += (long) fv;
            }
        }

        AdaptiveDispatch.resetCacheForTest();
        MethodHandle hv = AdaptiveDispatch.createAdaptiveHandle("alloc-void-final", voidType, scalarV, vectorV, 3, 16);
        MethodHandle hf = AdaptiveDispatch.createAdaptiveHandle("alloc-float-final", floatType, scalarF, vectorF, 1, 16);

        for (int i = 0; i < 6000; i++) {
            hv.invokeExact(1L, 2L, 3L, 4);
            hv.invokeExact(1L, 2L, 3L, 128);
            hv.invokeExact(1L, 2L, 3L, 5000);
            float fv = (float) hf.invokeExact(10L, 4);
            fv += (float) hf.invokeExact(10L, 128);
            fv += (float) hf.invokeExact(10L, 5000);
            SINK += (long) fv;
        }

        long before = bean.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 3465; i++) {
            hv.invokeExact(1L, 2L, 3L, 4);
            hv.invokeExact(1L, 2L, 3L, 128);
            hv.invokeExact(1L, 2L, 3L, 5000);
            float fv = (float) hf.invokeExact(10L, 4);
            fv += (float) hf.invokeExact(10L, 128);
            fv += (float) hf.invokeExact(10L, 5000);
            SINK += (long) fv;
        }
        long after = bean.getThreadAllocatedBytes(tid);
        assertEquals(0L, after - before);
    }

    @Test
    void zeroLengthCallsDoNotPolluteProbeAndConcurrentWarmupStaysBounded() throws Throwable {
        AdaptiveDispatch.resetCacheForTest();
        MethodHandle scalar = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "fastInt",
                MethodType.methodType(int.class, int.class));
        MethodHandle vector = MethodHandles.lookup().findStatic(AdaptiveDispatchTest.class, "slowInt",
                MethodType.methodType(int.class, int.class));
        MethodType type = MethodType.methodType(int.class, int.class);

        MethodHandle h = AdaptiveDispatch.createAdaptiveHandle("zero-len-guard", type, scalar, vector, 0, 16);
        for (int i = 0; i < 6000; i++) {
            assertEquals(1, (int) h.invokeExact(0));
        }
        assertFalse(AdaptiveDispatch.isSettled("zero-len-guard"),
                "len == 0 calls must not settle probe buckets");

        AdaptiveDispatch.resetCacheForTest();
        MethodHandle hConc = AdaptiveDispatch.createAdaptiveHandle("conc-warmup", type, scalar, vector, 0, 16);
        Thread[] threads = new Thread[4];
        for (int t = 0; t < threads.length; t++) {
            threads[t] = new Thread(() -> {
                try {
                    for (int i = 0; i < 3000; i++) {
                        int r = (int) hConc.invokeExact(4);
                        if (r != 5) throw new AssertionError("unexpected: " + r);
                    }
                } catch (Throwable e) {
                    throw new RuntimeException(e);
                }
            });
            threads[t].start();
        }
        for (Thread th : threads) {
            th.join();
        }
        assertTrue(AdaptiveDispatch.policyFor("conc-warmup") != null);
    }
}

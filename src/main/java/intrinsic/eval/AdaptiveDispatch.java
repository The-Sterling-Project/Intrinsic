package intrinsic.eval;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import jdk.internal.vm.annotation.ForceInline;

/**
 * Chooses between scalar and vector implementations at runtime based on measured performance.
 */
public final class AdaptiveDispatch {

    /**
     * Size bucket used for adaptive measurements.
     */
    public enum Bucket {
        /** Small inputs. */
        TINY,
        /** Medium inputs. */
        MEDIUM,
        /** Large inputs. */
        LARGE
    }

    /**
     * The currently selected implementation for a bucket.
     */
    public enum Winner {
        /** Not enough data has been observed. */
        UNDECIDED,
        /** The vector implementation is preferred. */
        VECTOR,
        /** The scalar implementation is preferred. */
        SCALAR
    }

    /**
     * Snapshot of the current adaptive decision for a kernel.
     *
     * @param tinyWinner winner for tiny inputs
     * @param mediumWinner winner for medium inputs
     * @param largeWinner winner for large inputs
     * @param learnedCutoff learned scalar/vector cutoff
     * @param settled whether the policy has settled
     */
    public record Policy(
            Winner tinyWinner,
            Winner mediumWinner,
            Winner largeWinner,
            int learnedCutoff,
            boolean settled
    ) {
    }

    private record CacheKey(String kernelKey, int processors) {
    }

    // Per-bucket probing uses a warmup window, bounded samples, and an SPRT-style decision rule.
    private static final int WARMUP_CALLS_PER_BUCKET = 4_096;
    private static final int MIN_PROBE_SAMPLES = 3;
    private static final int MAX_PROBE_SAMPLES = 16;
    private static final double ALPHA = 0.05;
    private static final double BETA = 0.05;
    private static final double UPPER_BOUND = Math.log((1.0 - BETA) / ALPHA);
    private static final double LOWER_BOUND = Math.log(BETA / (1.0 - ALPHA));
    private static final AtomicBoolean TIMER_CALIBRATED = new AtomicBoolean(false);
    static volatile long TIMER_OVERHEAD_NANOS = 0L;

    private static final ConcurrentHashMap<CacheKey, Policy> CACHE = new ConcurrentHashMap<>();
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

    private AdaptiveDispatch() {
    }

    /**
     * Creates an adaptive method handle that probes scalar and vector variants and settles on a winner.
     *
     * @param kernelKey stable key used to cache the learned policy
     * @param type the method type shared by both implementations
     * @param scalarHandle the scalar implementation
     * @param vectorHandle the vector implementation
     * @param lenParamIndex index of the length parameter in {@code type}
     * @param breakEvenN break-even length used before a bucket has settled
     * @return an adaptive method handle with the same type as the implementations
     * @throws NullPointerException if a required argument is {@code null}
     * @throws IllegalArgumentException if the arguments are inconsistent
     * @throws IllegalStateException if the adaptive target cannot be constructed
     */
    public static MethodHandle createAdaptiveHandle(
            String kernelKey,
            MethodType type,
            MethodHandle scalarHandle,
            MethodHandle vectorHandle,
            int lenParamIndex,
            int breakEvenN) {
        Objects.requireNonNull(kernelKey, "kernelKey");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(scalarHandle, "scalarHandle");
        Objects.requireNonNull(vectorHandle, "vectorHandle");
        if (lenParamIndex < 0 || lenParamIndex >= type.parameterCount()) {
            throw new IllegalArgumentException("lenParamIndex out of range");
        }
        if (type.parameterType(lenParamIndex) != int.class) {
            throw new IllegalArgumentException("len parameter must be int");
        }
        if (!scalarHandle.type().equals(type) || !vectorHandle.type().equals(type)) {
            throw new IllegalArgumentException("handles must match the provided type");
        }

        CacheKey key = new CacheKey(kernelKey, Runtime.getRuntime().availableProcessors());
        Policy cached = CACHE.get(key);
        if (cached != null && cached.settled()) {
            try {
                MethodHandle target = targetForPolicy(cached, type, scalarHandle, vectorHandle, lenParamIndex);
                return target;
            } catch (Throwable t) {
                throw new IllegalStateException("failed to build cached adaptive target", t);
            }
        }

        DispatchSite site = new DispatchSite(key, type, scalarHandle, vectorHandle, lenParamIndex, breakEvenN);
        try {
            // Build a guard test that sees only the length argument but preserves the full call signature.
            MethodHandle decision = LOOKUP.findStatic(
                    AdaptiveDispatch.class,
                    "chooseScalarForCall",
                    MethodType.methodType(boolean.class, DispatchSite.class, int.class));
            decision = MethodHandles.insertArguments(decision, 0, site);
            if (lenParamIndex > 0) {
                Class<?>[] leading = new Class<?>[lenParamIndex];
                for (int i = 0; i < lenParamIndex; i++) {
                    leading[i] = type.parameterType(i);
                }
                decision = MethodHandles.dropArguments(decision, 0, leading);
            }
            for (int i = lenParamIndex + 1; i < type.parameterCount(); i++) {
                decision = MethodHandles.dropArguments(decision, i, type.parameterType(i));
            }
            decision = decision.asType(type.changeReturnType(boolean.class));

            // Probe phase routes through timed wrappers, later settlement swaps the mutable call site target.
            MethodHandle timedScalar = wrapTimedTarget(site, true, scalarHandle, lenParamIndex);
            MethodHandle timedVector = wrapTimedTarget(site, false, vectorHandle, lenParamIndex);
            MethodHandle probeTarget = MethodHandles.guardWithTest(decision, timedScalar, timedVector);
            site.setTarget(probeTarget);
        } catch (Throwable t) {
            throw new IllegalStateException("failed to initialize adaptive dispatch", t);
        }
        return site.dynamicInvoker();
    }

    /**
     * Returns whether the cached policy for a kernel has settled.
     *
     * @param kernelKey the kernel key
     * @return {@code true} if a settled policy exists
     */
    public static boolean isSettled(String kernelKey) {
        Policy policy = CACHE.get(new CacheKey(kernelKey, Runtime.getRuntime().availableProcessors()));
        return policy != null && policy.settled();
    }

    /**
     * Returns the learned cutoff for a kernel, or {@code -1} when unavailable.
     *
     * @param kernelKey the kernel key
     * @return the learned cutoff, or {@code -1}
     */
    public static int learnedCutoff(String kernelKey) {
        Policy policy = CACHE.get(new CacheKey(kernelKey, Runtime.getRuntime().availableProcessors()));
        if (policy == null) {
            return -1;
        }
        return policy.learnedCutoff();
    }

    /**
     * Returns the cached policy for a kernel.
     *
     * @param kernelKey the kernel key
     * @return the cached policy, or {@code null} if none exists
     */
    public static Policy policyFor(String kernelKey) {
        return CACHE.get(new CacheKey(kernelKey, Runtime.getRuntime().availableProcessors()));
    }

    /**
     * Forces a settled policy for tests.
     *
     * @param kernelKey the kernel key
     * @param tinyWinner winner for tiny inputs
     * @param mediumWinner winner for medium inputs
     * @param largeWinner winner for large inputs
     */
    public static void forceSettleForTest(String kernelKey, Winner tinyWinner, Winner mediumWinner, Winner largeWinner) {
        forceSettleForTest(kernelKey, tinyWinner, mediumWinner, largeWinner, 8);
    }

    /**
     * Forces a settled policy for tests.
     *
     * @param kernelKey the kernel key
     * @param tinyWinner winner for tiny inputs
     * @param mediumWinner winner for medium inputs
     * @param largeWinner winner for large inputs
     * @param breakEvenN break-even length used to compute the cutoff
     */
    public static void forceSettleForTest(String kernelKey, Winner tinyWinner, Winner mediumWinner, Winner largeWinner, int breakEvenN) {
        Objects.requireNonNull(kernelKey, "kernelKey");
        Winner tiny = tinyWinner == null ? Winner.UNDECIDED : tinyWinner;
        Winner medium = mediumWinner == null ? Winner.UNDECIDED : mediumWinner;
        Winner large = largeWinner == null ? Winner.UNDECIDED : largeWinner;
        Policy policy = new Policy(tiny, medium, large, computeCutoff(tiny, medium, large, Math.max(breakEvenN, 1)), true);
        CACHE.put(new CacheKey(kernelKey, Runtime.getRuntime().availableProcessors()), policy);
    }

    /**
     * Clears cached policies for tests.
     */
    public static void resetCacheForTest() {
        CACHE.clear();
    }

    private static long calibrateTimerOverheadNanos() {
        try {
            long warmPrev = System.nanoTime();
            for (int i = 0; i < 4_096; i++) {
                long warmNow = System.nanoTime();
                warmPrev = warmNow;
            }
            if (warmPrev == Long.MIN_VALUE) {
                return 0L;
            }
            long[] deltas = new long[256];
            long prev = System.nanoTime();
            for (int i = 0; i < deltas.length; i++) {
                long now = System.nanoTime();
                long d = now - prev;
                deltas[i] = Math.max(0L, d);
                prev = now;
            }
            java.util.Arrays.sort(deltas);
            long median = deltas[deltas.length / 2];
            if (median < 0L) {
                return 0L;
            }
            return Math.min(median, 999_999_999L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static void ensureTimerCalibrated() {
        if (TIMER_CALIBRATED.get()) {
            return;
        }
        synchronized (TIMER_CALIBRATED) {
            if (TIMER_CALIBRATED.get()) {
                return;
            }
            long nanos = calibrateTimerOverheadNanos();
            TIMER_OVERHEAD_NANOS = nanos;
            TIMER_CALIBRATED.set(true);
        }
    }

    private static final class BucketStats {
        final AtomicInteger warmupCalls = new AtomicInteger();
        final AtomicInteger scalarSamples = new AtomicInteger();
        final AtomicInteger vectorSamples = new AtomicInteger();
        double scalarMin = Double.POSITIVE_INFINITY;
        double vectorMin = Double.POSITIVE_INFINITY;
        double scalarMean = 0.0;
        double scalarM2 = 0.0;
        double vectorMean = 0.0;
        double vectorM2 = 0.0;
        final AtomicReference<Winner> winner = new AtomicReference<>(Winner.UNDECIDED);
    }

    private static final class DispatchSite extends MutableCallSite {
        final CacheKey key;
        final MethodType type;
        final MethodHandle scalarHandle;
        final MethodHandle vectorHandle;
        final int lenParamIndex;
        final int breakEvenN;
        final BucketStats tiny;
        final BucketStats medium;
        final BucketStats large;
        final AtomicInteger postSettleCalls;
        final AtomicInteger settledFlag;

        DispatchSite(CacheKey key, MethodType type, MethodHandle scalarHandle, MethodHandle vectorHandle, int lenParamIndex, int breakEvenN) {
            super(type);
            this.key = key;
            this.type = type;
            this.scalarHandle = scalarHandle;
            this.vectorHandle = vectorHandle;
            this.lenParamIndex = lenParamIndex;
            this.breakEvenN = breakEvenN;
            this.tiny = new BucketStats();
            this.medium = new BucketStats();
            this.large = new BucketStats();
            this.postSettleCalls = new AtomicInteger(0);
            this.settledFlag = new AtomicInteger(0);
        }
    }

    @ForceInline
    private static boolean chooseScalarForCall(DispatchSite site, int len) {
        Bucket bucket = bucketFor(len, site.breakEvenN);
        BucketStats stats = statsFor(site, bucket);
        if (stats.warmupCalls.get() < WARMUP_CALLS_PER_BUCKET) {
            return len < site.breakEvenN;
        }
        Winner currentWinner = stats.winner.get();
        if (currentWinner != Winner.UNDECIDED) {
            site.postSettleCalls.getAndIncrement();
            if (shouldSettleSite(site)) {
                settleSite(site);
            }
            return currentWinner == Winner.SCALAR;
        }
        return chooseScalar(stats);
    }

    @ForceInline
    private static long startProbeTimer(DispatchSite site, int len) {
        if (len <= 0 || site.settledFlag.get() != 0) {
            return 0L;
        }
        Bucket bucket = bucketFor(len, site.breakEvenN);
        BucketStats stats = statsFor(site, bucket);
        if (stats.winner.get() != Winner.UNDECIDED) {
            return 0L;
        }
        // Warm up the bucket before sampling to reduce first-hit and JIT noise.
        if (stats.warmupCalls.get() < WARMUP_CALLS_PER_BUCKET) {
            stats.warmupCalls.incrementAndGet();
            return 0L;
        }
        ensureTimerCalibrated();
        return System.nanoTime();
    }

    @ForceInline
    private static void finishProbeSample(Throwable thrown, DispatchSite site, boolean scalar, long startNanos, int len) {
        if (thrown != null || startNanos == 0L || len <= 0) {
            return;
        }
        Bucket bucket = bucketFor(len, site.breakEvenN);
        BucketStats stats = statsFor(site, bucket);
        if (stats.winner.get() != Winner.UNDECIDED) {
            if (shouldSettleSite(site)) {
                settleSite(site);
            }
            return;
        }
        long netElapsed = Math.max(1L, (System.nanoTime() - startNanos) - TIMER_OVERHEAD_NANOS);
        recordSample(stats, scalar, netElapsed, len);
        maybeSettleBucket(stats);
        if (shouldSettleSite(site)) {
            settleSite(site);
        }
    }

    private static MethodHandle wrapTimedTarget(DispatchSite site, boolean scalar, MethodHandle targetHandle, int lenParamIndex) throws Throwable {
        MethodType type = targetHandle.type();
        Class<?> rType = type.returnType();

        // The target does not take the timer value, so insert and later drop a synthetic long argument.
        MethodHandle droppedTarget = MethodHandles.dropArguments(targetHandle, 0, long.class);

        MethodHandle cleanupVoid = LOOKUP.findStatic(
                AdaptiveDispatch.class,
                "finishProbeSample",
                MethodType.methodType(void.class, Throwable.class, DispatchSite.class, boolean.class, long.class, int.class));
        cleanupVoid = MethodHandles.insertArguments(cleanupVoid, 1, site, scalar);
        // (Throwable, long startNanos, int len) -> void

        if (lenParamIndex > 0) {
            Class<?>[] leading = new Class<?>[lenParamIndex];
            for (int i = 0; i < lenParamIndex; i++) {
                leading[i] = type.parameterType(i);
            }
            cleanupVoid = MethodHandles.dropArguments(cleanupVoid, 2, leading);
        }
        int tailStart = 3 + lenParamIndex;
        for (int i = lenParamIndex + 1; i < type.parameterCount(); i++) {
            cleanupVoid = MethodHandles.dropArguments(cleanupVoid, tailStart, type.parameterType(i));
            tailStart++;
        }
        // (Throwable, long startNanos, <params...>) -> void

        MethodHandle cleanupHandle;
        if (rType == void.class) {
            cleanupHandle = cleanupVoid;
            // (Throwable, long startNanos, <params...>) -> void
        } else {
            MethodHandle sideEffect = MethodHandles.dropArguments(cleanupVoid, 1, rType);
            // (Throwable, R, long startNanos, <params...>) -> void
            MethodHandle ret = MethodHandles.dropArguments(MethodHandles.identity(rType), 0, Throwable.class);
            // (Throwable, R) -> R
            ret = MethodHandles.dropArguments(ret, 2, long.class);
            // (Throwable, R, long startNanos) -> R
            if (type.parameterCount() > 0) {
                ret = MethodHandles.dropArguments(ret, 3, type.parameterArray());
            }
            // (Throwable, R, long startNanos, <params...>) -> R
            cleanupHandle = MethodHandles.foldArguments(ret, 0, sideEffect);
        }

        MethodHandle tryFinallyHandle = MethodHandles.tryFinally(droppedTarget, cleanupHandle);

        MethodHandle startTimer = LOOKUP.findStatic(
                AdaptiveDispatch.class,
                "startProbeTimer",
                MethodType.methodType(long.class, DispatchSite.class, int.class));
        startTimer = MethodHandles.insertArguments(startTimer, 0, site);
        if (lenParamIndex > 0) {
            Class<?>[] leading = new Class<?>[lenParamIndex];
            for (int i = 0; i < lenParamIndex; i++) {
                leading[i] = type.parameterType(i);
            }
            startTimer = MethodHandles.dropArguments(startTimer, 0, leading);
        }
        for (int i = lenParamIndex + 1; i < type.parameterCount(); i++) {
            startTimer = MethodHandles.dropArguments(startTimer, i, type.parameterType(i));
        }
        startTimer = startTimer.asType(type.changeReturnType(long.class));

        return MethodHandles.foldArguments(tryFinallyHandle, 0, startTimer);
    }

    private static boolean chooseScalar(BucketStats stats) {
        int s = stats.scalarSamples.get();
        int v = stats.vectorSamples.get();
        if (s >= MAX_PROBE_SAMPLES && v >= MAX_PROBE_SAMPLES) {
            return false;
        }
        if (s >= MAX_PROBE_SAMPLES) {
            return false;
        }
        if (v >= MAX_PROBE_SAMPLES) {
            return true;
        }
        return s <= v;
    }

    private static void recordSample(BucketStats stats, boolean scalar, long netElapsedNanos, int elems) {
        long safeElapsed = Math.max(1L, netElapsedNanos);
        long safeElems = elems <= 0 ? 1L : (long) elems;
        double perElem = (double) safeElapsed / (double) safeElems;
        synchronized (stats) {
            if (scalar) {
                int n = stats.scalarSamples.incrementAndGet();
                if (perElem < stats.scalarMin) {
                    stats.scalarMin = perElem;
                }
                double delta = perElem - stats.scalarMean;
                stats.scalarMean += delta / n;
                double delta2 = perElem - stats.scalarMean;
                stats.scalarM2 += delta * delta2;
            } else {
                int n = stats.vectorSamples.incrementAndGet();
                if (perElem < stats.vectorMin) {
                    stats.vectorMin = perElem;
                }
                double delta = perElem - stats.vectorMean;
                stats.vectorMean += delta / n;
                double delta2 = perElem - stats.vectorMean;
                stats.vectorM2 += delta * delta2;
            }
        }
    }

    private static void maybeSettleBucket(BucketStats stats) {
        if (stats.winner.get() != Winner.UNDECIDED) {
            return;
        }
        int sCount;
        int vCount;
        double meanS;
        double meanV;
        double minS;
        double minV;
        double sM2;
        double vM2;
        synchronized (stats) {
            sCount = stats.scalarSamples.get();
            vCount = stats.vectorSamples.get();
            meanS = stats.scalarMean;
            meanV = stats.vectorMean;
            minS = stats.scalarMin;
            minV = stats.vectorMin;
            sM2 = stats.scalarM2;
            vM2 = stats.vectorM2;
        }
        if (sCount < MIN_PROBE_SAMPLES || vCount < MIN_PROBE_SAMPLES) {
            return;
        }
        if (!Double.isFinite(minS) || !Double.isFinite(minV) || minS <= 0.0 || minV <= 0.0) {
            if (sCount >= MAX_PROBE_SAMPLES && vCount >= MAX_PROBE_SAMPLES) {
                Winner forced = Double.isFinite(minV) && Double.isFinite(minS) && minV < minS
                        ? Winner.VECTOR
                        : Winner.SCALAR;
                stats.winner.compareAndSet(Winner.UNDECIDED, forced);
            }
            return;
        }

        // Wald SPRT for H1, meanV <= 0.90 * meanS versus H0, meanV >= meanS
        double delta = 0.10 * meanS;
        double sS2 = sCount > 1 ? (sM2 / (double) (sCount - 1)) : 0.0;
        double sV2 = vCount > 1 ? (vM2 / (double) (vCount - 1)) : 0.0;
        double sigma2 = Math.max(sS2 + sV2, (0.05 * meanS) * (0.05 * meanS));
        if (sigma2 <= 0.0 || !Double.isFinite(sigma2)) {
            sigma2 = 1.0;
        }
        int n = Math.min(sCount, vCount);
        double llr = ((double) n * delta / sigma2) * ((meanS - meanV) - (delta / 2.0));

        if (llr >= UPPER_BOUND) {
            stats.winner.compareAndSet(Winner.UNDECIDED, Winner.VECTOR);
            return;
        }
        if (llr <= LOWER_BOUND) {
            stats.winner.compareAndSet(Winner.UNDECIDED, Winner.SCALAR);
            return;
        }
        if (sCount >= MAX_PROBE_SAMPLES && vCount >= MAX_PROBE_SAMPLES) {
            if (minV <= 0.90 * minS) {
                stats.winner.compareAndSet(Winner.UNDECIDED, Winner.VECTOR);
            } else if (minS <= 0.90 * minV) {
                stats.winner.compareAndSet(Winner.UNDECIDED, Winner.SCALAR);
            } else if (meanV <= meanS) {
                stats.winner.compareAndSet(Winner.UNDECIDED, Winner.VECTOR);
            } else {
                stats.winner.compareAndSet(Winner.UNDECIDED, Winner.SCALAR);
            }
        }
    }



    private static boolean shouldSettleSite(DispatchSite site) {
        return allSettled(site) || hasStaleSettledBucket(site);
    }

    private static boolean hasStaleSettledBucket(DispatchSite site) {
        // Settle once any bucket has settled AND enough additional calls have occurred that
        // unvisited buckets are unlikely to be reached on this call site.
        int settledCount = (site.tiny.winner.get() != Winner.UNDECIDED ? 1 : 0)
                + (site.medium.winner.get() != Winner.UNDECIDED ? 1 : 0)
                + (site.large.winner.get() != Winner.UNDECIDED ? 1 : 0);
        return settledCount > 0 && site.postSettleCalls.get() >= WARMUP_CALLS_PER_BUCKET;
    }

    private static boolean allSettled(DispatchSite site) {
        return site.tiny.winner.get() != Winner.UNDECIDED
                && site.medium.winner.get() != Winner.UNDECIDED
                && site.large.winner.get() != Winner.UNDECIDED;
    }

    private static BucketStats statsFor(DispatchSite site, Bucket bucket) {
        if (bucket == Bucket.TINY) {
            return site.tiny;
        }
        if (bucket == Bucket.MEDIUM) {
            return site.medium;
        }
        return site.large;
    }

    private static Bucket bucketFor(int len, int breakEvenN) {
        int tinyCutoff = Math.max(8, breakEvenN);
        if (len < tinyCutoff) {
            return Bucket.TINY;
        }
        if (len <= 4096) {
            return Bucket.MEDIUM;
        }
        return Bucket.LARGE;
    }

    private static void settleSite(DispatchSite site) {
        if (!site.settledFlag.compareAndSet(0, 1)) {
            return;
        }
        Winner tiny = site.tiny.winner.get();
        Winner medium = site.medium.winner.get();
        Winner large = site.large.winner.get();
        // Unseen buckets fall back to break-even heuristics so settlement can still produce a concrete target.
        if (tiny == Winner.UNDECIDED) {
            tiny = site.breakEvenN > 0 ? Winner.SCALAR : Winner.VECTOR;
        }
        if (medium == Winner.UNDECIDED) {
            medium = 128 >= site.breakEvenN ? Winner.VECTOR : Winner.SCALAR;
        }
        if (large == Winner.UNDECIDED) {
            large = 16384 >= site.breakEvenN ? Winner.VECTOR : Winner.SCALAR;
        }
        int cutoff = computeCutoff(tiny, medium, large, site.breakEvenN);
        Policy policy = new Policy(tiny, medium, large, cutoff, true);
        try {
            MethodHandle target = targetForPolicy(policy, site.type, site.scalarHandle, site.vectorHandle, site.lenParamIndex);
            // Rewire the mutable call site and publish the learned policy for future handle creation.
            site.setTarget(target);
            MutableCallSite.syncAll(new MutableCallSite[]{site});
            CACHE.put(site.key, policy);
        } catch (Throwable t) {
            // keep probe target as safe fallback if rewiring fails
            site.settledFlag.set(0);
        }
    }

    private static MethodHandle targetForPolicy(
            Policy policy,
            MethodType type,
            MethodHandle scalarHandle,
            MethodHandle vectorHandle,
            int lenParamIndex) throws Throwable {
        Winner tiny = policy.tinyWinner();
        Winner medium = policy.mediumWinner();
        Winner large = policy.largeWinner();
        if (tiny == Winner.VECTOR && medium == Winner.VECTOR && large == Winner.VECTOR) {
            return vectorHandle;
        }
        if (tiny == Winner.SCALAR && medium == Winner.SCALAR && large == Winner.SCALAR) {
            return scalarHandle;
        }
        int cutoff = policy.learnedCutoff();
        if (cutoff <= 0) {
            return vectorHandle;
        }
        if (cutoff == Integer.MAX_VALUE) {
            return scalarHandle;
        }
        MethodHandle test = buildCutoffTest(type, lenParamIndex, cutoff);
        return MethodHandles.guardWithTest(test, scalarHandle, vectorHandle);
    }

    private static int computeCutoff(Winner tiny, Winner medium, Winner large, int breakEvenN) {
        int tinyBoundary = (int) Math.clamp(breakEvenN, 8L, Integer.MAX_VALUE);
        if (tiny == Winner.VECTOR && medium == Winner.VECTOR && large == Winner.VECTOR) {
            return 0;
        }
        if (tiny == Winner.SCALAR && medium == Winner.SCALAR && large == Winner.SCALAR) {
            return Integer.MAX_VALUE;
        }
        if (tiny == Winner.SCALAR && medium == Winner.VECTOR && large == Winner.VECTOR) {
            return tinyBoundary;
        }
        if (tiny == Winner.SCALAR && medium == Winner.SCALAR && large == Winner.VECTOR) {
            return Math.max(4097, tinyBoundary);
        }
        if (tiny == Winner.VECTOR && medium == Winner.VECTOR && large == Winner.SCALAR) {
            // single cutoff cannot represent a trailing scalar region, so prefer vector
            return 0;
        }
        if (tiny == Winner.VECTOR && medium == Winner.SCALAR && large == Winner.SCALAR) {
            // single cutoff cannot represent a leading vector region, so prefer scalar
            return Integer.MAX_VALUE;
        }
        if (tiny == Winner.SCALAR && medium == Winner.VECTOR && large == Winner.SCALAR) {
            // single cutoff cannot represent a trailing scalar region after a vector middle, prefer scalar
            return Integer.MAX_VALUE;
        }
        if (tiny == Winner.VECTOR && medium == Winner.SCALAR && large == Winner.VECTOR) {
            return 0;
        }
        return Integer.MAX_VALUE;
    }

    private static MethodHandle buildCutoffTest(MethodType type, int lenParamIndex, int cutoff) throws Throwable {
        MethodHandle test = LOOKUP.findStatic(
                AdaptiveDispatch.class,
                "belowCutoff",
                MethodType.methodType(boolean.class, int.class, int.class));
        test = MethodHandles.insertArguments(test, 0, cutoff);
        if (lenParamIndex > 0) {
            Class<?>[] leading = new Class<?>[lenParamIndex];
            for (int i = 0; i < lenParamIndex; i++) {
                leading[i] = type.parameterType(i);
            }
            test = MethodHandles.dropArguments(test, 0, leading);
        }
        for (int i = lenParamIndex + 1; i < type.parameterCount(); i++) {
            test = MethodHandles.dropArguments(test, i, type.parameterType(i));
        }
        return test.asType(type.changeReturnType(boolean.class));
    }

    private static boolean belowCutoff(int cutoff, int len) {
        return len < cutoff;
    }
}

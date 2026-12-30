package intrinsic.stable;

import intrinsic.Intrinsic;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class StableValueConcurrencyTest {
    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void concurrentStableValueInitialization() throws Exception {
        StableValue<String> v = new StableValue<>();
        AtomicInteger calls = new AtomicInteger();
        runConcurrently(16, () -> {
            String r = v.orElseSet(() -> { calls.incrementAndGet(); sleep(5); return "winner"; });
            assertEquals("winner", r);
        });
        assertEquals(1, calls.get());
        assertEquals("winner", v.get());
    }

    @Test
    void concurrentScalarInitialization() throws Exception {
        StableInt i = new StableInt();
        StableLong l = new StableLong();
        StableBoolean b = new StableBoolean();
        AtomicInteger ci = new AtomicInteger();
        AtomicInteger cl = new AtomicInteger();
        AtomicInteger cb = new AtomicInteger();
        runConcurrently(16, () -> {
            assertEquals(42, i.orElseSet(() -> { ci.incrementAndGet(); sleep(5); return 42; }));
            assertEquals(Long.MIN_VALUE, l.orElseSet(() -> { cl.incrementAndGet(); sleep(5); return Long.MIN_VALUE; }));
            assertFalse(b.orElseSet(() -> { cb.incrementAndGet(); sleep(5); return false; }));
        });
        assertEquals(1, ci.get());
        assertEquals(1, cl.get());
        assertEquals(1, cb.get());
        assertEquals(42, i.get());
        assertEquals(Long.MIN_VALUE, l.get());
        assertFalse(b.get());
    }

    @Test
    void concurrentArrayInitialization() throws Exception {
        StableIntArray ia = new StableIntArray(4);
        StableObjectArray<String> oa = new StableObjectArray<>(4);
        AtomicInteger ci = new AtomicInteger();
        AtomicInteger co = new AtomicInteger();
        runConcurrently(16, () -> {
            assertEquals(7, ia.orElseSet(2, () -> { ci.incrementAndGet(); sleep(5); return 7; }));
            assertEquals("ok", oa.orElseSet(1, () -> { co.incrementAndGet(); sleep(5); return "ok"; }));
        });
        assertEquals(1, ci.get());
        assertEquals(1, co.get());
        assertEquals(7, ia.get(2));
        assertEquals("ok", oa.get(1));
    }

    @Test
    void extremeSentinelValues() throws Throwable {
        StableInt si = new StableInt(); si.orElseSet(() -> 0); assertEquals(0, si.get());
        StableInt siMin = new StableInt(); siMin.orElseSet(() -> Integer.MIN_VALUE); assertEquals(Integer.MIN_VALUE, siMin.get());
        StableInt siMax = new StableInt(); siMax.orElseSet(() -> Integer.MAX_VALUE); assertEquals(Integer.MAX_VALUE, siMax.get());

        StableLong sl0 = new StableLong(); sl0.orElseSet(() -> 0L); assertEquals(0L, sl0.get());
        StableLong slMin = new StableLong(); slMin.orElseSet(() -> Long.MIN_VALUE); assertEquals(Long.MIN_VALUE, slMin.get());
        StableLong slMax = new StableLong(); slMax.orElseSet(() -> Long.MAX_VALUE); assertEquals(Long.MAX_VALUE, slMax.get());

        StableBoolean sbF = new StableBoolean(); sbF.orElseSet(() -> false); assertFalse(sbF.get());
        StableBoolean sbT = new StableBoolean(); sbT.orElseSet(() -> true); assertTrue(sbT.get());

        StableValue<Object> svNull = new StableValue<>(); svNull.orElseSet(() -> null); assertNull(svNull.get()); assertTrue(svNull.isSet());

        StableFloatArray fa = new StableFloatArray(7);
        float[] vals = new float[]{0.0f, -0.0f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 1.5f, -1.5f};
        for (int i = 0; i < vals.length; i++) fa.setOnce(i, vals[i]);
        assertEquals(Float.floatToRawIntBits(0.0f), Float.floatToRawIntBits(fa.get(0)));
        assertEquals(Float.floatToRawIntBits(-0.0f), Float.floatToRawIntBits(fa.get(1)));
        assertTrue(Float.isNaN(fa.get(2)));
        assertEquals(Float.POSITIVE_INFINITY, fa.get(3));
        assertEquals(Float.NEGATIVE_INFINITY, fa.get(4));

        StableIntArray ia = new StableIntArray(3);
        ia.setOnce(0, 0); ia.setOnce(1, Integer.MIN_VALUE); ia.setOnce(2, Integer.MAX_VALUE);
        assertEquals(0, ia.get(0)); assertEquals(Integer.MIN_VALUE, ia.get(1)); assertEquals(Integer.MAX_VALUE, ia.get(2));

        StableLongArray la = new StableLongArray(3);
        la.setOnce(0, 0L); la.setOnce(1, Long.MIN_VALUE); la.setOnce(2, Long.MAX_VALUE);
        assertEquals(0L, la.get(0)); assertEquals(Long.MIN_VALUE, la.get(1)); assertEquals(Long.MAX_VALUE, la.get(2));

        StableObjectArray<String> oa = new StableObjectArray<>(2);
        oa.setOnce(0, null); oa.setOnce(1, "x");
        assertNull(oa.get(0)); assertTrue(oa.isSet(0)); assertEquals("x", oa.get(1));
    }

    @Test
    void unsetAndBoundsErrors() {
        assertThrows(IllegalStateException.class, () -> new StableInt().get());
        assertThrows(IllegalStateException.class, () -> new StableLong().get());
        assertThrows(IllegalStateException.class, () -> new StableBoolean().get());
        assertThrows(IllegalStateException.class, () -> new StableValue<String>().get());

        StableIntArray a = new StableIntArray(2);
        assertThrows(IllegalStateException.class, () -> a.get(0));
        assertThrows(IndexOutOfBoundsException.class, () -> a.get(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> a.get(2));
        assertThrows(IndexOutOfBoundsException.class, () -> a.isSet(5));

        StableIntMatrix m = new StableIntMatrix(2, 3);
        assertThrows(IllegalStateException.class, () -> m.get(0, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> m.get(2, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> m.get(0, 3));

        StableIntMap.Builder<String> b = StableIntMap.<String>builder().put(1, "a").put(2, "b");
        assertThrows(IllegalArgumentException.class, () -> b.put(1, "x"));
        StableIntMap<String> map = b.freeze();
        assertEquals("a", map.get(1));
        assertNull(map.get(999));
        assertFalse(map.containsKey(999));
        assertTrue(map.containsKey(2));

        StableIntMap<Integer> dense = StableIntMap.<Integer>builder().put(0, 0).put(1, 1).put(2, 2).put(16, 16).put(-1, -1).freeze();
        assertEquals(0, dense.get(0));
        assertEquals(16, dense.get(16));
        assertEquals(-1, dense.get(-1));
        assertNull(dense.get(3));
    }

    @Test
    void getterHandleParity() throws Throwable {
        StableInt i = new StableInt(); i.orElseSet(() -> 9);
        assertEquals(i.get(), (int) i.getterHandle().invokeExact());
        assertEquals(i.get(), (int) i.asMethodHandle().invokeExact());

        StableLong l = new StableLong(); l.orElseSet(() -> 7L);
        assertEquals(l.get(), (long) l.getterHandle().invokeExact());

        StableBoolean b = new StableBoolean(); b.orElseSet(() -> true);
        assertEquals(b.get(), (boolean) b.getterHandle().invokeExact());

        StableValue<String> v = new StableValue<>(); v.orElseSet(() -> "hi");
        assertEquals(v.get(), (String) v.getterHandle().invoke());

        StableIntArray ia = new StableIntArray(2); ia.setOnce(1, 55);
        assertEquals(ia.get(1), (int) ia.getterHandle().invokeExact(1));

        StableLongArray la = new StableLongArray(2); la.setOnce(1, 55L);
        assertEquals(la.get(1), (long) la.getterHandle().invokeExact(1));

        StableFloatArray fa = new StableFloatArray(2); fa.setOnce(1, 3.5f);
        assertEquals(fa.get(1), (float) fa.getterHandle().invokeExact(1));

        StableObjectArray<String> oa = new StableObjectArray<>(2); oa.setOnce(1, "z");
        assertEquals(oa.get(1), oa.getterHandle().invoke(1));

        StableIntMatrix m = new StableIntMatrix(2, 2); m.setOnce(1, 0, 77);
        assertEquals(m.get(1, 0), (int) m.getterHandle().invokeExact(1, 0));
    }

    enum TestKey { A, B }

    @Test
    void duplicateSetOnceAndPutOnceThrow() {
        StableLongArray la = new StableLongArray(2);
        la.setOnce(0, 123L);
        assertThrows(IllegalStateException.class, () -> la.setOnce(0, 456L));

        StableFloatArray fa = new StableFloatArray(2);
        fa.setOnce(0, 1.5f);
        assertThrows(IllegalStateException.class, () -> fa.setOnce(0, 2.5f));

        StableEnumMap<TestKey, String> em = new StableEnumMap<>(TestKey.class);
        em.putOnce(TestKey.A, "first");
        assertThrows(IllegalStateException.class, () -> em.putOnce(TestKey.A, "second"));
    }

    @Test
    void concurrentSetOnceOnlyOneWins() throws Exception {
        StableIntArray ia = new StableIntArray(2);
        StableLongArray la = new StableLongArray(2);
        StableFloatArray fa = new StableFloatArray(2);
        StableObjectArray<String> oa = new StableObjectArray<>(2);
        StableIntMatrix im = new StableIntMatrix(2, 2);
        StableEnumMap<TestKey, String> em = new StableEnumMap<>(TestKey.class);

        AtomicInteger iaWins = new AtomicInteger();
        AtomicInteger laWins = new AtomicInteger();
        AtomicInteger faWins = new AtomicInteger();
        AtomicInteger oaWins = new AtomicInteger();
        AtomicInteger imWins = new AtomicInteger();
        AtomicInteger emWins = new AtomicInteger();

        runConcurrently(16, () -> {
            try { ia.setOnce(0, 1); iaWins.incrementAndGet(); } catch (IllegalStateException ignored) {}
            try { la.setOnce(0, 2L); laWins.incrementAndGet(); } catch (IllegalStateException ignored) {}
            try { fa.setOnce(0, 3.0f); faWins.incrementAndGet(); } catch (IllegalStateException ignored) {}
            try { oa.setOnce(0, "win"); oaWins.incrementAndGet(); } catch (IllegalStateException ignored) {}
            try { im.setOnce(0, 1, 4); imWins.incrementAndGet(); } catch (IllegalStateException ignored) {}
            try { em.putOnce(TestKey.B, "win"); emWins.incrementAndGet(); } catch (IllegalStateException ignored) {}
        });

        assertEquals(1, iaWins.get());
        assertEquals(1, laWins.get());
        assertEquals(1, faWins.get());
        assertEquals(1, oaWins.get());
        assertEquals(1, imWins.get());
        assertEquals(1, emWins.get());
    }

    @Test
    void concurrentSetOnceVsOrElseSet() throws Exception {
        for (int iter = 0; iter < 16; iter++) {
            StableIntArray ia = new StableIntArray(1);
            AtomicInteger setOnceWins = new AtomicInteger();
            AtomicInteger supplierCalls = new AtomicInteger();
            AtomicInteger threadIdx = new AtomicInteger();
            runConcurrently(12, () -> {
                if ((threadIdx.getAndIncrement() & 1) == 0) {
                    try { ia.setOnce(0, 10); setOnceWins.incrementAndGet(); } catch (IllegalStateException ignored) {}
                } else {
                    int v = ia.orElseSet(0, () -> { supplierCalls.incrementAndGet(); return 20; });
                    assertTrue(v == 10 || v == 20);
                }
            });
            assertEquals(1, setOnceWins.get() + supplierCalls.get());
            assertTrue(ia.get(0) == 10 || ia.get(0) == 20);
        }
    }

    @Test
    void scalarSetOnceAndNewTypesWork() throws Throwable {
        StableInt si = new StableInt();
        si.setOnce(7);
        assertEquals(7, si.get());
        assertThrows(IllegalStateException.class, () -> si.setOnce(8));

        StableLong sl = new StableLong();
        sl.setOnce(Long.MIN_VALUE);
        assertEquals(Long.MIN_VALUE, sl.get());
        assertThrows(IllegalStateException.class, () -> sl.setOnce(1L));

        StableBoolean sb = new StableBoolean();
        sb.setOnce(false);
        assertFalse(sb.get());
        assertThrows(IllegalStateException.class, () -> sb.setOnce(true));

        StableValue<String> sv = new StableValue<>();
        sv.setOnce(null);
        assertTrue(sv.isSet());
        assertNull(sv.get());
        assertThrows(IllegalStateException.class, () -> sv.setOnce("x"));

        StableFloat sf = new StableFloat();
        assertThrows(IllegalStateException.class, sf::get);
        sf.setOnce(-0.0f);
        assertEquals(Float.floatToRawIntBits(-0.0f), Float.floatToRawIntBits(sf.get()));
        assertEquals(Float.floatToRawIntBits(-0.0f), Float.floatToRawIntBits((float) sf.getterHandle().invokeExact()));
        assertThrows(IllegalStateException.class, () -> sf.setOnce(1.0f));
        StableFloat sf2 = new StableFloat();
        assertEquals(2.5f, sf2.orElseSet(() -> 2.5f));

        StableDouble sd = new StableDouble();
        assertThrows(IllegalStateException.class, sd::get);
        sd.setOnce(-0.0d);
        assertEquals(Double.doubleToRawLongBits(-0.0d), Double.doubleToRawLongBits(sd.get()));
        assertEquals(Double.doubleToRawLongBits(-0.0d), Double.doubleToRawLongBits((double) sd.getterHandle().invokeExact()));
        assertThrows(IllegalStateException.class, () -> sd.setOnce(1.0d));
        StableDouble sd2 = new StableDouble();
        assertEquals(Math.PI, sd2.orElseSet(() -> Math.PI));

        StableDoubleArray sda = new StableDoubleArray(4);
        assertThrows(IllegalStateException.class, () -> sda.get(0));
        sda.setOnce(0, 0.0d);
        sda.setOnce(1, -0.0d);
        sda.setOnce(2, Double.NaN);
        assertEquals(Double.doubleToRawLongBits(-0.0d), Double.doubleToRawLongBits(sda.get(1)));
        assertTrue(Double.isNaN(sda.get(2)));
        assertEquals(42.5d, sda.orElseSet(3, () -> 42.5d));
        assertThrows(IllegalStateException.class, () -> sda.setOnce(0, 1.0d));
        assertEquals(42.5d, (double) sda.getterHandle().invokeExact(3));

        StableLongMap.Builder<String> lb = StableLongMap.<String>builder()
                .put(0L, "zero")
                .put(Long.MIN_VALUE, "min")
                .put(Long.MAX_VALUE, "max")
                .put(42L, null);
        assertThrows(IllegalArgumentException.class, () -> lb.put(0L, "dup"));
        StableLongMap<String> lm = lb.freeze();
        assertEquals("zero", lm.get(0L));
        assertEquals("min", lm.get(Long.MIN_VALUE));
        assertEquals("max", lm.get(Long.MAX_VALUE));
        assertTrue(lm.containsKey(42L));
        assertNull(lm.get(42L));
        assertFalse(lm.containsKey(99L));
        assertNull(lm.get(99L));
        assertEquals("max", (String) lm.getterHandle().invoke(Long.MAX_VALUE));
    }

    private static void runConcurrently(int n, ThrowingRunnable task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(n);
            AtomicReference<Throwable> err = new AtomicReference<>();
            for (int i = 0; i < n; i++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        task.run();
                    } catch (Throwable t) {
                        err.compareAndSet(null, t);
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertTrue(done.await(10, TimeUnit.SECONDS));
            if (err.get() != null) fail(err.get());
        } finally {
            pool.shutdownNow();
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    @FunctionalInterface interface ThrowingRunnable { void run() throws Exception; }
}

package intrinsic.stable;

import intrinsic.Intrinsic;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class StableValueTest {
    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    @Test
    void stableValueSetsOnce() {
        StableValue<String> v = new StableValue<>();
        assertFalse(v.isSet());
        AtomicInteger calls = new AtomicInteger();
        assertEquals("hi", v.orElseSet(() -> { calls.incrementAndGet(); return "hi"; }));
        assertTrue(v.isSet());
        assertEquals("hi", v.get());
        assertEquals("hi", v.orElseSet(() -> { calls.incrementAndGet(); return "bye"; }));
        assertEquals(1, calls.get());
    }

    @Test
    void stableValueSupportsNull() {
        StableValue<String> v = new StableValue<>();
        assertNull(v.orElseSet(() -> null));
        assertTrue(v.isSet());
        assertNull(v.get());
    }

    @Test
    void stableScalarsWork() throws Throwable {
        StableInt i = new StableInt();
        assertFalse(i.isSet());
        assertEquals(0, i.orElseSet(() -> 0));
        assertTrue(i.isSet());
        assertEquals(0, i.get());
        assertEquals(0, (int) i.getterHandle().invokeExact());

        StableLong l = new StableLong();
        assertEquals(Long.MIN_VALUE, l.orElseSet(() -> Long.MIN_VALUE));
        assertEquals(Long.MIN_VALUE, l.get());
        assertEquals(Long.MIN_VALUE, (long) l.getterHandle().invokeExact());
        assertEquals(0L, new StableLong().orElseSet(() -> 0L));

        StableBoolean b = new StableBoolean();
        assertFalse(b.orElseSet(() -> false));
        assertTrue(b.isSet());
        assertFalse(b.get());
        assertEquals(false, (boolean) b.getterHandle().invokeExact());

        StableValue<String> sv = new StableValue<>();
        sv.orElseSet(() -> "x");
        assertEquals("x", sv.getterHandle().invoke());
    }

    @Test
    void stableValueAndIntPublishSafelyAcrossThreads() throws Exception {
        for (int trial = 0; trial < 200; trial++) {
            StableValue<int[]> sv = new StableValue<>();
            StableInt si = new StableInt();
            int expected = trial + 1;
            Thread writer = new Thread(() -> {
                int[] payload = new int[]{expected, expected * 2};
                sv.setOnce(payload);
                si.setOnce(expected);
            });
            writer.start();
            while (!sv.isSet()) {
                Thread.onSpinWait();
            }
            int[] read = sv.get();
            assertNotNull(read);
            assertEquals(expected, read[0]);
            assertEquals(expected * 2, read[1]);
            while (!si.isSet()) {
                Thread.onSpinWait();
            }
            assertEquals(expected, si.get());
            writer.join();
        }
    }
}

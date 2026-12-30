package intrinsic.stable;

import intrinsic.Intrinsic;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class StableCollectionsTest {
    @BeforeAll
    static void init() {
        Intrinsic.initialize();
    }

    enum E { A, B }

    @Test
    void intArrayWorks() throws Throwable {
        StableIntArray a = new StableIntArray(3);
        assertEquals(3, a.length());
        assertFalse(a.isSet(0));
        assertEquals(0, a.orElseSet(0, () -> 0));
        assertTrue(a.isSet(0));
        assertEquals(0, a.get(0));
        a.setOnce(1, 42);
        assertEquals(42, a.get(1));
        assertThrows(IllegalStateException.class, () -> a.setOnce(1, 43));
        assertEquals(0, (int) a.getterHandle().invokeExact(0));
    }

    @Test
    void longFloatObjectMatrixWork() throws Throwable {
        StableLongArray l = new StableLongArray(2);
        l.setOnce(0, 0L);
        l.setOnce(1, Long.MAX_VALUE);
        assertEquals(0L, l.get(0));
        assertEquals(Long.MAX_VALUE, l.get(1));
        assertEquals(Long.MAX_VALUE, (long) l.getterHandle().invokeExact(1));

        StableFloatArray f = new StableFloatArray(2);
        f.setOnce(0, 0.0f);
        f.setOnce(1, -1.5f);
        assertEquals(0.0f, f.get(0));
        assertEquals(-1.5f, f.get(1));

        StableObjectArray<String> o = new StableObjectArray<>(2);
        o.setOnce(0, null);
        o.setOnce(1, "x");
        assertNull(o.get(0));
        assertEquals("x", o.get(1));
        assertTrue(o.isSet(0));

        StableIntMatrix m = new StableIntMatrix(2, 3);
        m.setOnce(1, 2, 7);
        assertTrue(m.isSet(1, 2));
        assertEquals(7, m.get(1, 2));
        assertEquals(7, (int) m.getterHandle().invokeExact(1, 2));
    }

    @Test
    void mapsAndFlagsWork() {
        StableEnumMap<E, String> em = new StableEnumMap<>(E.class);
        assertNull(em.get(E.A));
        em.putOnce(E.A, null);
        assertTrue(em.isSet(E.A));
        assertNull(em.get(E.A));
        AtomicInteger calls = new AtomicInteger();
        assertEquals("b", em.orElseSet(E.B, () -> { calls.incrementAndGet(); return "b"; }));
        assertEquals("b", em.orElseSet(E.B, () -> { calls.incrementAndGet(); return "x"; }));
        assertEquals(1, calls.get());

        StableIntMap<String> im = StableIntMap.<String>builder().put(1, "one").put(0, "zero").put(-1, null).freeze();
        assertEquals("one", im.get(1));
        assertEquals("zero", im.get(0));
        assertTrue(im.containsKey(-1));
        assertNull(im.get(-1));
        assertNull(im.get(999));

        StableFlags flags = StableFlags.ofBooleans(true, false);
        assertTrue(flags.getBoolean(0));
        assertFalse(flags.getBoolean(1));
        ReloadableFlags rf = new ReloadableFlags(flags);
        rf.reload(StableFlags.ofBooleans(false, true));
        assertFalse(rf.get().getBoolean(0));
        assertTrue(rf.get().getBoolean(1));

        assertThrows(NullPointerException.class, () -> StableFlags.of((int[]) null));
        assertThrows(NullPointerException.class, () -> StableFlags.ofBooleans((boolean[]) null));
        assertThrows(IndexOutOfBoundsException.class, () -> new StableIntArray(2).setOnce(-1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> new StableLongArray(2).setOnce(2, 1L));
        assertThrows(IndexOutOfBoundsException.class, () -> new StableFloatArray(2).setOnce(-1, 1f));
        assertThrows(IndexOutOfBoundsException.class, () -> new StableDoubleArray(2).setOnce(2, 1d));
        assertThrows(IndexOutOfBoundsException.class, () -> new StableObjectArray<>(2).setOnce(2, "x"));
    }
}

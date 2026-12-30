package intrinsic.vm;

import intrinsic.Intrinsic;
import intrinsic.annotation.ForceInline;
import intrinsic.annotation.IntrinsicCandidate;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;

public class HotSpotMetaspaceTest {

    static class SampleUserKernel {
        @IntrinsicCandidate("_bitCount_i")
        static int fastPopCount(int x) {
            return -999;
        }

        static int callPopCount(int x) {
            return fastPopCount(x);
        }

        @ForceInline
        static int plainHelper(int x) {
            return x + 1;
        }
    }

    @Test
    void appliesAnnotationsAndResolvesMetaspacePointers() throws Throwable {
        assertTrue(HotSpotVmStructs.isAvailable(), () -> {
            Throwable err = HotSpotVmStructs.initializationError();
            return "HotSpotVmStructs unavailable: " + (err == null ? "unknown" : err.toString());
        });
        assertTrue(HotSpotMetaspace.isAvailable(), () -> {
            Throwable err = HotSpotMetaspace.initializationError();
            return "HotSpotMetaspace unavailable: " + (err == null ? "unknown" : err.toString());
        });

        long klass = HotSpotMetaspace.instanceKlassOf(SampleUserKernel.class);
        assertTrue(klass != 0L, "InstanceKlass* should be non-zero");

        Method fast = SampleUserKernel.class.getDeclaredMethod("fastPopCount", int.class);
        Method plain = SampleUserKernel.class.getDeclaredMethod("plainHelper", int.class);

        long fastPtr = HotSpotMetaspace.methodOf(fast);
        long plainPtr = HotSpotMetaspace.methodOf(plain);
        assertTrue(fastPtr != 0L, "fastPopCount Method* should be non-zero");
        assertTrue(plainPtr != 0L, "plainHelper Method* should be non-zero");
        assertNotEquals(fastPtr, plainPtr, "Method* pointers must be distinct");

        short expectedId = HotSpotMetaspace.resolveVmIntrinsicId("_bitCount_i")
                .orElseThrow(() -> new AssertionError("vmIntrinsics::_bitCount_i not found"));

        ClassLoader before = SampleUserKernel.class.getClassLoader();
        Intrinsic.optimize(SampleUserKernel.class);

        assertEquals(expectedId, HotSpotMetaspace.getIntrinsicId(fast),
                "fastPopCount intrinsic_id should be patched to vmIntrinsics::_bitCount_i");

        // Warm up so C2 can compile; then sample from_compiled_entry.
        long start = System.nanoTime();
        for (int i = 0; i < 200_000 || System.nanoTime() < start + 150_000_000L; i++) {
            SampleUserKernel.callPopCount(0b101101);
        }
        int result = SampleUserKernel.callPopCount(0b101101);
        System.out.println("DIAG: afterWarmup=" + result + " fromCompiledEntry=0x"
                + Long.toHexString(HotSpotMetaspace.getFromCompiledEntry(fast)));

        assertNotEquals(0L, HotSpotMetaspace.getFromCompiledEntry(fast),
                "Method::_from_compiled_entry should be resolved/non-zero");

        // setForceInline was applied by Intrinsic.optimize via @ForceInline on plainHelper;
        // verify it can be called directly without throwing and does not alter the classloader.
        HotSpotMetaspace.setForceInline(plain, true);
        System.out.println("DIAG: methodFlags " + HotSpotMetaspace.methodFlagsDebug());
        System.out.println("DIAG: setForceInline=ok");
        assertSame(before, SampleUserKernel.class.getClassLoader(),
                "setForceInline must not alter the classloader");
    }

    @Test
    void combineMethodFlagsOffsetRejectsMissingMethodFlags() {
        assertEquals(-1L, HotSpotMetaspace.combineMethodFlagsOffset(-1L, 0L));
        assertEquals(-1L, HotSpotMetaspace.combineMethodFlagsOffset(48L, -1L));
        assertEquals(52L, HotSpotMetaspace.combineMethodFlagsOffset(48L, 4L));
    }
}

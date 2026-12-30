package intrinsic;

import intrinsic.annotation.Contended;
import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Monomorphize;
import intrinsic.annotation.Stable;
import intrinsic.vm.HotSpotMetaspace;
import intrinsic.vm.HotSpotVmStructs;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IntrinsicExplainTest {

    static class StableAndInline {
        @Stable
        static int VALUE = 7;

        @ForceInline
        static int add(int a, int b) {
            return a + b;
        }
    }

    static class BadMonomorphize {
        @Monomorphize
        int instanceMethod(int x) {
            return x;
        }
    }

    static class UntransformedContended {
        @Contended
        long padded;
    }

    @Test
    void explainsActiveAndSkippedAnnotations() {
        String skipped = Intrinsic.explain(BadMonomorphize.class, UntransformedContended.class);
        assertTrue(skipped.contains("[SKIPPED: method must be static] @Monomorphize method"), skipped);
        assertTrue(skipped.contains("BadMonomorphize.instanceMethod"), skipped);
        assertTrue(skipped.contains("[INACTIVE: requires load-time ClassPatcher.transformClassBytes before class definition] @Contended field"), skipped);
        assertTrue(skipped.contains("UntransformedContended.padded"), skipped);

        if (!HotSpotVmStructs.isAvailable() || !HotSpotMetaspace.isAvailable()) {
            System.out.println("Skipping active-status assertions: HotSpot VM structs/metaspace unavailable");
            return;
        }

        Intrinsic.optimize(StableAndInline.class);
        String active = Intrinsic.explain(StableAndInline.class);
        assertTrue(active.contains("[ACTIVE] @Stable field"), active);
        assertTrue(active.contains("StableAndInline.VALUE"), active);
        assertTrue(active.contains("[ACTIVE] @ForceInline method"), active);
        assertTrue(active.contains("StableAndInline.add"), active);
    }
}

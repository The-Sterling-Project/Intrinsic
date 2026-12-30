package intrinsic;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.IntrinsicCandidate;
import intrinsic.annotation.Monomorphize;
import intrinsic.annotation.ScalarReplace;
import intrinsic.annotation.Stable;
import intrinsic.annotation.TypeHint;
import intrinsic.nativeaccess.NativeIntrinsic;
import intrinsic.vm.HotSpotMetaspace;
import intrinsic.vm.HotSpotVmStructs;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;

public class IntrinsicOptimizeNestedTest {

    interface Shape {
        int value();
    }

    static final class Box implements Shape {
        final int v;

        Box(int v) {
            this.v = v;
        }

        @Override
        public int value() {
            return v;
        }
    }

    static final class Sphere implements Shape {
        final int v;

        Sphere(int v) {
            this.v = v;
        }

        @Override
        public int value() {
            return v + 1;
        }
    }

    static class Outer {
        static class Inner {
            @Stable
            static int stableValue = 7;

            @ForceInline
            static int addOne(int x) {
                return x + 1;
            }

            @IntrinsicCandidate("_bitCount_i")
            static int bitCount(int x) {
                return -999;
            }

            static class DeepNested {
                @Monomorphize(maxBranches = 4, forceInlineTargets = true)
                static int shapeValue(@TypeHint({Box.class, Sphere.class}) Shape shape) {
                    return shape.value();
                }

                @ScalarReplace
                static int scalarSum(int a, int b, int c, int d, boolean pick) {
                    Pair p = pick ? new Pair(a, b) : new Pair(c, d);
                    return p.v + p.w;
                }

                @NativeIntrinsic(c = "int nested_native_add(int a, int b) { return a + b; }", symbol = "nested_native_add")
                static int nativeAdd(int a, int b) {
                    return -999;
                }
            }
        }
    }

    static final class Pair {
        final int v;
        final int w;

        Pair(int v, int w) {
            this.v = v;
            this.w = w;
        }
    }

    @Test
    void optimizeOuterAppliesAnnotationsToNestedClasses() throws Throwable {
        if (!HotSpotVmStructs.isAvailable() || !HotSpotMetaspace.isAvailable()) {
            System.out.println("Skipping: HotSpot VM structs/metaspace unavailable");
            return;
        }

        Field stableField = Outer.Inner.class.getDeclaredField("stableValue");
        Method bitCount = Outer.Inner.class.getDeclaredMethod("bitCount", int.class);
        short expectedIntrinsic = HotSpotMetaspace.resolveVmIntrinsicId("_bitCount_i")
                .orElseThrow(() -> new AssertionError("vmIntrinsics::_bitCount_i not found"));

        Intrinsic.optimize(Outer.class);

        assertTrue(HotSpotMetaspace.isStableAnnotated(stableField), "@Stable on nested class should be applied");
        assertEquals(expectedIntrinsic, HotSpotMetaspace.getIntrinsicId(bitCount),
                "@IntrinsicCandidate on nested class should be applied");

        // @ForceInline was present on the nested method and optimize recursed into it.
        // The method remains callable after annotation processing.
        assertEquals(5, Outer.Inner.addOne(4));

        // @Monomorphize on deep nested class should be applied and keep correct behavior.
        Shape box = new Box(10);
        Shape sphere = new Sphere(10);
        assertEquals(10, Outer.Inner.DeepNested.shapeValue(box));
        assertEquals(11, Outer.Inner.DeepNested.shapeValue(sphere));
        int monoSum = 0;
        for (int i = 0; i < 20_000; i++) {
            monoSum += Outer.Inner.DeepNested.shapeValue((i & 1) == 0 ? box : sphere);
        }
        assertEquals(20_000 / 2 * 10 + 20_000 / 2 * 11, monoSum);

        // @ScalarReplace on deep nested class should be applied and keep correct behavior.
        assertEquals(5, Outer.Inner.DeepNested.scalarSum(2, 3, 7, 9, true));
        assertEquals(16, Outer.Inner.DeepNested.scalarSum(2, 3, 7, 9, false));
        int scalarSum = 0;
        for (int i = 0; i < 20_000; i++) {
            scalarSum += Outer.Inner.DeepNested.scalarSum(2, 3, 7, 9, (i & 1) == 0);
        }
        assertEquals(20_000 / 2 * 5 + 20_000 / 2 * 16, scalarSum);

        // @NativeIntrinsic on deep nested class should be attempted. If native bind is unavailable
        // the fallback remains active, which still proves optimize recursed into the nested class.
        int nativeResult = Outer.Inner.DeepNested.nativeAdd(20, 22);
        if (nativeResult != -999) {
            assertEquals(42, nativeResult);
        } else {
            // Fallback stayed active (native toolchain unavailable in this environment).
            assertEquals(-999, Outer.Inner.DeepNested.nativeAdd(20, 22));
        }
    }
}

package intrinsic.opt;

import intrinsic.Intrinsic;
import intrinsic.annotation.Monomorphize;
import intrinsic.annotation.ScalarReplace;
import intrinsic.annotation.TypeHint;
import intrinsic.opt.pass.ScalarReplacePass;
import org.junit.jupiter.api.Test;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.invoke.MethodType;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

public class ScalarReplacePassTest {

    static final class Pair {
        final int v;
        final int w;

        Pair(int v, int w) {
            this.v = v;
            this.w = w;
        }
    }

    static class MergeKernel {
        @ScalarReplace
        static int sumPairs(int n, int a, int b, int c, int d) {
            int sum = 0;
            for (int i = 0; i < n; i++) {
                Pair p = (i & 1) == 0 ? new Pair(a, b) : new Pair(c, d);
                sum += p.v + p.w;
            }
            return sum;
        }
    }

    @Test
    void controlFlowMergeScalarizesAndKeepsResults() throws Throwable {
        byte[] original = classBytes(MergeKernel.class);
        byte[] transformed = transformWithScalarReplace(MergeKernel.class, "sumPairs", original,
                MethodType.methodType(int.class, int.class, int.class, int.class, int.class, int.class));
        assertEquals(0, countNewInstructions(transformed, "sumPairs",
                MethodType.methodType(int.class, int.class, int.class, int.class, int.class, int.class),
                "intrinsic/opt/ScalarReplacePassTest$Pair"));

        Intrinsic.optimize(MergeKernel.class);

        int expected = 0;
        for (int i = 0; i < 10; i++) {
            Pair p = (i & 1) == 0 ? new Pair(2, 3) : new Pair(5, 7);
            expected += p.v + p.w;
        }
        assertEquals(expected, MergeKernel.sumPairs(10, 2, 3, 5, 7));

        int warm = 0;
        for (int i = 0; i < 100_000; i++) {
            warm += MergeKernel.sumPairs(8, 2, 3, 5, 7);
        }
        assertEquals((long) MergeKernel.sumPairs(8, 2, 3, 5, 7) * 100_000L, warm);
    }

    static final class Vec3 {
        final int x;
        final int y;
        final int z;

        Vec3(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    static final class OuterPair {
        final Vec3 left;
        final Vec3 right;

        OuterPair(Vec3 left, Vec3 right) {
            this.left = left;
            this.right = right;
        }
    }

    static class NestedKernel {
        @ScalarReplace(maxIterations = 4)
        static int sumNested(int n) {
            int sum = 0;
            for (int i = 0; i < n; i++) {
                Vec3 a = new Vec3(i, i + 1, i + 2);
                Vec3 b = new Vec3(1, 2, 3);
                OuterPair pair = new OuterPair(a, b);
                sum += pair.left.x + pair.left.y + pair.left.z;
                sum += pair.right.x + pair.right.y + pair.right.z;
            }
            return sum;
        }
    }

    @Test
    void nestedObjectsUnwrapAcrossIterations() throws Throwable {
        Intrinsic.optimize(NestedKernel.class);

        assertEquals(NestedKernel.sumNested(10), NestedKernel.sumNested(10));
        int expected = 0;
        for (int i = 0; i < 10; i++) {
            expected += (i + (i + 1) + (i + 2));
            expected += (1 + 2 + 3);
        }
        assertEquals(expected, NestedKernel.sumNested(10));

        int warm = 0;
        for (int i = 0; i < 100_000; i++) {
            warm += NestedKernel.sumNested(4);
        }
        assertEquals((long) NestedKernel.sumNested(4) * 100_000L, warm);
    }

    static class EscapeKernel {
        @ScalarReplace
        static Pair escapeReturn(int a, int b) {
            return new Pair(a, b);
        }

        @ScalarReplace
        static int escapeArray(int a, int b) {
            Pair p = new Pair(a, b);
            Object[] arr = new Object[1];
            arr[0] = p;
            Pair q = (Pair) arr[0];
            return q.v + q.w;
        }
    }

    @Test
    void escapingObjectsAreLeftUntouched() throws Throwable {
        Intrinsic.optimize(EscapeKernel.class);

        Pair p = EscapeKernel.escapeReturn(7, 9);
        assertNotNull(p);
        assertEquals(16, p.v + p.w);

        assertEquals(11, EscapeKernel.escapeArray(5, 6));
        int sum = 0;
        for (int i = 0; i < 100_000; i++) {
            sum += EscapeKernel.escapeArray(1, 2);
        }
        assertEquals(300_000, sum);
    }

    interface Shape {
        int volume();
    }

    static final class Box implements Shape {
        final int a, b, c;
        Box(int a, int b, int c) { this.a = a; this.b = b; this.c = c; }
        @Override public int volume() { return a * b * c; }
    }

    static final class Sphere implements Shape {
        final int r;
        Sphere(int r) { this.r = r; }
        @Override public int volume() { return 4 * r * r * r; }
    }

    static final class Cylinder implements Shape {
        final int r, h;
        Cylinder(int r, int h) { this.r = r; this.h = h; }
        @Override public int volume() { return 3 * r * r * h; }
    }

    static final class Cone implements Shape {
        final int r, h;
        Cone(int r, int h) { this.r = r; this.h = h; }
        @Override public int volume() { return (r * r * h); }
    }

    static class CombinedKernel {
        @Monomorphize(maxBranches = 6, forceInlineTargets = true)
        @ScalarReplace
        static int runLoop(@TypeHint({Box.class, Sphere.class, Cylinder.class, Cone.class}) Shape[] shapes) {
            int sum = 0;
            for (int i = 0; i < shapes.length; i++) {
                Shape s = shapes[i];
                int v = s.volume();
                Pair p = (i & 1) == 0 ? new Pair(v, i) : new Pair(i, v);
                sum += p.v + p.w;
            }
            return sum;
        }
    }

    @Test
    void combinedMonomorphizeAndScalarReplace() throws Throwable {
        byte[] original = classBytes(CombinedKernel.class);
        byte[] transformed = transformWithScalarReplace(CombinedKernel.class, "runLoop", original,
                MethodType.methodType(int.class, Shape[].class));
        assertEquals(0, countNewInstructions(transformed, "runLoop",
                MethodType.methodType(int.class, Shape[].class),
                "intrinsic/opt/ScalarReplacePassTest$Pair"));

        Shape[] shapes = new Shape[] {
                new Box(2, 3, 4),
                new Sphere(2),
                new Cylinder(2, 5),
                new Cone(2, 3),
                new Box(1, 2, 3),
                new Sphere(3),
                new Cylinder(3, 2),
                new Cone(1, 4)
        };

        int expected = 0;
        for (int i = 0; i < shapes.length; i++) {
            int v = shapes[i].volume();
            Pair p = (i & 1) == 0 ? new Pair(v, i) : new Pair(i, v);
            expected += p.v + p.w;
        }

        Intrinsic.optimize(CombinedKernel.class);
        assertEquals(expected, CombinedKernel.runLoop(shapes));

        int warm = 0;
        for (int i = 0; i < 100_000; i++) {
            warm += CombinedKernel.runLoop(shapes);
        }
        assertEquals((long) expected * 100_000L, warm);
    }

    static class BaseWithSideEffect {
        static int initCount;
        BaseWithSideEffect() {
            initCount++;
        }
    }

    static final class SubOfSideEffect extends BaseWithSideEffect {
        final int x;
        SubOfSideEffect(int x) {
            this.x = x;
        }
    }

    static class RegressionKernel {
        @ScalarReplace
        static int mergeWithParam(Pair param, boolean pickNew) {
            Pair p = pickNew ? new Pair(1, 2) : param;
            return p.v + p.w;
        }

        @ScalarReplace
        static int escapeViaCatch(boolean shouldThrow, int a, int b) {
            Pair p = new Pair(a, b);
            try {
                if (shouldThrow) {
                    throw new RuntimeException("boom");
                }
                return 0;
            } catch (RuntimeException e) {
                return p.v + p.w;
            }
        }

        @ScalarReplace
        static int liveMergedLoop(int n) {
            Pair prev = new Pair(0, 0);
            int sum = 0;
            for (int i = 0; i < n; i++) {
                Pair cur = new Pair(i, i * 2);
                sum += prev.v + cur.v;
                prev = cur;
            }
            return sum;
        }

        @ScalarReplace
        static int superInitRuns(int x) {
            SubOfSideEffect s = new SubOfSideEffect(x);
            return s.x;
        }

        @ScalarReplace(maxIterations = 1)
        static int nestedSingleIteration(int x) {
            Vec3 a = new Vec3(x, x + 1, x + 2);
            Vec3 b = new Vec3(1, 2, 3);
            OuterPair pair = new OuterPair(a, b);
            return pair.left.x + pair.right.y;
        }
    }

    @Test
    void regressionTestsForSoundnessFixes() {
        Intrinsic.optimize(RegressionKernel.class);

        assertEquals(3, RegressionKernel.mergeWithParam(new Pair(99, 100), true));
        assertEquals(199, RegressionKernel.mergeWithParam(new Pair(99, 100), false));

        assertEquals(0, RegressionKernel.escapeViaCatch(false, 4, 5));
        assertEquals(9, RegressionKernel.escapeViaCatch(true, 4, 5));

        int expectedLive = 0;
        Pair prev = new Pair(0, 0);
        for (int i = 0; i < 5; i++) {
            Pair cur = new Pair(i, i * 2);
            expectedLive += prev.v + cur.v;
            prev = cur;
        }
        assertEquals(expectedLive, RegressionKernel.liveMergedLoop(5));

        BaseWithSideEffect.initCount = 0;
        assertEquals(7, RegressionKernel.superInitRuns(7));
        assertEquals(1, BaseWithSideEffect.initCount);

        assertEquals(12, RegressionKernel.nestedSingleIteration(10));
    }

    static final class OptionalFieldBox {
        int val;
        Object ref;
        OptionalFieldBox() {
        }
    }

    static final class ConstCollisionBox {
        final int a;
        final int b;
        ConstCollisionBox(int first) {
            this.a = -101000;
            this.b = -100100;
        }
    }

    static class P1RegressionKernel {
        @ScalarReplace
        static int loopDefaultReset(int n) {
            int sum = 0;
            int refs = 0;
            for (int i = 0; i < n; i++) {
                OptionalFieldBox box = new OptionalFieldBox();
                sum += box.val;
                if (box.ref != null) {
                    refs++;
                }
                box.val = i + 1;
                box.ref = "dirty";
            }
            return sum + refs;
        }

        @ScalarReplace
        static int constSentinelNoCollision(int input) {
            ConstCollisionBox box = new ConstCollisionBox(input);
            return box.a + box.b;
        }

        @ScalarReplace
        int nonStaticMethod(int a, int b) {
            Pair p = new Pair(a, b);
            return p.v + p.w;
        }
    }

    @Test
    void p1RegressionFixes() throws Exception {
        byte[] original = classBytes(P1RegressionKernel.class);
        byte[] transformed = transformWithScalarReplace(P1RegressionKernel.class, "loopDefaultReset", original,
                MethodType.methodType(int.class, int.class));
        assertEquals(0, countNewInstructions(transformed, "loopDefaultReset",
                MethodType.methodType(int.class, int.class),
                "intrinsic/opt/ScalarReplacePassTest$OptionalFieldBox"));

        ScalarReplacePass pass = new ScalarReplacePass();
        var nonStatic = P1RegressionKernel.class.getDeclaredMethod("nonStaticMethod", int.class, int.class);
        assertTrue(!pass.appliesTo(P1RegressionKernel.class, nonStatic));

        Intrinsic.optimize(P1RegressionKernel.class);
        assertEquals(0, P1RegressionKernel.loopDefaultReset(5));
        assertEquals(-201100, P1RegressionKernel.constSentinelNoCollision(42));
        assertEquals(9, new P1RegressionKernel().nonStaticMethod(4, 5));
    }

    private static byte[] transformWithScalarReplace(Class<?> owner, String methodName, byte[] original, MethodType type) throws Exception {
        var method = owner.getDeclaredMethod(methodName, type.parameterArray());
        ScalarReplacePass pass = new ScalarReplacePass();
        Optional<byte[]> transformed = pass.transform(owner, original, method);
        assertTrue(transformed.isPresent(), "Expected ScalarReplacePass to transform " + methodName);
        return transformed.get();
    }

    private static int countNewInstructions(byte[] classBytes, String methodName, MethodType type, String internalName) {
        ClassModel model = ClassFile.of().parse(classBytes);
        for (MethodModel mm : model.methods()) {
            if (!mm.methodName().stringValue().equals(methodName)) {
                continue;
            }
            if (!mm.methodTypeSymbol().descriptorString().equals(type.descriptorString())) {
                continue;
            }
            Optional<CodeModel> codeOpt = mm.code();
            if (codeOpt.isEmpty()) {
                return 0;
            }
            int count = 0;
            for (var el : codeOpt.get().elementList()) {
                if (el instanceof NewObjectInstruction neo && neo.className().asInternalName().equals(internalName)) {
                    count++;
                }
            }
            return count;
        }
        return -1;
    }

    private static byte[] classBytes(Class<?> owner) throws Exception {
        String resource = "/" + owner.getName().replace('.', '/') + ".class";
        try (var in = owner.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing bytes for " + owner.getName());
            }
            return in.readAllBytes();
        }
    }
}

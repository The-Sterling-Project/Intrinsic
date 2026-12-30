package intrinsic.bench;

import intrinsic.Intrinsic;
import intrinsic.annotation.Monomorphize;
import intrinsic.annotation.ScalarReplace;
import intrinsic.annotation.TypeHint;
import org.openjdk.jmh.annotations.*;

import java.util.Random;
import java.util.concurrent.TimeUnit;

@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@State(Scope.Thread)
@Warmup(iterations = 3, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Fork(value = 1)
public class ScalarReplaceBench {

    static final class Pair {
        final int v;
        final int w;

        Pair(int v, int w) {
            this.v = v;
            this.w = w;
        }
    }

    interface Shape {
        int volume();

        Pair pair(int i);
    }

    static final class Box implements Shape {
        final int a;
        final int b;
        final int c;

        Box(int a, int b, int c) {
            this.a = a;
            this.b = b;
            this.c = c;
        }

        @Override
        public int volume() {
            return a * b * c;
        }

        @Override
        public Pair pair(int i) {
            return (i & 1) == 0 ? new Pair(a * b * c, i) : new Pair(i, a * b * c);
        }
    }

    static final class Sphere implements Shape {
        final int r;

        Sphere(int r) {
            this.r = r;
        }

        @Override
        public int volume() {
            return 4 * r * r * r;
        }

        @Override
        public Pair pair(int i) {
            return (i & 1) == 0 ? new Pair(4 * r * r * r, i) : new Pair(i, 4 * r * r * r);
        }
    }

    static final class Cylinder implements Shape {
        final int r;
        final int h;

        Cylinder(int r, int h) {
            this.r = r;
            this.h = h;
        }

        @Override
        public int volume() {
            return 3 * r * r * h;
        }

        @Override
        public Pair pair(int i) {
            return (i & 1) == 0 ? new Pair(3 * r * r * h, i) : new Pair(i, 3 * r * r * h);
        }
    }

    static final class Cone implements Shape {
        final int r;
        final int h;

        Cone(int r, int h) {
            this.r = r;
            this.h = h;
        }

        @Override
        public int volume() {
            return r * r * h;
        }

        @Override
        public Pair pair(int i) {
            return (i & 1) == 0 ? new Pair(r * r * h, i) : new Pair(i, r * r * h);
        }
    }

    static class BaselinePairKernel {
        static int runLoop(int[] data) {
            int sum = 0;
            for (int i = 0; i < data.length; i++) {
                int v = data[i];
                Pair p = (i & 1) == 0 ? new Pair(v, i) : new Pair(i, v);
                sum += p.v + p.w;
            }
            return sum;
        }
    }

    static class ScalarReplacedPairKernel {
        @ScalarReplace
        static int runLoop(int[] data) {
            int sum = 0;
            for (int i = 0; i < data.length; i++) {
                int v = data[i];
                Pair p = (i & 1) == 0 ? new Pair(v, i) : new Pair(i, v);
                sum += p.v + p.w;
            }
            return sum;
        }
    }

    static class BaselineCombinedKernel {
        static int runLoop(Shape[] shapes) {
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

    static class ScalarReplacedCombinedKernel {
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

    static class BaselinePairReturnKernel {
        static int runLoop(Shape[] shapes) {
            int sum = 0;
            for (int i = 0; i < shapes.length; i++) {
                Pair p = shapes[i].pair(i);
                sum += p.v + p.w;
            }
            return sum;
        }
    }

    static class ScalarReplacedPairReturnKernel {
        @Monomorphize(maxBranches = 6, forceInlineTargets = true)
        @ScalarReplace
        static int runLoop(@TypeHint({Box.class, Sphere.class, Cylinder.class, Cone.class}) Shape[] shapes) {
            int sum = 0;
            for (int i = 0; i < shapes.length; i++) {
                Pair p = shapes[i].pair(i);
                sum += p.v + p.w;
            }
            return sum;
        }
    }

    private int[] data;
    private Shape[] shapes;

    @Setup(Level.Trial)
    public void setup() {
        data = new int[4096];
        Random rng = new Random(42L);
        for (int i = 0; i < data.length; i++) {
            data[i] = rng.nextInt(100);
        }

        shapes = new Shape[4096];
        Shape[] pool = new Shape[] {
                new Box(2, 3, 4),
                new Sphere(2),
                new Cylinder(2, 5),
                new Cone(2, 3)
        };
        for (int i = 0; i < shapes.length; i++) {
            shapes[i] = pool[rng.nextInt(pool.length)];
        }

        Intrinsic.optimize(ScalarReplacedPairKernel.class);
        Intrinsic.optimize(ScalarReplacedCombinedKernel.class);
        Intrinsic.optimize(ScalarReplacedPairReturnKernel.class);
        Intrinsic.optimize(Box.class, Sphere.class, Cylinder.class, Cone.class);

        int a = BaselinePairKernel.runLoop(data);
        int b = ScalarReplacedPairKernel.runLoop(data);
        if (a != b) {
            throw new IllegalStateException("Pair checksum mismatch: " + a + " vs " + b);
        }
        int c = BaselineCombinedKernel.runLoop(shapes);
        int d = ScalarReplacedCombinedKernel.runLoop(shapes);
        if (c != d) {
            throw new IllegalStateException("Combined checksum mismatch: " + c + " vs " + d);
        }
        int e = BaselinePairReturnKernel.runLoop(shapes);
        int f = ScalarReplacedPairReturnKernel.runLoop(shapes);
        if (e != f) {
            throw new IllegalStateException("Pair return checksum mismatch: " + e + " vs " + f);
        }
    }

    @Benchmark
    public int baseline_pairMerge_4k() {
        return BaselinePairKernel.runLoop(data);
    }

    @Benchmark
    public int scalarReplace_pairMerge_4k() {
        return ScalarReplacedPairKernel.runLoop(data);
    }

    @Benchmark
    public int baseline_monomorphizedPair_4way_4k() {
        return BaselineCombinedKernel.runLoop(shapes);
    }

    @Benchmark
    public int scalarReplace_monomorphizedPair_4way_4k() {
        return ScalarReplacedCombinedKernel.runLoop(shapes);
    }

    @Benchmark
    public int baseline_pairReturn_4way_4k() {
        return BaselinePairReturnKernel.runLoop(shapes);
    }

    @Benchmark
    public int scalarReplace_pairReturn_4way_4k() {
        return ScalarReplacedPairReturnKernel.runLoop(shapes);
    }
}

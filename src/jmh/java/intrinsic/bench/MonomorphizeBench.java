package intrinsic.bench;

import intrinsic.Intrinsic;
import intrinsic.annotation.Monomorphize;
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
public class MonomorphizeBench {

    interface Shape {
        int eval(int x);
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
        public int eval(int x) {
            return (x * a + b) ^ c;
        }
    }

    static final class Sphere implements Shape {
        final int r;
        final int k;

        Sphere(int r, int k) {
            this.r = r;
            this.k = k;
        }

        @Override
        public int eval(int x) {
            return (x * r - k) ^ (r + 17);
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
        public int eval(int x) {
            return (x * h + r) ^ (h * 31);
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
        public int eval(int x) {
            return (x * (r + h)) ^ 0x5A5A;
        }
    }

    static class MegamorphicKernel {
        static int runLoop(Shape[] shapes) {
            int sum = 0;
            for (int i = 0; i < shapes.length; i++) {
                sum += shapes[i].eval(i);
            }
            return sum;
        }
    }

    static class MonomorphizedKernel {
        @Monomorphize(maxBranches = 6, forceInlineTargets = true)
        static int runLoop(@TypeHint({Box.class, Sphere.class, Cylinder.class, Cone.class}) Shape[] shapes) {
            int sum = 0;
            for (int i = 0; i < shapes.length; i++) {
                sum += shapes[i].eval(i);
            }
            return sum;
        }
    }

    private Shape[] shapes;

    @Setup(Level.Trial)
    public void setup() {
        shapes = new Shape[4096];
        Shape[] pool = new Shape[] {
                new Box(3, 5, 7),
                new Sphere(11, 13),
                new Cylinder(17, 19),
                new Cone(23, 29)
        };
        Random rng = new Random(42L);
        for (int i = 0; i < shapes.length; i++) {
            shapes[i] = pool[rng.nextInt(4)];
        }

        Intrinsic.optimize(MonomorphizedKernel.class);

        int mega = MegamorphicKernel.runLoop(shapes);
        int mono = MonomorphizedKernel.runLoop(shapes);
        if (mega != mono) {
            throw new IllegalStateException("Checksum mismatch: " + mega + " vs " + mono);
        }
    }

    @Benchmark
    public int megamorphic_4way() {
        return MegamorphicKernel.runLoop(shapes);
    }

    @Benchmark
    public int monomorphized_4way() {
        return MonomorphizedKernel.runLoop(shapes);
    }
}

package intrinsic.bench;

import intrinsic.Intrinsic;
import intrinsic.annotation.ForceInline;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Fork(value = 1, jvmArgsAppend = {
		"--enable-native-access=ALL-UNNAMED",
		"--add-modules=jdk.incubator.vector",
		"--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED",
		"--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED",
		"-XX:FreqInlineSize=325",
		"-XX:MaxInlineSize=35",
		"-XX:MaxInlineLevel=15"
})
@State(Scope.Thread)
public class ForceInlineBench {
	@Param({"4096"})
	public int size;

	private float[] a;
	private float[] b;

	static final class UnoptimizedKernel {
		record Pair(float a, float b) {}

		static Pair compute(float x, float y) {
			return step(x, y);
		}

		// Large method (>> MaxInlineSize=35 and > FreqInlineSize=325): allocation
		// can only be scalar-replaced when this method is inlined into the benchmark loop.
		static Pair step(float x, float y) {
			float a = x * 1.0001f + y * 0.125f;
			float b = y * 0.9999f - x * 0.125f;
			a = a * 1.0003f + b * 0.0625f;
			b = b * 0.9997f - a * 0.03125f;
			a = a * 1.0007f + b * 0.015625f;
			b = b * 0.9993f - a * 0.0078125f;
			a = a * 1.0011f + b * 0.00390625f;
			b = b * 0.9989f - a * 0.001953125f;
			a = a * 1.0017f + b * 0.0009765625f;
			b = b * 0.9983f - a * 0.00048828125f;
			a = a * 1.0023f + b * 0.11f;
			b = b * 0.9977f - a * 0.09f;
			a = a * 1.0029f + b * 0.07f;
			b = b * 0.9971f - a * 0.05f;
			a = a * 1.0031f + b * 0.03f;
			b = b * 0.9969f - a * 0.02f;
			a = a * 1.0037f + b * 0.01f;
			b = b * 0.9963f - a * 0.005f;
			a = a * 1.0041f + b * 0.0025f;
			b = b * 0.9959f - a * 0.00125f;
			a = a + (x - y) * 0.0001f;
			b = b - (x + y) * 0.0001f;
			a = a * 1.0009f + b * 0.013f;
			b = b * 0.9991f - a * 0.017f;
			a = a * 1.0013f + b * 0.019f;
			b = b * 0.9987f - a * 0.021f;
			a = a * 1.0019f + b * 0.023f;
			b = b * 0.9981f - a * 0.027f;
			a = a * 1.0021f + b * 0.029f;
			b = b * 0.9979f - a * 0.031f;
			a = a * 1.0027f + b * 0.033f;
			b = b * 0.9973f - a * 0.037f;
			a = a * 1.0033f + b * 0.041f;
			b = b * 0.9967f - a * 0.043f;
			a = a * 1.0039f + b * 0.047f;
			b = b * 0.9961f - a * 0.049f;
			a = a * 1.0043f + b * 0.051f;
			b = b * 0.9957f - a * 0.053f;
			a = a * 1.0049f + b * 0.057f;
			b = b * 0.9951f - a * 0.059f;
			a = a * 1.0051f + b * 0.061f;
			b = b * 0.9949f - a * 0.067f;
			a = a + (x * 0.0003f - y * 0.0002f);
			b = b - (x * 0.0002f + y * 0.0003f);
			return new Pair(a, b);
		}
	}

	static final class OptimizedKernel {
		record Pair(float a, float b) {}

		static Pair compute(float x, float y) {
			return step(x, y);
		}

		@ForceInline
		static Pair step(float x, float y) {
			float a = x * 1.0001f + y * 0.125f;
			float b = y * 0.9999f - x * 0.125f;
			a = a * 1.0003f + b * 0.0625f;
			b = b * 0.9997f - a * 0.03125f;
			a = a * 1.0007f + b * 0.015625f;
			b = b * 0.9993f - a * 0.0078125f;
			a = a * 1.0011f + b * 0.00390625f;
			b = b * 0.9989f - a * 0.001953125f;
			a = a * 1.0017f + b * 0.0009765625f;
			b = b * 0.9983f - a * 0.00048828125f;
			a = a * 1.0023f + b * 0.11f;
			b = b * 0.9977f - a * 0.09f;
			a = a * 1.0029f + b * 0.07f;
			b = b * 0.9971f - a * 0.05f;
			a = a * 1.0031f + b * 0.03f;
			b = b * 0.9969f - a * 0.02f;
			a = a * 1.0037f + b * 0.01f;
			b = b * 0.9963f - a * 0.005f;
			a = a * 1.0041f + b * 0.0025f;
			b = b * 0.9959f - a * 0.00125f;
			a = a + (x - y) * 0.0001f;
			b = b - (x + y) * 0.0001f;
			a = a * 1.0009f + b * 0.013f;
			b = b * 0.9991f - a * 0.017f;
			a = a * 1.0013f + b * 0.019f;
			b = b * 0.9987f - a * 0.021f;
			a = a * 1.0019f + b * 0.023f;
			b = b * 0.9981f - a * 0.027f;
			a = a * 1.0021f + b * 0.029f;
			b = b * 0.9979f - a * 0.031f;
			a = a * 1.0027f + b * 0.033f;
			b = b * 0.9973f - a * 0.037f;
			a = a * 1.0033f + b * 0.041f;
			b = b * 0.9967f - a * 0.043f;
			a = a * 1.0039f + b * 0.047f;
			b = b * 0.9961f - a * 0.049f;
			a = a * 1.0043f + b * 0.051f;
			b = b * 0.9957f - a * 0.053f;
			a = a * 1.0049f + b * 0.057f;
			b = b * 0.9951f - a * 0.059f;
			a = a * 1.0051f + b * 0.061f;
			b = b * 0.9949f - a * 0.067f;
			a = a + (x * 0.0003f - y * 0.0002f);
			b = b - (x * 0.0002f + y * 0.0003f);
			return new Pair(a, b);
		}
	}

	@Setup(Level.Trial)
	public void setup() {
		Intrinsic.optimize(OptimizedKernel.class);
		a = new float[size];
		b = new float[size];
		for (int i = 0; i < size; i++) {
			a[i] = (i % 1024) * 0.001f;
			b[i] = ((i + 7) % 1024) * 0.002f;
		}
		// Verify both paths produce identical results.
		float s0 = 0f;
		float s1 = 0f;
		for (int i = 0; i < size; i++) {
			UnoptimizedKernel.Pair p0 = UnoptimizedKernel.compute(a[i], b[i]);
			OptimizedKernel.Pair p1 = OptimizedKernel.compute(a[i], b[i]);
			s0 += p0.a() + p0.b();
			s1 += p1.a() + p1.b();
		}
		if (Float.floatToRawIntBits(s0) != Float.floatToRawIntBits(s1)) {
			throw new IllegalStateException("Result mismatch: " + s0 + " vs " + s1);
		}
		System.out.println("[ForceInlineBench] identical result bits=0x" + Integer.toHexString(Float.floatToRawIntBits(s0)));
	}

	@Benchmark
	public float baseline_noInline(Blackhole bh) {
		float sum = 0f;
		float[] aa = a;
		float[] bb = b;
		int n = size;
		for (int i = 0; i < n; i++) {
			UnoptimizedKernel.Pair p = UnoptimizedKernel.compute(aa[i], bb[i]);
			sum += p.a() + p.b();
		}
		bh.consume(sum);
		return sum;
	}

	@Benchmark
	public float intrinsicOptimize_forceInline(Blackhole bh) {
		float sum = 0f;
		float[] aa = a;
		float[] bb = b;
		int n = size;
		for (int i = 0; i < n; i++) {
			OptimizedKernel.Pair p = OptimizedKernel.compute(aa[i], bb[i]);
			sum += p.a() + p.b();
		}
		bh.consume(sum);
		return sum;
	}
}

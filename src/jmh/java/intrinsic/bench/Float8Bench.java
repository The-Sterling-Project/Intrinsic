package intrinsic.bench;

import intrinsic.vector.IntrinsicFloat8;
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
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 2, jvmArgsAppend = {
		"--enable-native-access=ALL-UNNAMED",
		"--add-modules=jdk.incubator.vector",
		"--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED",
		"--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED"
})
@State(Scope.Thread)
public class Float8Bench {
	@Param({"256", "4096", "65536"})
	public int size;

	private long srcA;
	private long srcB;
	private long srcC;
	private long dst;
	private float[] a;
	private float[] b;
	private float[] out;

	@Setup(Level.Trial)
	public void setup() {
		intrinsic.Intrinsic.initialize();
		System.out.println("[Float8Bench] vectorAvailable=" + IntrinsicFloat8.isVectorSupportAvailable()
				+ " initError=" + IntrinsicFloat8.initializationError());
		int bytes = size * Float.BYTES;
		srcA = intrinsic.internal.misc.Unsafe.allocateMemory(bytes);
		srcB = intrinsic.internal.misc.Unsafe.allocateMemory(bytes);
		srcC = intrinsic.internal.misc.Unsafe.allocateMemory(bytes);
		dst = intrinsic.internal.misc.Unsafe.allocateMemory(bytes);
		a = new float[size];
		b = new float[size];
		out = new float[size];
		for (int i = 0; i < size; i++) {
			float va = (i % 1024) * 0.001f;
			float vb = ((i + 7) % 1024) * 0.002f;
			float vc = ((i + 13) % 1024) * 0.003f;
			intrinsic.internal.misc.Unsafe.putFloat(srcA + (long) i * Float.BYTES, va);
			intrinsic.internal.misc.Unsafe.putFloat(srcB + (long) i * Float.BYTES, vb);
			intrinsic.internal.misc.Unsafe.putFloat(srcC + (long) i * Float.BYTES, vc);
			a[i] = va;
			b[i] = vb;
		}
	}

	@TearDown(Level.Trial)
	public void tearDown() {
		free(srcA);
		free(srcB);
		free(srcC);
		free(dst);
		srcA = srcB = srcC = dst = 0L;
	}

	private static void free(long addr) {
		if (addr != 0L) intrinsic.internal.misc.Unsafe.freeMemory(addr);
	}

	@Benchmark
	public void intrinsicFloat8_addLoop(Blackhole bh) {
		IntrinsicFloat8.addLoop(srcA, srcB, dst, size);
		bh.consume(intrinsic.internal.misc.Unsafe.getFloat(dst));
	}

	@Benchmark
	public void scalarOffHeap_addLoop(Blackhole bh) {
		for (int i = 0; i < size; i++) {
			long off = (long) i * Float.BYTES;
			float v = intrinsic.internal.misc.Unsafe.getFloat(srcA + off) + intrinsic.internal.misc.Unsafe.getFloat(srcB + off);
			intrinsic.internal.misc.Unsafe.putFloat(dst + off, v);
		}
		bh.consume(intrinsic.internal.misc.Unsafe.getFloat(dst));
	}

	@Benchmark
	public void javaArray_addLoop(Blackhole bh) {
		for (int i = 0; i < size; i++) {
			out[i] = a[i] + b[i];
		}
		bh.consume(out[0]);
	}

	@Benchmark
	public void intrinsicFloat8_fmaLoop(Blackhole bh) {
		IntrinsicFloat8.fmaLoop(srcA, srcB, srcC, dst, size);
		bh.consume(intrinsic.internal.misc.Unsafe.getFloat(dst));
	}

	@Benchmark
	public void scalarOffHeap_fmaLoop(Blackhole bh) {
		for (int i = 0; i < size; i++) {
			long off = (long) i * Float.BYTES;
			float v = Math.fma(intrinsic.internal.misc.Unsafe.getFloat(srcA + off),
					intrinsic.internal.misc.Unsafe.getFloat(srcB + off),
					intrinsic.internal.misc.Unsafe.getFloat(srcC + off));
			intrinsic.internal.misc.Unsafe.putFloat(dst + off, v);
		}
		bh.consume(intrinsic.internal.misc.Unsafe.getFloat(dst));
	}

	@Benchmark
	public float intrinsicFloat8_sum() {
		return IntrinsicFloat8.sum(srcA, size);
	}

	@Benchmark
	public float scalarOffHeap_sum() {
		float sum = 0.0f;
		for (int i = 0; i < size; i++) {
			sum += intrinsic.internal.misc.Unsafe.getFloat(srcA + (long) i * Float.BYTES);
		}
		return sum;
	}

	@Benchmark
	public float javaArray_sum() {
		float sum = 0.0f;
		for (int i = 0; i < size; i++) {
			sum += a[i];
		}
		return sum;
	}
}

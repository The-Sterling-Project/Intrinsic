package intrinsic.bench;

import intrinsic.nativeaccess.NativeIntrinsic;
import intrinsic.nativeaccess.NativeIntrinsicBinder;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 3)
@State(Scope.Thread)
public class NativeBinderCondyBench {

	public interface Ops {
		@NativeIntrinsic(library = "nonexistent_lib_for_bench", symbol = "missing_fn", fallback = "fallbackAdd")
		int addFallback(int a, int b);

		@NativeIntrinsic(symbol = "abs")
		int nativeAbs(int x);

		static int fallbackAdd(int a, int b) {
			return a + b;
		}
	}

	public static final class BoundOps {
		@NativeIntrinsic(library = "nonexistent_lib_for_bench", symbol = "missing_fn", fallback = "fallbackAdd")
		public static int addFallback(int a, int b) {
			return -1;
		}

		@NativeIntrinsic(symbol = "abs")
		public static int nativeAbs(int x) {
			return -1;
		}

		public static int fallbackAdd(int a, int b) {
			return a + b;
		}
	}

	private static final Ops OPS = NativeIntrinsicBinder.create(Ops.class);
	private static final MethodHandle BOUND_FALLBACK = NativeIntrinsicBinder.bind(
			BoundOps.class, "addFallback", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
	private static final MethodHandle BOUND_ABS = NativeIntrinsicBinder.bind(
			BoundOps.class, "nativeAbs", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));

	private int a = 17;
	private int b = 25;
	private int neg = -42;

	@Benchmark
	public int plainJava_staticMethod() {
		return Ops.fallbackAdd(a, b);
	}

	@Benchmark
	public int nativeBinder_bind_fallback() throws Throwable {
		return (int) BOUND_FALLBACK.invokeExact(a, b);
	}

	@Benchmark
	public int nativeBinder_create_condy_fallback() {
		return OPS.addFallback(a, b);
	}

	@Benchmark
	public int nativeBinder_bind_abs() throws Throwable {
		return (int) BOUND_ABS.invokeExact(neg);
	}

	@Benchmark
	public int nativeBinder_create_condy_abs() {
		return OPS.nativeAbs(neg);
	}
}

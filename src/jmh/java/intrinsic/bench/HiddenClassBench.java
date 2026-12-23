package intrinsic.bench;

import intrinsic.Intrinsic;
import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 2, jvmArgsAppend = {
		"--enable-native-access=ALL-UNNAMED",
		"--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED",
		"--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED"
})
@State(Scope.Thread)
public class HiddenClassBench {
	public static final class StableTemplate {
		@Stable
		static int VALUE;

		@ForceInline
		static int get() {
			return VALUE;
		}

		@ForceInline
		static int add(int a, int b) {
			return a + b;
		}

		static void init(int v) {
			VALUE = v;
		}
	}

	static final class Plain {
		static int add(int a, int b) {
			return a + b;
		}
	}

	private static final MethodHandle HIDDEN_ADD;
	private static final MethodHandle HIDDEN_GET;
	private static final MethodHandle PLAIN_ADD_MH;
	private static final MethodHandle MUTABLE_MH;
	private static final int PLAIN_STABLE = 42;
	private static volatile int VOLATILE_VALUE = 42;

	static {
		Intrinsic.initialize();
		try {
			MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(StableTemplate.class);
			if (lookup == null) {
				throw new IllegalStateException("defineInJavaBase failed", Intrinsic.lastDefineError());
			}
			Class<?> hidden = lookup.lookupClass();
			lookup.findStatic(hidden, "init", MethodType.methodType(void.class, int.class)).invokeExact(42);
			HIDDEN_ADD = Intrinsic.bindStatic(StableTemplate.class, "add", MethodType.methodType(int.class, int.class, int.class));
			HIDDEN_GET = lookup.findStatic(hidden, "get", MethodType.methodType(int.class));
			PLAIN_ADD_MH = MethodHandles.lookup().findStatic(Plain.class, "add", MethodType.methodType(int.class, int.class, int.class));
			MUTABLE_MH = PLAIN_ADD_MH; // same target, but not final field (kept as static non-final read below)
		} catch (Throwable t) {
			throw new ExceptionInInitializerError(t);
		}
	}

	private static MethodHandle mutableMh = MUTABLE_MH;
	private int x = 1;
	private int y = 2;

	@Setup(Level.Trial)
	public void setup() {
		if (HIDDEN_ADD == null || HIDDEN_GET == null) {
			throw new IllegalStateException("Hidden class handles not initialized");
		}
	}

	@Benchmark
	public int plainJava_add() {
		return Plain.add(x, y);
	}

	@Benchmark
	public int hiddenClass_bindStatic_invokeExact() throws Throwable {
		return (int) HIDDEN_ADD.invokeExact(x, y);
	}

	@Benchmark
	public int plainMethodHandle_invokeExact() throws Throwable {
		return (int) PLAIN_ADD_MH.invokeExact(x, y);
	}

	@Benchmark
	public int mutableMethodHandle_invokeExact() throws Throwable {
		return (int) mutableMh.invokeExact(x, y);
	}

	@Benchmark
	public int hiddenStable_get() throws Throwable {
		return (int) HIDDEN_GET.invokeExact();
	}

	@Benchmark
	public int plainStaticFinal_get() {
		return PLAIN_STABLE;
	}

	@Benchmark
	public int volatile_get() {
		return VOLATILE_VALUE;
	}
}

package intrinsic.bench;

import intrinsic.nativeaccess.NativeIntrinsic;
import intrinsic.nativeaccess.NativeIntrinsicBinder;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.ValueLayout;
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
		"--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED"
})
@State(Scope.Thread)
public class NativeBindBench {
	static class MissingSymbol {
		@NativeIntrinsic(symbol = "definitely_missing_symbol_intrinsic_xyz_bench", fallback = "fallback")
		static int op(int a, int b) {
			return -1;
		}

		static int fallback(int a, int b) {
			return a + b;
		}
	}

	private static final MethodHandle BOUND_MACHINE_CODE;
	private static final MethodHandle BOUND_FALLBACK;
	private static final MethodHandle PLAIN_JAVA;

	static {
		intrinsic.Intrinsic.initialize();
		try {
			byte[] code = machineAddCode();
			FunctionDescriptor desc = FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT);
			BOUND_MACHINE_CODE = NativeIntrinsicBinder.bindMachineCode(code, desc, false, false);
			BOUND_FALLBACK = NativeIntrinsicBinder.bind(MissingSymbol.class, "op",
					MethodType.methodType(int.class, int.class, int.class),
					desc);
			PLAIN_JAVA = MethodHandles.lookup().findStatic(MissingSymbol.class, "fallback",
					MethodType.methodType(int.class, int.class, int.class));
		} catch (Throwable t) {
			throw new ExceptionInInitializerError(t);
		}
	}

	private int a = 20;
	private int b = 22;

	@Setup(Level.Trial)
	public void setup() throws Throwable {
		if ((int) BOUND_MACHINE_CODE.invokeExact(1, 2) != 3) throw new IllegalStateException("bad machine-code bind");
		if ((int) BOUND_FALLBACK.invokeExact(1, 2) != 3) throw new IllegalStateException("bad fallback bind");
		if ((int) PLAIN_JAVA.invokeExact(1, 2) != 3) throw new IllegalStateException("bad plain java");
	}

	@Benchmark
	public int plainJava_staticMethod() throws Throwable {
		return (int) PLAIN_JAVA.invokeExact(a, b);
	}

	@Benchmark
	public int nativeBinder_bindMachineCode() throws Throwable {
		return (int) BOUND_MACHINE_CODE.invokeExact(a, b);
	}

	@Benchmark
	public int nativeBinder_missingSymbolFallback() throws Throwable {
		return (int) BOUND_FALLBACK.invokeExact(a, b);
	}

	private static byte[] machineAddCode() {
		String os = System.getProperty("os.name", "").toLowerCase();
		String arch = System.getProperty("os.arch", "").toLowerCase();
		boolean windows = os.contains("win");
		boolean arm64 = arch.contains("aarch64") || arch.contains("arm64");
		if (arm64) {
			return new byte[] { 0x00, 0x00, 0x01, 0x0b, (byte) 0xc0, 0x03, 0x5f, (byte) 0xd6 }; // add w0,w0,w1; ret
		}
		if (windows) {
			return new byte[] { (byte) 0x8d, 0x04, 0x11, (byte) 0xc3 }; // lea eax,[rcx+rdx]; ret
		}
		return new byte[] { (byte) 0x8d, 0x04, 0x37, (byte) 0xc3 }; // lea eax,[rdi+rsi]; ret (SysV)
	}
}

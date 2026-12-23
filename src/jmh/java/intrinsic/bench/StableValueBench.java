package intrinsic.bench;

import intrinsic.stable.StableInt;
import intrinsic.stable.StableIntArray;
import intrinsic.stable.StableIntMap;
import intrinsic.stable.StableValue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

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
public class StableValueBench {
	private static final StableInt STATIC_STABLE_INT;
	private static final StableValue<String> STATIC_STABLE_VALUE;

	static {
		intrinsic.Intrinsic.initialize();
		STATIC_STABLE_INT = new StableInt();
		STATIC_STABLE_VALUE = new StableValue<>();
		STATIC_STABLE_INT.orElseSet(() -> 42);
		STATIC_STABLE_VALUE.orElseSet(() -> "value");
	}

	private StableInt stableInt;
	private StableValue<String> stableValue;
	private StableIntArray stableArray;
	private StableIntMap<String> stableMap;
	private AtomicInteger atomicInt;
	private AtomicReference<String> atomicRef;
	private volatile int volatileInt;
	private final int plainInt = 42;
	private final String plainString = "value";

	private int index;
	private int key;

	@Setup(Level.Trial)
	public void setup() {
		stableInt = new StableInt();
		stableInt.orElseSet(() -> 42);
		stableValue = new StableValue<>();
		stableValue.orElseSet(() -> "value");
		stableArray = new StableIntArray(256);
		for (int i = 0; i < stableArray.length(); i++) {
			final int v = i;
			stableArray.orElseSet(i, () -> v);
		}
		StableIntMap.Builder<String> b = StableIntMap.builder();
		for (int i = 0; i < 256; i++) {
			b.put(i, "v" + i);
		}
		stableMap = b.freeze();
		atomicInt = new AtomicInteger(42);
		atomicRef = new AtomicReference<>("value");
		volatileInt = 42;
	}

	@Setup(Level.Iteration)
	public void advance() {
		index = (index + 1) & 255;
		key = (key + 7) & 255;
	}

	@Benchmark
	public int stableInt_get() {
		return stableInt.get();
	}

	@Benchmark
	public int stableInt_staticFinal_get() {
		return STATIC_STABLE_INT.get();
	}

	@Benchmark
	public int stableInt_staticFinal_getAcquire() {
		return STATIC_STABLE_INT.getAcquire();
	}

	@Benchmark
	public int atomicInt_get() {
		return atomicInt.get();
	}

	@Benchmark
	public int volatileInt_get() {
		return volatileInt;
	}

	@Benchmark
	public int plainInt_get() {
		return plainInt;
	}

	@Benchmark
	public String stableValue_get() {
		return stableValue.get();
	}

	@Benchmark
	public String stableValue_staticFinal_get() {
		return STATIC_STABLE_VALUE.get();
	}

	@Benchmark
	public String stableValue_staticFinal_getAcquire() {
		return STATIC_STABLE_VALUE.getAcquire();
	}

	@Benchmark
	public String atomicRef_get() {
		return atomicRef.get();
	}

	@Benchmark
	public String plainString_get() {
		return plainString;
	}

	@Benchmark
	public int stableIntArray_get() {
		return stableArray.get(index);
	}

	@Benchmark
	public String stableIntMap_getHit() {
		return stableMap.get(key);
	}

	@Benchmark
	public boolean stableIntMap_containsMiss() {
		return stableMap.containsKey(key + 10_000);
	}
}

package intrinsic.bench;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.TimeUnit;
import jdk.internal.misc.Unsafe;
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
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 2, jvmArgsAppend = {
		"--enable-native-access=ALL-UNNAMED",
		"--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED",
		"--add-modules=jdk.incubator.vector"
})
@State(Scope.Thread)
public class UnsafeBench {
	private static final Unsafe JDK_UNSAFE = Unsafe.getUnsafe();
	private static final int LONGS = 1024;
	private static final int BYTES = LONGS * Long.BYTES;

	private long addr;
	private ByteBuffer directBuffer;
	private MemorySegment segment;
	private Arena arena;

	@Setup(Level.Trial)
	public void setup() {
		intrinsic.Intrinsic.initialize();
		addr = intrinsic.internal.misc.Unsafe.allocateMemory(BYTES);
		intrinsic.internal.misc.Unsafe.setMemory(addr, BYTES, (byte) 0);
		directBuffer = ByteBuffer.allocateDirect(BYTES).order(ByteOrder.nativeOrder());
		arena = Arena.ofConfined();
		segment = arena.allocate(BYTES, 8);
		for (int i = 0; i < LONGS; i++) {
			long v = i * 0x9E3779B97F4A7C15L;
			intrinsic.internal.misc.Unsafe.putLong(addr + (long) i * Long.BYTES, v);
			directBuffer.putLong(i * Long.BYTES, v);
			segment.set(ValueLayout.JAVA_LONG, (long) i * Long.BYTES, v);
		}
	}

	@TearDown(Level.Trial)
	public void tearDown() {
		if (arena != null) {
			arena.close();
		}
		if (addr != 0L) {
			intrinsic.internal.misc.Unsafe.freeMemory(addr);
			addr = 0L;
		}
	}

	@Benchmark
	public void intrinsicUnsafe_putLong(Blackhole bh) {
		long a = addr;
		for (int i = 0; i < LONGS; i++) {
			long off = (long) i * Long.BYTES;
			intrinsic.internal.misc.Unsafe.putLong(a + off, i);
		}
		bh.consume(intrinsic.internal.misc.Unsafe.getLong(a + 8L));
	}

	@Benchmark
	public void jdkInternalUnsafe_putLong(Blackhole bh) {
		long a = addr;
		for (int i = 0; i < LONGS; i++) {
			long off = (long) i * Long.BYTES;
			JDK_UNSAFE.putLong(null, a + off, i);
		}
		bh.consume(JDK_UNSAFE.getLong(null, a + 8L));
	}

	@Benchmark
	public long intrinsicUnsafe_getLongSum() {
		long sum = 0L;
		long a = addr;
		for (int i = 0; i < LONGS; i++) {
			sum += intrinsic.internal.misc.Unsafe.getLong(a + (long) i * Long.BYTES);
		}
		return sum;
	}

	@Benchmark
	public long jdkInternalUnsafe_getLongSum() {
		long sum = 0L;
		long a = addr;
		for (int i = 0; i < LONGS; i++) {
			sum += JDK_UNSAFE.getLong(null, a + (long) i * Long.BYTES);
		}
		return sum;
	}

	@Benchmark
	public long directByteBuffer_getLongSum() {
		long sum = 0L;
		ByteBuffer b = directBuffer;
		for (int i = 0; i < LONGS; i++) {
			sum += b.getLong(i * Long.BYTES);
		}
		return sum;
	}

	@Benchmark
	public long memorySegment_getLongSum() {
		long sum = 0L;
		MemorySegment s = segment;
		for (int i = 0; i < LONGS; i++) {
			sum += s.get(ValueLayout.JAVA_LONG, (long) i * Long.BYTES);
		}
		return sum;
	}
}

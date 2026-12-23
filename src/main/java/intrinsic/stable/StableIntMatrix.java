package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.IntSupplier;
import jdk.internal.misc.Unsafe;

public final class StableIntMatrix {
    private static final Unsafe U = Unsafe.getUnsafe();
    private static final MethodHandle GET;

    static {
        try {
            GET = MethodHandles.lookup().findVirtual(StableIntMatrix.class, "get", MethodType.methodType(int.class, int.class, int.class));
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    @Stable
    private final long[] encoded;
    private final int rows;
    private final int cols;

    public StableIntMatrix(int rows, int cols) {
        if (rows < 0 || cols < 0) throw new IllegalArgumentException("negative size");
        this.rows = rows;
        this.cols = cols;
        this.encoded = new long[Math.multiplyExact(rows, cols)];
    }

    @ForceInline
    public int rows() {
        return rows;
    }

    @ForceInline
    public int cols() {
        return cols;
    }

    @ForceInline
    private int index(int row, int col) {
        if (row < 0 || row >= rows || col < 0 || col >= cols) {
            throw new IndexOutOfBoundsException("row=" + row + " col=" + col);
        }
        return row * cols + col;
    }

    @ForceInline
    public int get(int row, int col) {
        int i = index(row, col);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) i * Unsafe.ARRAY_LONG_INDEX_SCALE);
        long e = U.getLongAcquire(encoded, offset);
        if (e == 0L) throw new IllegalStateException("StableIntMatrix element not initialized: " + row + "," + col);
        return (int) e;
    }

    @ForceInline
    public boolean isSet(int row, int col) {
        int i = index(row, col);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) i * Unsafe.ARRAY_LONG_INDEX_SCALE);
        return U.getLongAcquire(encoded, offset) != 0L;
    }

    @ForceInline
    public void setOnce(int row, int col, int value) {
        int i = index(row, col);
        if (encoded[i] != 0L) throw new IllegalStateException("StableIntMatrix element already set: " + row + "," + col);
        setOnceSlow(i, row, col, value);
    }

    private synchronized void setOnceSlow(int i, int row, int col, int value) {
        if (encoded[i] != 0L) throw new IllegalStateException("StableIntMatrix element already set: " + row + "," + col);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) i * Unsafe.ARRAY_LONG_INDEX_SCALE);
        U.putLongRelease(encoded, offset, (value & 0xFFFF_FFFFL) | (1L << 32));
    }

    @ForceInline
    public int orElseSet(int row, int col, IntSupplier supplier) {
        if (supplier == null) throw new IllegalArgumentException("supplier is null");
        int i = index(row, col);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) i * Unsafe.ARRAY_LONG_INDEX_SCALE);
        long e = U.getLongAcquire(encoded, offset);
        if (e != 0L) {
            return (int) e;
        }
        return computeSlow(i, supplier);
    }

    private synchronized int computeSlow(int i, IntSupplier supplier) {
        long e = encoded[i];
        if (e != 0L) return (int) e;
        int v = supplier.getAsInt();
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) i * Unsafe.ARRAY_LONG_INDEX_SCALE);
        U.putLongRelease(encoded, offset, (v & 0xFFFF_FFFFL) | (1L << 32));
        return v;
    }

    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    public MethodHandle getterHandle() {
        return GET.bindTo(this);
    }
}

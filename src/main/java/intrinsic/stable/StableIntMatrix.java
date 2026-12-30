package intrinsic.stable;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.IntSupplier;
import jdk.internal.misc.Unsafe;

/**
 * A fixed size int matrix where each cell can be published once.
 */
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

    /**
     * Creates an unset stable int matrix.
     *
     * @param rows the row count
     * @param cols the column count
     * @throws IllegalArgumentException if a dimension is negative
     * @throws ArithmeticException if the total size overflows an int
     */
    public StableIntMatrix(int rows, int cols) {
        if (rows < 0 || cols < 0) throw new IllegalArgumentException("negative size");
        this.rows = rows;
        this.cols = cols;
        this.encoded = new long[Math.multiplyExact(rows, cols)];
    }

    /**
     * Returns the row count.
     *
     * @return the row count
     */
    @ForceInline
    public int rows() {
        return rows;
    }

    /**
     * Returns the column count.
     *
     * @return the column count
     */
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

    /**
     * Returns the published value at the given row and column.
     *
     * @param row the row index
     * @param col the column index
     * @return the published int value
     * @throws IndexOutOfBoundsException if the coordinates are out of range
     * @throws IllegalStateException if the cell has not been published
     */
    @ForceInline
    public int get(int row, int col) {
        int i = index(row, col);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) i * Unsafe.ARRAY_LONG_INDEX_SCALE);
        long e = U.getLongAcquire(encoded, offset);
        if (e == 0L) throw new IllegalStateException("StableIntMatrix element not initialized: " + row + "," + col);
        return (int) e;
    }

    /**
     * Returns whether the cell has been published.
     *
     * @param row the row index
     * @param col the column index
     * @return {@code true} if the cell has been published
     * @throws IndexOutOfBoundsException if the coordinates are out of range
     */
    @ForceInline
    public boolean isSet(int row, int col) {
        int i = index(row, col);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) i * Unsafe.ARRAY_LONG_INDEX_SCALE);
        return U.getLongAcquire(encoded, offset) != 0L;
    }

    /**
     * Publishes a value once for the given cell.
     *
     * @param row the row index
     * @param col the column index
     * @param value the value to publish
     * @throws IndexOutOfBoundsException if the coordinates are out of range
     * @throws IllegalStateException if the cell has already been published
     */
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

    /**
     * Returns the published value for the cell, computing and publishing one if needed.
     *
     * @param row the row index
     * @param col the column index
     * @param supplier supplier used when the cell has not been published yet
     * @return the published value
     * @throws IllegalArgumentException if {@code supplier} is {@code null}
     * @throws IndexOutOfBoundsException if the coordinates are out of range
     * @throws IllegalStateException if publication conflicts during supplier computation
     */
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
        if (encoded[i] != 0L) {
            throw new IllegalStateException("StableIntMatrix element already set during supplier computation");
        }
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) i * Unsafe.ARRAY_LONG_INDEX_SCALE);
        U.putLongRelease(encoded, offset, (v & 0xFFFF_FFFFL) | (1L << 32));
        return v;
    }

    /**
     * Returns a method handle to {@link #get(int, int)} bound to this instance.
     *
     * @return a bound getter method handle
     */
    public MethodHandle asMethodHandle() {
        return getterHandle();
    }

    /**
     * Returns a method handle to {@link #get(int, int)} bound to this instance.
     *
     * @return a bound getter method handle
     */
    public MethodHandle getterHandle() {
        return GET.bindTo(this);
    }
}

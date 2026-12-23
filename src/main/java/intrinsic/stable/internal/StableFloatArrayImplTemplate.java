package intrinsic.stable.internal;

import intrinsic.annotation.ForceInline;
import intrinsic.annotation.Stable;
import java.util.function.Supplier;
import jdk.internal.misc.Unsafe;

public final class StableFloatArrayImplTemplate {
    private static final Unsafe U = Unsafe.getUnsafe();

    @Stable
    private final long[] encoded;

    public StableFloatArrayImplTemplate(int length) {
        if (length < 0) throw new IllegalArgumentException("length < 0");
        this.encoded = new long[length];
    }

    @ForceInline
    public int length() { return encoded.length; }

    @ForceInline
    public float get(int index) {
        long e = encoded[index];
        if (e == 0L) throw new IllegalStateException("StableFloatArray element not initialized: " + index);
        U.loadFence();
        return Float.intBitsToFloat((int) e);
    }

    @ForceInline
    public boolean isSet(int index) {
        boolean set = encoded[index] != 0L;
        if (set) {
            U.loadFence();
        }
        return set;
    }

    @ForceInline
    public void setOnce(int index, float value) {
        if (encoded[index] != 0L) throw new IllegalStateException("StableFloatArray element already set: " + index);
        setOnceSlow(index, value);
    }

    private synchronized void setOnceSlow(int index, float value) {
        if (encoded[index] != 0L) throw new IllegalStateException("StableFloatArray element already set: " + index);
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        U.putLongRelease(encoded, offset, (Float.floatToRawIntBits(value) & 0xFFFF_FFFFL) | (1L << 32));
    }

    @ForceInline
    public float orElseSet(int index, Object supplier) {
        long e = encoded[index];
        if (e != 0L) {
            U.loadFence();
            return Float.intBitsToFloat((int) e);
        }
        return computeSlow(index, supplier);
    }

    @SuppressWarnings("unchecked")
    private synchronized float computeSlow(int index, Object supplier) {
        long e = encoded[index];
        if (e != 0L) return Float.intBitsToFloat((int) e);
        float v = ((Supplier<Float>) supplier).get();
        long offset = Unsafe.ARRAY_LONG_BASE_OFFSET + ((long) index * Unsafe.ARRAY_LONG_INDEX_SCALE);
        U.putLongRelease(encoded, offset, (Float.floatToRawIntBits(v) & 0xFFFF_FFFFL) | (1L << 32));
        return v;
    }
}

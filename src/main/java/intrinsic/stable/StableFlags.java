package intrinsic.stable;

/**
 * A compact immutable set of stable int or boolean flags.
 */
public final class StableFlags {
    private final StableIntArray values;

    private StableFlags(StableIntArray values) {
        this.values = values;
    }

    /**
     * Returns a flag value as a boolean.
     */
    public boolean getBoolean(int index) { return values.get(index) != 0; }
    /**
     * Returns a flag value as an int.
     */
    public int getInt(int index) { return values.get(index); }
    /**
     * Returns the number of flags.
     */
    public int size() { return values.length(); }

    /**
     * Creates a flag set from integer values.
     */
    public static StableFlags of(int... ints) {
        java.util.Objects.requireNonNull(ints, "ints");
        StableIntArray arr = new StableIntArray(ints.length);
        for (int i = 0; i < ints.length; i++) arr.setOnce(i, ints[i]);
        return new StableFlags(arr);
    }

    /**
     * Creates a flag set from boolean values.
     */
    public static StableFlags ofBooleans(boolean... bools) {
        java.util.Objects.requireNonNull(bools, "bools");
        int[] ints = new int[bools.length];
        for (int i = 0; i < bools.length; i++) ints[i] = bools[i] ? 1 : 0;
        return of(ints);
    }
}

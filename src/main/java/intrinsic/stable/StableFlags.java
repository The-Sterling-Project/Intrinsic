package intrinsic.stable;

public final class StableFlags {
    private final StableIntArray values;

    public StableFlags(int size) {
        this.values = new StableIntArray(size);
        for (int i = 0; i < size; i++) this.values.setOnce(i, 0);
    }

    private StableFlags(StableIntArray values) {
        this.values = values;
    }

    public boolean getBoolean(int index) { return values.get(index) != 0; }
    public int getInt(int index) { return values.get(index); }
    public int size() { return values.length(); }

    public static StableFlags of(int... ints) {
        StableIntArray arr = new StableIntArray(ints.length);
        for (int i = 0; i < ints.length; i++) arr.setOnce(i, ints[i]);
        return new StableFlags(arr);
    }

    public static StableFlags ofBooleans(boolean... bools) {
        int[] ints = new int[bools.length];
        for (int i = 0; i < bools.length; i++) ints[i] = bools[i] ? 1 : 0;
        return of(ints);
    }
}

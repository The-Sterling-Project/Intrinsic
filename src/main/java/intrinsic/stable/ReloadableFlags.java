package intrinsic.stable;

public final class ReloadableFlags {
    private volatile StableFlags current;

    public ReloadableFlags(StableFlags initial) {
        if (initial == null) throw new IllegalArgumentException("initial is null");
        this.current = initial;
    }

    public StableFlags get() { return current; }

    public void reload(StableFlags next) {
        if (next == null) throw new IllegalArgumentException("next is null");
        this.current = next;
    }
}

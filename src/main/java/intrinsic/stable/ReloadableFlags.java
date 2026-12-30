package intrinsic.stable;

/**
 * A mutable holder for a {@link StableFlags} snapshot that can be swapped atomically.
 */
public final class ReloadableFlags {
    private volatile StableFlags current;

    /**
     * Creates a new instance.
     */
    public ReloadableFlags(StableFlags initial) {
        if (initial == null) throw new IllegalArgumentException("initial is null");
        this.current = initial;
    }

    /**
     * Returns the current {@link StableFlags} snapshot.
     */
    public StableFlags get() { return current; }

    /**
     * Replaces the current flag snapshot.
     */
    public void reload(StableFlags next) {
        if (next == null) throw new IllegalArgumentException("next is null");
        this.current = next;
    }
}

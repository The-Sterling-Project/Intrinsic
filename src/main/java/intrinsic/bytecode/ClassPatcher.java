package intrinsic.bytecode;

import java.util.Optional;

/**
 * Applies class-level bytecode transforms used by Intrinsic.
 */
public final class ClassPatcher {
    private ClassPatcher() {
    }

    /**
     * Transforms class bytes to apply supported layout annotations such as {@code @Contended}.
     *
     * @param classBytes original class file bytes
     * @return transformed bytes when a change was applied
     */
    public static Optional<byte[]> transformClassBytes(byte[] classBytes) {
        return ContendedPass.transform(classBytes);
    }
}

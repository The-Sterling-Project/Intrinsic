package intrinsic.opt;

import java.lang.reflect.Method;
import java.util.Optional;

/**
 * A bytecode rewrite pass that can transform a single method.
 */
public interface BytecodePass {
    /**
     * Returns whether this pass wants to look at the given method.
     */
    boolean appliesTo(Class<?> owner, Method method);

    /**
     * Produces rewritten class bytes for the owning class when this pass changes the target method.
     */
    Optional<byte[]> transform(Class<?> owner, byte[] classBytes, Method method);
}

package intrinsic;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import jdk.internal.vm.annotation.ForceInline;
import jdk.internal.vm.annotation.Stable;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class IntrinsicDefineInJavaBaseTest {
    static final class Template {
        @Stable
        static int value = 41;

        @ForceInline
        static int addOne(int value) {
            return value + 1;
        }
    }

    static final class LambdaTemplate {
        @ForceInline
        static int run(int value) {
            java.util.function.IntUnaryOperator op = x -> x + 2;
            return op.applyAsInt(value);
        }
    }

    @Test
    void defineInJavaBaseDefinesAndInvokesTemplate() throws Throwable {
        MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(Template.class);
        assertNotNull(lookup);
        Class<?> hidden = lookup.lookupClass();
        assertTrue(hidden.isHidden());
        assertEquals("java.lang.invoke", hidden.getPackageName());
        assertTrue(hidden.getName().startsWith("java.lang.invoke.IntrinsicDefineInJavaBaseTest$Template"));

        MethodHandle mh = lookup.findStatic(hidden, "addOne", MethodType.methodType(int.class, int.class));
        assertEquals(42, (int) mh.invokeExact(41));
    }

    @Test
    void defineInJavaBaseRemapsLambdaTemplate() throws Throwable {
        MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(LambdaTemplate.class);
        assertNotNull(lookup);
        Class<?> hidden = lookup.lookupClass();
        assertTrue(hidden.isHidden());
        assertEquals("java.lang.invoke", hidden.getPackageName());
        assertTrue(hidden.getName().startsWith("java.lang.invoke.IntrinsicDefineInJavaBaseTest$LambdaTemplate"));

        MethodHandle mh = lookup.findStatic(hidden, "run", MethodType.methodType(int.class, int.class));
        assertEquals(44, (int) mh.invokeExact(42));
    }

    @Test
    void defineInJavaBaseCachedReusesLookup() {
        MethodHandles.Lookup first = Intrinsic.defineInJavaBaseCached(Template.class);
        MethodHandles.Lookup second = Intrinsic.defineInJavaBaseCached(Template.class);
        assertNotNull(first);
        assertSame(first, second);
        assertSame(first.lookupClass(), second.lookupClass());
    }

    @Test
    void invalidBytecodeRecordsLastDefineError() {
        MethodHandles.Lookup lookup = Intrinsic.defineInJavaBase(new byte[]{1, 2, 3, 4});
        assertNull(lookup);
        assertNotNull(Intrinsic.lastDefineError());
    }
}

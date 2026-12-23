package intrinsic;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class IntrinsicBindStaticTest {
    static final class Template {
        @intrinsic.annotation.ForceInline
        static int add(int a, int b) {
            return a + b;
        }

        static int add(int a) {
            return a + 1;
        }

        static int single(int a) {
            return a + 1;
        }

        static int constAdd(int a, int b) {
            return a + b;
        }
    }

    @Test
    void bindStaticByTypeWorks() throws Throwable {
        MethodHandle mh = Intrinsic.bindStatic(Template.class, "add", MethodType.methodType(int.class, int.class, int.class));
        assertEquals(5, (int) mh.invokeExact(2, 3));
    }

    @Test
    void bindStaticRejectsAmbiguityWithoutType() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Intrinsic.bindStatic(Template.class, "add"));
        assertTrue(e.getMessage().contains("Ambiguous"));
    }

    @Test
    void bindStaticBindsLeadingArgs() throws Throwable {
        MethodHandle mh = Intrinsic.bindStatic(Template.class, "constAdd",
                MethodType.methodType(int.class, int.class, int.class), 40);
        assertEquals(42, (int) mh.invokeExact(2));
    }

    @Test
    void missingMethodThrows() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> Intrinsic.bindStatic(Template.class, "nope", MethodType.methodType(void.class)));
        assertTrue(e.getMessage().contains("No static method"));
    }

    static final class BadTemplate {
        int instance(int x) { return x; }
        static int ok(int x) { return x; }
    }

    @Test
    void edgeCaseDiagnostics() {
        assertThrows(IllegalArgumentException.class, () -> Intrinsic.bindStatic(null, "x"));
        assertThrows(IllegalArgumentException.class, () -> Intrinsic.bindStatic(Template.class, " "));
        assertThrows(IllegalArgumentException.class, () -> Intrinsic.bindStatic(Template.class, "single", MethodType.methodType(int.class, int.class), 1, 2));
        assertThrows(RuntimeException.class, () -> Intrinsic.bindStatic(Template.class, "single", MethodType.methodType(int.class, int.class), "bad"));
        IllegalArgumentException nonStatic = assertThrows(IllegalArgumentException.class,
                () -> Intrinsic.bindStatic(BadTemplate.class, "instance", MethodType.methodType(int.class, int.class)));
        assertTrue(nonStatic.getMessage().contains("No static method"));
    }
}

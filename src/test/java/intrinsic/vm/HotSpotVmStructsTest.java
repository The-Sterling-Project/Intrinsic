package intrinsic.vm;

import intrinsic.internal.misc.Unsafe;
import org.junit.jupiter.api.Test;
import java.util.OptionalLong;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class HotSpotVmStructsTest {

    @Test
    void parsesHotSpotVmStructsOnCurrentJvm() {
        assertTrue(HotSpotVmStructs.isAvailable(), () -> {
            Throwable err = HotSpotVmStructs.initializationError();
            return "HotSpotVmStructs should be available: " + (err == null ? "unknown error" : err.toString());
        });

        assertTrue(HotSpotVmStructs.fieldOffset("Method", "_intrinsic_id") >= 0);
        assertTrue(HotSpotVmStructs.fieldOffset("Method", "_from_compiled_entry") >= 0);
        assertTrue(HotSpotVmStructs.fieldOffset("Method", "_from_interpreted_entry") >= 0);
        assertTrue(HotSpotVmStructs.fieldOffset("Method", "_constMethod") >= 0);
        assertTrue(HotSpotVmStructs.fieldOffset("InstanceKlass", "_methods") >= 0);

        // Cross JDK compatibility: older/newer HotSpot names for method flags/status.
        assertTrue(HotSpotVmStructs.firstFieldOffset(
                "MethodFlags", "_status",
                "Method", "_flags",
                "Method", "_access_flags") >= 0);

        assertTrue(HotSpotVmStructs.typeSize("Method") > 0);
        assertTrue(HotSpotVmStructs.typeSize("InstanceKlass") > 0);

        OptionalLong enableJvmci = HotSpotVmStructs.flagAddress("EnableJVMCI");
        if (enableJvmci.isPresent()) {
            byte value = Unsafe.getByte(enableJvmci.getAsLong());
            assertTrue(value == 0 || value == 1, "EnableJVMCI flag should be 0 or 1, got " + value);
        }
    }
}

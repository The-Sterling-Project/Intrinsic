package intrinsic.nativeaccess;

public class NativeBindingException extends IllegalStateException {
    public NativeBindingException(String message) {
        super(message);
    }

    public NativeBindingException(String message, Throwable cause) {
        super(message, cause);
    }
}

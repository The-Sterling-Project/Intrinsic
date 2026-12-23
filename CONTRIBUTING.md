# Contributing to Intrinsic

Thanks for looking to contribute to Intrinsic.

## AI Policy

- **Do not submit AI written code.** All code changes including scripts and Tests have to be human written.
- **AI assisted documentation fixes are welcome.** Pull requests that use AI to fix typos, clarity, or accuracy in `README.md`, `DOCS.md`, or any other future documentation are fine since for documentation only , I did use AI ,  so it's fine , just double check that everything matches the actual code and be honest if you did use AI .

## Code Style

- **Java version:** Target Java 25 (`sourceCompatibility` / `targetCompatibility` = `25`).
- **Formatting:** Use 4 space indentation, UTF-8 encoding, and standard Java naming rules.
- **Comments:** Keep code self-explanatory; do not add unnecessary comments (only `src/main/java/intrinsic/internal/misc/Unsafe.java`, which is machine-generated, carries Javadoc).
- **Generated files:** Do not hand-edit `Unsafe.java` — regenerate it with `intrinsic.gen.UnsafeWrapperGenerator`.
- **Specific Rules:**
  - Prefer `jdk.internal.misc.Unsafe` (e.g., `put*Release`, `loadFence()`) over `VarHandle` inside `java.base` hidden templates.
  - Keep hidden class templates free of `ldc` self class literals and cross classloader symbolic references (use `MethodHandles.lookup().lookupClass()` when needed).
  - Do not silently swallow errors in bootstrap/init paths without recording them.
  - Keep changes minimal and warning free.

## Submitting Changes

1. Keep pull requests focused on one bug fix, feature, or doc update.
2. Add or update JUnit tests for any behavior change.
3. Update `README.md` and `DOCS.md` if public APIs or behavior change.
4. Verify locally before opening a PR:

```bash
./gradlew build test --offline
```

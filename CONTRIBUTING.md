# Contributing to Intrinsic

Thanks for looking to contribute to Intrinsic.

## Licensing of Contributions

By submitting a contribution (code, documentation, or any other material), you agree that it will be licensed under this project's license (GNU Lesser General Public License v3.0 only) and that you have the right to submit it under those terms. If you do not agree, do not submit a pull request , contributions that do not meet these terms will not be accepted.


## AI Policy

You can use AI but every Pull request using it in any way , has to have an "assisted by:" tag and also should honestly disclose what you used it for , PRs should NEVER be opened by LLM's and all code must be written by them , must be reviewed and understood by you completely and you must also be ready to defend your changes to the questions of maintainers , if you cant explain your change and/or we think a llm submitted the PR by itself , we will close it immediately .

## Code Style

- **Java version:** Target Java 25 (`sourceCompatibility` / `targetCompatibility` = `25`).
- **Formatting:** Use 4 space indentation, UTF-8 encoding, and standard Java naming rules.
- **Comments:** Keep code self-explanatory; do not add unnecessary comments, and avoid `;` inside comments (keep Javadoc concise and accurate where present on public APIs outside `intrinsic.vector`).
- **Generated files:** Do not hand-edit `Unsafe.java` — regenerate it with `intrinsic.gen.UnsafeWrapperGenerator`.
- **Specific Rules:**
  - Prefer `jdk.internal.misc.Unsafe` typed `get*Acquire` / `put*Release` loads and stores over `VarHandle` inside `java.base` hidden templates and `intrinsic.stable.*`.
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

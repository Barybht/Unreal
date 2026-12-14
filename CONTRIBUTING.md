# Contributing

Pull requests and bug reports are welcome. By contributing, you agree that your work is licensed under GPL-3.0-or-later, the same as the rest of the project.

## Before opening a PR

Run:

```bash
./gradlew check
```

That single command checks formatting and license headers (Spotless/ktlint), static analysis (detekt), Android Lint, compiler warnings, architecture rules, and unit tests.

To fix formatting automatically:

```bash
./gradlew spotlessApply
```

## House rules

- Use Conventional Commits (`feat:`, `fix:`, `docs:`, `refactor:`, `test:`, `chore:`).
- Keep PRs small and focused on one thing.
- Do not hardcode user-facing text in Kotlin or XML. Put it in `app/src/main/res/values/strings.xml` with a short comment for translators and positional placeholders (`%1$s`).
- Never add the `INTERNET` permission or closed-source dependencies.
- If you want to add a new library, explain its APK size cost, its license, and why writing a small helper ourselves isn't better.
- Prefer small hand-written fakes over mocking libraries in unit tests.

## Adding a translation

1. Copy `app/src/main/res/values/strings.xml` to `app/src/main/res/values-<locale>/strings.xml` and translate it (skip entries with `translatable="false"`).
2. Add `<locale android:name="<locale>" />` to `app/src/main/res/xml/locales_config.xml`.
3. Add `"<locale>"` to `localeFilters` in `app/build.gradle.kts`.
4. Run `./gradlew check` to catch broken placeholders or missing strings.

## Adding an image format

1. Add it to `ImageFormat` and `QualityMapper` in `encoding/QualityMapper.kt`.
2. Write an `ImageEncoder` and register it in `EncoderRegistry`.
3. Add its label in `strings.xml` and map it in `formatLabelRes(...)`.
4. Add unit tests in `QualityMapperTest` and an encoder check in `EncodersInstrumentedTest`.

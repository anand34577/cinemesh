# Contributing

Bug reports from real phones are the most useful thing you can send. CineMesh runs on a lot of
hardware it has never been tested on, and "it stutters on a Redmi Note 10 over hotspot" is exactly
the kind of report that gets things fixed.

## Building

You need JDK 17 and the Android SDK with platform 36. The Gradle wrapper is in the repo.

```bash
./gradlew test                 # unit tests for every module
./gradlew :app:assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
```

Don't use the JetBrains Runtime 25 that ships with recent Android Studio builds: the Kotlin compiler
can't parse its version string and the build fails with the bare message `25.0.2`.
Point `JAVA_HOME` at a JDK 17 instead.

## Testing with two phones

Most of the app only makes sense with two devices on one network. [docs/10-testing-two-devices.md](docs/10-testing-two-devices.md)
walks through it, including the emulator-plus-phone setup.

## Pull requests

- One change per PR. A protocol change and a UI tweak are two PRs.
- Add or update tests for anything in `core/`. The modules there are plain Kotlin and test fast.
- If you touch the wire format (`core:proto`) or the database schema, say in the PR how an older
  phone in the same group behaves. Fields can be added; numbers and meanings can't change.
- Run `./gradlew test` before pushing. CI runs the same thing plus a release build.

## Design decisions

Big decisions are written down as ADRs in [docs/adr/](docs/adr/). If your change goes against
one, open an issue first so we can talk about it before you write the code.

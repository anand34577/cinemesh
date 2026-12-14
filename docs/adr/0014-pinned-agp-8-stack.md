# ADR-0014 — Pin AGP 8.13 with a matching AndroidX set; take AGP 9 deliberately

- **Status:** Accepted, with a scheduled follow-up
- **Amends:** the build configuration table in `docs/01-module-map.md`
- **Affects:** every module, `gradle/libs.versions.toml`

## Context

The first build attempt pinned the newest of everything: AndroidX `core-ktx` 1.19.1, `activity`
1.13.0, Compose BOM 2026.12.00. The build refused: `core-ktx:1.19.1` requires Android Gradle
Plugin 9.1.0 or higher, and those libraries expect `compileSdk 37`. AGP 9 exists (9.5.3 is
current) and would allow `compileSdk 37`, but it drops several DSL entry points and changes
how Kotlin is applied, so adopting it also means migrating the build and re-learning its
warnings at the same time as writing the app.

There is a second, unrelated trap: Android Studio now ships a JetBrains Runtime whose version
string is `25.0.2+<build>`, and the IntelliJ fork inside Kotlin's compiler cannot parse it.
Building with the Studio JBR fails with the bare message `25.0.2`. The installed Eclipse
Adoptium JDK 17 works.

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| Newest AndroidX + AGP 9 + `compileSdk 37` | Modern from day one; matches the docs as written | A build migration in the same week as the first feature code; every AGP 9 breaking change lands at once |
| AGP 8.13.2 + the newest AndroidX that it supports | Known-good, boring, builds in 80 seconds | Not the newest libraries; `compileSdk` stays 36, one below the design |
| Wait and write no code | Zero risk | Nothing gets built |

## Decision

Pin **AGP 8.13.2, Gradle 8.14.3 (wrapper committed), Kotlin 2.4.21**, and an AndroidX set that
AGP 8.13 actually accepts: `core-ktx` 1.16.0, `activity-compose` 1.10.1,
`lifecycle-runtime-compose` 2.9.4, Compose BOM 2025.12.01, Media3 1.11.1. `compileSdk` stays
36 and `targetSdk` 36 (ADR-0006).

Pin the build JVM to **JDK 17** in `gradle.properties`, because the Studio JBR 25 cannot run
Kotlin's compiler until the version-string bug is fixed upstream.

Take AGP 9 and `compileSdk 37` as one deliberate upgrade, with its own commit and its own green
build, once the transport and service modules exist.

## Consequences

| | |
| --- | --- |
| **Positive** | The first feature code is written against a build that works today. No time is spent debugging the build system and the app at once. The dependency set is pinned by exact version, so a cache refresh cannot silently change the compiler. |
| **Negative** | Two documented numbers disagree with the design: `compileSdk` is 36 rather than 37, and the AndroidX libraries are a year behind. Neither blocks any behaviour — `ACCESS_LOCAL_NETWORK` is a manifest string, not an API — but the drift must not be forgotten. |
| **Follow-up** | Bump to AGP 9.5.x + Gradle 9.x + `compileSdk 37` + current AndroidX in one change, then delete the pinned JDK line if the JBR bug is fixed. Add this to the Stage 1 checklist in `docs/09-milestones-and-test-plan.md`. |

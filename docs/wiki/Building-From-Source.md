# Building from source

## Prerequisites

| Tool | Version | Check with |
| --- | --- | --- |
| JDK | 17 (Temurin works) | `java -version` should print `17.` |
| Android SDK | platform 36, build tools 36 | Android Studio → SDK Manager |
| Git | any recent | `git --version` |

The Gradle wrapper is in the repository, so Gradle itself doesn't need installing.

Recent Android Studio versions bundle a JetBrains Runtime 25. Kotlin's compiler can't read its
version string, so a build with it fails with the single word `25.0.2`. Set `JAVA_HOME` to a JDK 17.

## Steps

### 1. Clone

```bash
git clone https://github.com/anand34577/cinemesh.git
cd cinemesh
```

### 2. Point the build at the SDK

Opening the project in Android Studio writes `local.properties` for you. Without Studio, create it:

```properties
sdk.dir=/home/you/Android/Sdk
```

On Windows the path looks like `C\:\\Users\\you\\AppData\\Local\\Android\\Sdk`.

### 3. Run the tests

```bash
./gradlew test
```

This runs every module's unit tests and ends with `BUILD SUCCESSFUL`. The first run downloads
dependencies and takes several minutes.

### 4. Build the debug APK

```bash
./gradlew :app:assembleDebug
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. The debug build is large (about 80 MB)
because it carries the FFmpeg library for every CPU type, unstripped.

### 5. Install it

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Modules

| Module | What's in it |
| --- | --- |
| `app` | The Android app: screens, the sharing hub, watch parties, the player, the foreground service |
| `core:model` | Identifiers, wire enums, constants |
| `core:proto` | The hand-written protobuf codec for every control message |
| `core:crypto` | Identity keys, certificates, pinning, the six-digit code |
| `core:transport` | TLS 1.3 WebSocket listener and dialer |
| `core:pairing` | The join handshake and the trust store |
| `core:discovery` | mDNS registration and browsing |
| `core:mediaserver` | HTTPS range server and stream tokens |
| `core:relay` | Loopback relay for external players |
| `core:player` | The pinned data source for ExoPlayer |
| `core:library` | Folder scanning, file-name parsing, the SQLite store |
| `core:room` | Clock sync and drift correction for watch parties |
| `core:domain` | Ports the screens depend on, series grouping, invite links |
| `core:designsystem` | Theme and shared Compose components |
| `feature:*` | Home, Library and Friends screens |

More in [Architecture](Architecture).

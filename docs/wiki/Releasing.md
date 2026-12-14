# Releasing

## Signed release build

1. Create an upload key once (keep the file and passwords somewhere safe; losing them means you
   can't update the app):

   ```bash
   keytool -genkeypair -v -keystore cinemesh-upload.jks -alias cinemesh \
     -keyalg RSA -keysize 4096 -validity 10000
   ```

2. Copy `keystore.properties.example` to `keystore.properties` in the project root and fill in the
   four values. The file is git-ignored.

3. Build:

   ```bash
   ./gradlew :app:assembleRelease   # APK
   ./gradlew :app:bundleRelease     # AAB for the Play Store
   ```

   Output is in `app/build/outputs/apk/release/` and `app/build/outputs/bundle/release/`. Without
   `keystore.properties` the build still works but the output is unsigned.

Release builds are shrunk with R8. The keep rules are in `app/proguard-rules.pro`; the FFmpeg
renderer needs one because Media3 loads it by name.

## Releases from CI

Pushing a tag that starts with `v` runs the **Release** workflow. It signs the build with four
repository secrets, runs the tests, builds the APK and the Play Store bundle, checks the signature,
and publishes a GitHub release with the APK, the bundle, the R8 mapping file and SHA-256 checksums.
The release notes come from that version's section of `CHANGELOG.md`.

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | The keystore file, base64-encoded (`base64 -w0 cinemesh-upload.jks`) |
| `ANDROID_KEYSTORE_PASSWORD` | The keystore password |
| `ANDROID_KEY_ALIAS` | The key alias, e.g. `cinemesh` |
| `ANDROID_KEY_PASSWORD` | The key password |

If a secret is missing, the workflow stops with a message naming it.

## Version numbers

Bump `versionCode` (by one) and `versionName` in `app/build.gradle.kts`, add an entry to
`CHANGELOG.md` and to the [Changelog](Changelog) page, then tag:

```bash
git tag v1.0.1
git push origin v1.0.1
```

## Play Store notes

- **Foreground service:** the app declares `connectedDevice` for its sharing service. Play Console
  asks you to describe it: it keeps the phone reachable by the other phones in the group while
  the user is in one, and the notification is always visible.
- **Data safety:** no data is collected or shared with the developer or third parties. Video moves
  only between the user's own devices on their local network.
- **Target audience and content:** the app plays the user's own files; it ships no content.
- The release APK, with FFmpeg for every CPU type, is about 11 MB. The Play Store bundle is smaller per device.

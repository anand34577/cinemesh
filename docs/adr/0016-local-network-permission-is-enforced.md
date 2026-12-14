# ADR-0016 — Ask for the local-network permission at launch, because the OS enforces it

- **Status:** Accepted
- **Amends:** ADR-0006 (whose non-enforcement premise this measured to be false)
- **Affects:** `:app` (`permission/LocalNetwork.kt`, `ui/CineMeshApp.kt`), `feature:devices`

## Context

ADR-0006 shipped `targetSdk = 36` on the theory that the platform would not enforce
`ACCESS_LOCAL_NETWORK` below target 37, and deferred the runtime request. Two devices were on the
bench on 2026-12-14:

| Device | API | `ACCESS_LOCAL_NETWORK` | Local traffic while denied |
| --- | --- | --- | --- |
| motorola edge 60 pro | 37 | `granted=false`, app-op `ACCESS_LOCAL_NETWORK: allow` | bind, advertise and inbound accept all worked |
| AVD `VervanTest` (Play Store image) | 37 | `granted=false` | **every outbound connect to a private address timed out** |

The emulator result is the decisive one: with `targetSdk = 36`, a join to `10.0.2.2:47802` failed
with `failed to connect … after 5000ms` while the same socket opened fine from `adb shell` in the
same device. Granting the permission (tapping Allow on the system prompt) made the join work
immediately, with no other change. So the gate exists below target 37 on some builds, and its
failure mode is a bare connect timeout — indistinguishable from a router that isolates its clients,
which is exactly the diagnosis the app shows users.

## Decision

1. **Ask at launch**, not at the moment of a failed join: `CineMeshApp` checks
   `LocalNetwork.needed(context)` and launches `ActivityResultContracts.RequestPermission` once.
2. **Say what is blocked, in place.** `DevicesScreen` draws a "Permission needed" card above
   everything while the permission is missing, disables Start group and Join (nothing on that screen
   can work without it), and names the Settings path for the case where the prompt is suppressed.
3. **Keep the platform check explicit**: `Build.VERSION.SDK_INT >= 36 && !granted(context)`, so an
   older device never blocks itself on a permission its platform does not have.
4. `LocalNetwork.PERMISSION` is the literal string, because `compileSdk` is 36 and
   `Manifest.permission` has no such constant there.

## Consequences

| | | |
| --- | --- | --- |
| **Positive** | Joining works on hardware that gates local traffic, and the failure the user sees when they decline is a sentence about permissions instead of a five-second timeout blamed on the router. |
| **Negative** | A second permission prompt at first launch (after notifications), on a screen the user has not reached yet. The Devices card exists so the prompt is not the only explanation. |
| **Follow-up** | When the target flips to 37, confirm the same behaviour on hardware and delete the ADR-0006 caveat. `NoticeCode.PERMISSION_NEEDED_LOCAL_NETWORK` already exists for the home-screen notice path; wire it to this state. |

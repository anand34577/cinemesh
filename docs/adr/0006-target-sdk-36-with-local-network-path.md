# ADR-0006 — targetSdk 36 for version 1, with the Android 17 permission path built and gated

- **Status:** Accepted in part; **the non-enforcement premise is wrong** — see ADR-0016
- **Measured 2026-12-14:** on an API 37 emulator the permission is `granted=false` by default and
  every outbound connection to a private address fails while it is denied, *with* `targetSdk = 36`.
  The "the OS does not enforce it yet" reasoning below therefore does not hold, and the app now
  requests the permission at launch (ADR-0016).
- **Closes:** requirements §8 row 1 (which mandates handling the permission)
- **Affects:** `:app` manifest, `core:discovery`, `feature:devices`

## Context

From Android 17 (API 37), an app that targets 37 must hold the `ACCESS_LOCAL_NETWORK`
runtime permission for local-network traffic in both directions — mDNS, outbound connects,
and the listeners that accept inbound connections. The permission also requires a Play
Console declaration and is restricted to core functionality that system device pickers
cannot serve. Apps targeting API 36 or lower keep implicit local-network access.

CineMesh is nothing but local-network traffic, so this permission is existential; and a Play
declaration that is rejected would block the release entirely.

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| targetSdk 37 now | Modern from day one; one permission path to maintain | Release blocked until the declaration is approved; the runtime prompt becomes a first-run wall for a sharing app; emulators may not enforce it, so the failure mode is discovered late on real devices |
| targetSdk 36, permission code written but dormant | Ships now; no declaration dependency; discovery and streaming behave as they do today | Time-boxed: Play requires targeting a recent API for updates within roughly a year of the release, so this is a schedule borrowing against the future |
| targetSdk 36 and ignore the permission until forced | Zero work today | The permission path is the one thing that cannot be retrofitted safely under deadline: the request flow, the denial UX and the four-tab onboarding all assume access |

## Decision

Ship version 1 with `targetSdk = 36` and `compileSdk = 37`. Implement the full
`ACCESS_LOCAL_NETWORK` path now — manifest entry, runtime request at first Start group or
Join, denied-state UI, `NoticeCode.PERMISSION_NEEDED_LOCAL_NETWORK`, and a
`localNetworkGranted: StateFlow` that the discovery layer consults — but leave the target at
36 so the OS does not enforce it yet. Flipping the target to 37 then becomes a build-config
change plus a Play declaration, not an engineering project.

## Consequences

| | |
| --- | --- |
| **Positive** | Release is not gated on a Play review decision. When the target flips, the code path is already exercised in the daily build (the request can be triggered by a debug flag). |
| **Negative** | The app must be tested in both modes, and there is a real risk that the 37 behaviour differs in ways that only appear on hardware. Discovery that works on every test phone today can stop working the day the target changes. |
| **Follow-up** | Stage 0 must include a throwaway build with `targetSdk = 37` on a real Android 17 device, to confirm what enforcement actually does to NSD registration, inbound listener connections and the UI prompt. Record the result in `07`. Submit the Play declaration early, before it is required, so a rejection is discovered while there is time. |

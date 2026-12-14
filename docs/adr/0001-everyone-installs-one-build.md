# ADR-0001 — Everyone installs the app; one binary holds every role

- **Status:** Accepted
- **Closes:** requirements §2 rows 1–3, §13 row 1
- **Affects:** `:app`, every `core:*` module

## Context

The first draft allowed watching "in their player", which pulls against a design that needs
encrypted streams and permission checks at the source. Two questions had to be settled
together: does every participant install CineMesh, and is there one build or several
(source build, viewer build)?

## Options

| Option | Pros | Cons |
| --- | --- | --- |
| Everyone installs; one build holds all roles | One APK, one code path, any phone can start sharing later without a reinstall; permissions can be enforced where the file lives | Every friend must be persuaded to install |
| Source app and viewer app as separate builds | Smaller viewer download | Two artifacts to sign, version and test; roles in requirements §3 are explicitly independent, so the split is artificial |
| No install for viewers (browse and stream via browser) | Lowest friction | Browsers will not accept a self-made certificate without a click-through per origin; no background serving; no sync clock; no Keystore identity. Contradicts §7 |

## Decision

Everyone installs the same app. Roles (network host, source, viewer, room host) are runtime
states, not build variants. External players remain available *inside* the app, as an
option on the player screen (`ADR-0002`).

## Consequences

| | |
| --- | --- |
| **Positive** | One artifact to build, sign and test. A phone with an empty library is a first-class citizen (requirements §4 case 1). Any viewer can become a source by picking a folder. |
| **Negative** | Installation is a social cost paid by every participant. Onboarding must be good enough that a non-technical friend can join in under a minute. |
| **Follow-up** | The QR join flow (C1) is the whole of the onboarding argument: if joining takes longer than a minute, this decision was the wrong one. |

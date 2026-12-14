# Security policy

CineMesh moves video between phones that trust each other, so a bug in pairing, pinning or the
media server can let the wrong phone see someone's files. Please report those privately.

## Reporting

Open a [private security advisory](../../security/advisories/new) on this repository. Include the
app version (Settings → About), the phones involved, and the steps that show the problem. You'll get
a reply within a week. Please don't open a public issue for anything that lets a phone outside the
group read media, join without approval, or impersonate a trusted phone.

## What counts

- Joining a group without the host's approval, or without the six-digit check matching
- Reading a title that its owner hid or never shared
- Getting a stream token for another phone's session, or using one after it was revoked
- Talking to a phone's control or media port without its pinned certificate
- Anything in the external-player relay (`127.0.0.1`) that is reachable from another device

## Supported versions

Only the latest release gets fixes.

## How the app protects things

The short version is in the README. The long version, with the threat model, is
[docs/06-security-model.md](docs/06-security-model.md).

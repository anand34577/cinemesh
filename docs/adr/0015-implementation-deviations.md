# ADR-0015 — Deviations taken while building the pairing, discovery, relay, player and store layers

**Status:** accepted, 2026-02-11 (supersedes nothing; records five decisions that the documents left
open or that the pinned stack made unavoidable).

Each item below is a place where the implementation and `docs/` disagreed, together with what was
built, why, and what it would take to close the gap. Anything here that changes a wire format or a
port has already been written back into
[`reference/identifiers-and-contract.md`](../reference/identifiers-and-contract.md), because `R13`
makes that file the only place byte layouts and ports may live.

## 1. The join leg listens on its own port (47802), not on the control port

**Decision.** `PAIRING_PORT = 47802` serves the four pairing messages; the ticket's `addressHint`
carries it. The control port keeps the WebSocket channel and nothing else.

**Why.** The contract puts the join on the control port, and that is the right shape: one port, one
protocol, one permission story. It is not what this build can do. `ControlHandshake.accept` begins by
reading a WebSocket upgrade, while the join leg's first bytes are a length-prefixed frame. Telling
them apart means reading four bytes and *putting them back*, and the transport has no buffered-socket
abstraction to put them back into.

**What it costs.** A third listening socket, so the Play declaration in `docs/07` §2 is one port
short; and the trust story is unchanged, because the joiner still pins the ticket's certificate (QR
mode) or compares six digits (code mode) before anything is trusted.

**How to close it.** Add `PairingLink` over `WsConnection` and let `ControlHandshake` hand out an
un-upgraded connection, or add a one-byte connection-preface to the join leg. Either is a transport
change of a few dozen lines, not a protocol change; nothing on the wire would move.

## 2. The Room database is a hand-written `SQLiteOpenHelper`

**Decision.** `core:library`'s `CineMeshDatabase` implements the schema of `docs/08` §5 with
`SQLiteOpenHelper` and typed accessors, not Room with KSP.

**Why.** Consistent with the rest of the build: the protobuf codec is hand-written and the X.509
builder is hand-written, both for the same reason — no codegen step between the schema and the code
that must match it, and no version-matching risk against the pinned AGP/Kotlin pair in ADR-0014.

**What it costs.** The exported-schema artefact that makes a migration bug visible in review is gone,
so migrations are hand-written tests instead; and the merged-library query is a string constant
asserted by a string-level test rather than by a compiler-checked DAO.

**How to close it.** Adopt Room with KSP as a single deliberate change, re-export the schema, and
replace `MERGED_VIEW_SQL` with the documented SQL verbatim.

## 3. The media client is a `DataSource`, not `OkHttpDataSource`

**Decision.** `core:player`'s `PinnedMediaDataSource` is a `BaseDataSource` over `HttpsURLConnection`
with a pinned `SSLSocketFactory` and a hostname verifier that accepts everything.

**Why.** `docs/04` §1.1 requires exactly one client to own the pin and forbids any other code path
from reaching the media port. `HttpsURLConnection` needs no dependency, and the `DataSource` shape is
what lets `open()` see the status code — which is what distinguishes `401` + `X-CM-Reason:
TOKEN_EXPIRED` (renew once) from a bare `401` (start over). A `ResolvingDataSource` cannot see it.

**What it costs.** `setHostnameVerifier { _, _ -> true }` now exists in the app, so the build rule in
`docs/04` §1.1 that fails any other module coupling a custom socket factory to a permissive verifier
is no longer theoretical. It is worth writing that `build-logic` check now rather than later.

## 4. The library still shows the demo catalogue

**Decision.** The container binds `DemoLibraryRepository`; the SAF scanner, the store, the poster
extractor and the metadata probe are built and tested in `core:library`, but the screens are not yet
wired to them.

**Why.** Half-wiring a scanner produces a library that looks real and loses the user's index on the
first rescan fault. The pieces are green (78 tests) and the seam is one port; leaving the demo data
in place until the picker, rescan and poster-on-demand paths land together is the smaller lie.

**How to close it.** One `LiveLibraryRepository` in `:app` that owns a `ScanCoordinator`, applies
`ScanDiff`, writes through `CineMeshDatabase`, and publishes `LibraryState`.

## 5. The pins in the ticket are compared at the challenge, not at the handshake

**Decision.** In ticket mode the joiner's TLS client pins the ticket's certificate *and*
`JoinJoiner.accept` re-checks `hostTlsSpkiSha256` and `hostIdentityPub` against the ticket.

**Why.** Belt and braces on the one path where a substituted certificate would leak the join secret:
the TLS check happens first, so a host at the wrong address is refused before `JoinHello` is sent,
and the message-level check catches a build whose socket factory was misconfigured. Both fail closed.

## Consequences

- Every deviation above is stated in the user-facing status rather than hidden: the product claims
  group formation, discovery, pairing and trust, and does not yet claim peer playback or a scanned
  library.
- The 47802 listener is the only one of the five that changes something a firewall or a Play review
  would see, and it is the first to close.

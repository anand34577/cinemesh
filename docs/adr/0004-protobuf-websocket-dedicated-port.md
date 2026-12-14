# ADR-0004 — Protobuf over WebSocket on a dedicated control port

- **Status:** Accepted
- **Amends:** requirements §6 (suggests "secure WebSocket", silent on encoding and ports)
- **Affects:** `core:proto`, `core:transport`, `core:mediaserver`

## Context

Two things need deciding: the encoding of control messages, and whether control and media
share a port. Without a decision, half the codebase ends up JSON and the other half
protobuf, and the security review has two parsers to audit.

## Options — encoding

| Option | Pros | Cons |
| --- | --- | --- |
| protobuf-lite, generated, `oneof` envelope | Compact; field-numbered, so old peers ignore new fields; enums extend cleanly; a library catalog with 5000 entries stays small | Codegen in the build; `.proto` and Kotlin drift unless generated types are the only wire type (`core:proto` holds no logic) |
| JSON (kotlinx.serialization) | Readable in a log; zero build tooling | 3–4x larger with base64 byte fields; polymorphic evolution via a discriminator string is looser than field numbers; a bulk catalog page becomes megabyte-scale |
| CBOR / MessagePack | Compact and schemaless | Schemaless is the problem: no compatibility contract, and every field becomes an implicit negotiation |

## Options — ports

| Option | Pros | Cons |
| --- | --- | --- |
| Separate control (47800) and media (47801) | A seek storm cannot starve commands; a stalled stream cannot delay a heartbeat that triggers an election; each socket has one protocol and one timeout policy | Two listeners, two firewall/allowance decisions on a locked-down router |
| One port, HTTP upgrade for media | One listener | Head-of-line blocking across the two traffic classes, which is exactly what §6 says to avoid |

## Decision

Protobuf-lite in a single `Envelope` with a `oneof` body, on WebSocket binary frames, port
47800. Media is HTTPS on 47801. Separate ports, separate sockets, separate pools.

## Consequences

| | |
| --- | --- |
| **Positive** | Field numbers make versioning boring, which is what versioning should be. The two-port split means the `CONTROL_LOST` path can be diagnosed while a stream is still healthy — and the reverse, which is the common case. |
| **Negative** | One more codegen step in the build, and an implementer who hand-writes a parser will get `oneof` wrong. Two listeners to account for in the foreground service and in the test matrix. |
| **Follow-up** | Generated protobuf types must not leak into `core:domain`; map at the boundary. If a message needs a field the contract lacks, the contract changes in the same commit as the `.proto`. |

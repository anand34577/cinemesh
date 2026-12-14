package com.cinemesh.core.model

/**
 * Every tunable in one place, mirroring the constants table in
 * `docs/reference/identifiers-and-contract.md` section 7.
 *
 * If a number is not here, it must not appear in code. That is the rule the documentation
 * set; `ConstantsTest` enforces the relationships that must not invert.
 */
object Cinemesh {

    // Protocol and ports
    const val PROTOCOL_VERSION = 1
    const val PROTOCOL_MIN = 1
    const val PROTOCOL_MAX = 1
    const val CONTROL_PORT = 47800
    const val MEDIA_PORT = 47801

    /**
     * Where the join leg listens. The contract puts pairing on [CONTROL_PORT]; one acceptor cannot
     * demultiplex a WebSocket upgrade from a length-prefixed join frame yet, so the join leg has its
     * own port and the ticket's address hint carries it (ADR-0015).
     */
    const val PAIRING_PORT = 47802
    const val CONTROL_PATH = "/v1/control"
    const val NSD_SERVICE_TYPE = "_cinemesh._tcp"
    const val MAX_CONTROL_FRAME_BYTES = 262_144

    // Connection lifecycle
    const val CONNECT_TIMEOUT_MS = 5_000L
    const val HANDSHAKE_TIMEOUT_MS = 5_000L

    /**
     * How long a host may hold a join open waiting for its user to tap Approve, and therefore how
     * long the joining phone must keep reading for the decision. A handshake read timeout here
     * would make every join fail on a slow host while the host was still deciding (measured: the
     * joiner gave up after five seconds with the approval card on screen).
     */
    const val PAIRING_APPROVAL_TIMEOUT_MS = 60_000L
    const val HEARTBEAT_INTERVAL_MS = 1_000L
    const val PEER_TIMEOUT_MS = 5_000L
    const val REPLY_TIMEOUT_MS = 2_000L
    val REPLY_RETRY_OFFSETS_MS = longArrayOf(0, 500, 1_500)
    const val DEDUPE_WINDOW_MS = 60_000L
    const val DEDUPE_MAX_IDS = 256

    // Discovery probing
    const val PROBE_TIMEOUT_MS = 1_000L
    const val PROBE_MIN_INTERVAL_MS = 2_000L
    const val PROBE_REFRESH_MS = 30_000L

    // Clock synchronisation
    const val CLOCK_SAMPLES_AT_JOIN = 8
    const val CLOCK_SAMPLES_PERIODIC = 2
    const val CLOCK_SAMPLES_PERIOD_MS = 15_000L
    const val CLOCK_MAX_ACCEPTED_RTT_MS = 100L
    const val CLOCK_SMOOTHING_ALPHA = 0.25

    // Room command scheduling and drift correction
    const val COMMAND_LEAD_MS = 600L
    const val DRIFT_DEADBAND_MS = 100L
    const val DRIFT_RATE_ZONE_MS = 1_000L
    const val DRIFT_RATE_GAIN = 0.5
    const val DRIFT_RATE_MAX = 0.03
    const val DRIFT_RATE_MIN_DWELL_MS = 2_000L
    const val DRIFT_CHECK_INTERVAL_MS = 1_000L
    const val TIMELINE_BROADCAST_MS = 2_000L
    const val BUFFER_GATE_AHEAD_MS = 2_000L
    const val BUFFER_GATE_TIMEOUT_MS = 10_000L
    const val HOST_SILENCE_ELECTION_MS = PEER_TIMEOUT_MS

    // Limits
    const val MAX_PEERS = 16
    const val MAX_STREAMS_PER_SOURCE = 4
    const val MAX_SOCKETS_PER_PEER = 4

    // Tokens and media serving
    const val STREAM_TOKEN_TTL_MS = 120_000L
    const val STREAM_TOKEN_RENEW_AT_MS = 60_000L
    const val MEDIA_SOCKET_IDLE_TIMEOUT_MS = 30_000L
    const val FIRST_FRAME_TIMEOUT_MS = 15_000L

    // Pairing
    const val QR_TICKET_TTL_MS = 300_000L
    const val TICKET_VERSION = 1
    const val SAS_DIGITS = 6
    const val PAIRING_MAX_ATTEMPTS = 5
    const val PAIRING_ATTEMPT_WINDOW_MS = 600_000L
    const val PAIRING_MAX_ATTEMPTS_PER_SOURCE = 20

    // Certificates
    const val TLS_CERT_VALIDITY_DAYS = 730L
    const val TLS_CERT_ROTATE_BEFORE_DAYS = 90L

    // Library
    const val CATALOG_PAGE_SIZE = 500
    const val CATALOG_FULL_RESYNC_MS = 900_000L
    const val QUICK_HASH_EDGE_BYTES = 1_048_576
    const val POSTER_WIDTH_PX = 480
    const val POSTER_EXTRACT_AT_DURATION_FRACTION = 0.2

    // Sharing controls and telemetry
    const val LOW_BATTERY_STOP_PCT = 15
    const val TELEMETRY_INTERVAL_MS = 2_000L
    const val LAYOUT_ANCHOR_EPSILON_MS = 50L
}

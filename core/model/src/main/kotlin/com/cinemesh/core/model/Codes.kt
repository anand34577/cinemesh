package com.cinemesh.core.model

/**
 * Wire enums from `docs/reference/identifiers-and-contract.md` sections 6 and 8.
 *
 * The `wire` number is the contract. Names are ours. Per contract `R4`, an unknown number
 * decodes to the zero value rather than failing, so a newer peer's new code cannot break an
 * older one.
 */

enum class ReasonCode(val wire: Int) {
    UNSPECIFIED(0),
    OK(1),
    NOT_TRUSTED(2),
    NOT_PERMITTED(3),
    PERMISSION_REVOKED(4),
    STALE_SEQ(5),
    STALE_TERM(6),
    ROOM_NOT_FOUND(7),
    MEDIA_UNAVAILABLE(8),
    SOURCE_OFFLINE(9),
    BUSY(10),
    LOW_BATTERY(11),
    TOKEN_EXPIRED(12),
    VERSION_UNSUPPORTED(13),
    RATE_LIMITED(14),
    PAIRING_REJECTED(15),
    PAIRING_EXPIRED(16),
    NETWORK_LOST(17),
    CONTROL_LOST(18),
    UNSUPPORTED_CODEC(19),
    INTERNAL(20),
    PROTOCOL_ERROR(21),
    STREAM_STOPPED(22),
    CLAIM_LOST(23);

    companion object {
        fun fromWire(value: Int): ReasonCode = entries.firstOrNull { it.wire == value } ?: UNSPECIFIED
    }
}

enum class NoticeCode(val wire: Int) {
    NONE(0),
    NETWORK_LOST(1),
    SOURCE_LEFT(2),
    HOST_LEFT(3),
    ACCESS_REMOVED(4),
    BATTERY_STOP(5),
    ROUTER_ISOLATION(6),
    PERMISSION_NEEDED_LOCAL_NETWORK(7),
    APP_VERSION_MISMATCH(8),
    BUFFER_STARVED(9),
    STREAM_LIMIT(10),
    SHARING_STOPPED_BY_SYSTEM(11),
    IDENTITY_CHANGED(12),
    UNSUPPORTED_CODEC(13),
    MEDIA_UNAVAILABLE(14),
    STREAM_RENEW_FAILED(15),
    STREAM_STOPPED(16),
    PAIRING_REJECTED(17),
    PAIRING_EXPIRED(18),
    PAIRING_BUSY(19),
    PAIRING_RATE_LIMITED(20);

    companion object {
        fun fromWire(value: Int): NoticeCode = entries.firstOrNull { it.wire == value } ?: NONE
    }
}

enum class ActionHint(val wire: Int) {
    NONE(0),
    OPEN_DEVICES(1),
    OPEN_SETTINGS(2),
    RETRY(3),
    CHOOSE_ANOTHER_SOURCE(4),
    OPEN_STORAGE_SETTINGS(5),
    UPDATE_APP(6),
    OPEN_HOTSPOT_SETTINGS(7);

    companion object {
        fun fromWire(value: Int): ActionHint = entries.firstOrNull { it.wire == value } ?: NONE
    }
}

enum class ThermalState(val wire: Int) {
    UNSPECIFIED(0), NOMINAL(1), FAIR(2), SERIOUS(3), CRITICAL(4);

    companion object {
        fun fromWire(value: Int): ThermalState = entries.firstOrNull { it.wire == value } ?: UNSPECIFIED
    }
}

enum class TitleKind(val wire: Int) {
    UNSPECIFIED(0), MOVIE(1), EPISODE(2), OTHER(3);

    companion object {
        fun fromWire(value: Int): TitleKind = entries.firstOrNull { it.wire == value } ?: UNSPECIFIED
    }
}

enum class TitleSource(val wire: Int) {
    UNSPECIFIED(0), FILENAME(1), USER_CORRECTED(2), MANUAL(3);

    companion object {
        fun fromWire(value: Int): TitleSource = entries.firstOrNull { it.wire == value } ?: UNSPECIFIED
    }
}

enum class GrantScope(val wire: Int) {
    UNSPECIFIED(0), GROUP(1), DEVICES(2);

    companion object {
        fun fromWire(value: Int): GrantScope = entries.firstOrNull { it.wire == value } ?: UNSPECIFIED
    }
}

enum class ControlPolicy(val wire: Int) {
    UNSPECIFIED(0), HOST_ONLY(1), EVERYONE(2), CHOSEN(3);

    companion object {
        fun fromWire(value: Int): ControlPolicy = entries.firstOrNull { it.wire == value } ?: UNSPECIFIED
    }
}

enum class CommandAction(val wire: Int) {
    UNSPECIFIED(0),
    PLAY(1),
    PAUSE(2),
    SEEK(3),
    SET_RATE(4),
    NEXT_EPISODE(5),
    PREVIOUS_EPISODE(6),
    LOAD(7);

    companion object {
        fun fromWire(value: Int): CommandAction = entries.firstOrNull { it.wire == value } ?: UNSPECIFIED
    }
}

enum class MemberState(val wire: Int) {
    UNSPECIFIED(0),
    INVITED(1),
    JOINING(2),
    BUFFERING(3),
    READY(4),
    PLAYING(5),
    PAUSED(6),
    RECONNECTING(7),
    LEFT(8),
    KICKED(9);

    companion object {
        fun fromWire(value: Int): MemberState = entries.firstOrNull { it.wire == value } ?: UNSPECIFIED
    }
}

enum class StreamPurpose(val wire: Int) {
    UNSPECIFIED(0), IN_APP(1), EXTERNAL_RELAY(2);

    companion object {
        fun fromWire(value: Int): StreamPurpose = entries.firstOrNull { it.wire == value } ?: UNSPECIFIED
    }
}

enum class PairingMethod(val wire: Int) {
    UNSPECIFIED(0), QR(1), CODE(2), MANUAL(3);

    companion object {
        fun fromWire(value: Int): PairingMethod = entries.firstOrNull { it.wire == value } ?: UNSPECIFIED
    }
}

/**
 * Contract rule `R8`: every user-visible failure carries a notice *and* a next step. This is
 * the only place that pairing is allowed to happen, so a string resource can never be shown
 * with no way forward.
 */
object Notices {

    fun actionHintFor(notice: NoticeCode): ActionHint = when (notice) {
        NoticeCode.NONE -> ActionHint.NONE
        NoticeCode.NETWORK_LOST -> ActionHint.OPEN_DEVICES
        NoticeCode.SOURCE_LEFT -> ActionHint.CHOOSE_ANOTHER_SOURCE
        NoticeCode.HOST_LEFT -> ActionHint.NONE
        NoticeCode.ACCESS_REMOVED -> ActionHint.CHOOSE_ANOTHER_SOURCE
        NoticeCode.BATTERY_STOP -> ActionHint.OPEN_SETTINGS
        NoticeCode.ROUTER_ISOLATION -> ActionHint.OPEN_HOTSPOT_SETTINGS
        NoticeCode.PERMISSION_NEEDED_LOCAL_NETWORK -> ActionHint.OPEN_SETTINGS
        NoticeCode.APP_VERSION_MISMATCH -> ActionHint.UPDATE_APP
        NoticeCode.BUFFER_STARVED -> ActionHint.CHOOSE_ANOTHER_SOURCE
        NoticeCode.STREAM_LIMIT -> ActionHint.CHOOSE_ANOTHER_SOURCE
        NoticeCode.SHARING_STOPPED_BY_SYSTEM -> ActionHint.OPEN_SETTINGS
        NoticeCode.IDENTITY_CHANGED -> ActionHint.OPEN_DEVICES
        NoticeCode.UNSUPPORTED_CODEC -> ActionHint.CHOOSE_ANOTHER_SOURCE
        NoticeCode.MEDIA_UNAVAILABLE -> ActionHint.CHOOSE_ANOTHER_SOURCE
        NoticeCode.STREAM_RENEW_FAILED -> ActionHint.RETRY
        NoticeCode.STREAM_STOPPED -> ActionHint.CHOOSE_ANOTHER_SOURCE
        NoticeCode.PAIRING_REJECTED -> ActionHint.RETRY
        NoticeCode.PAIRING_EXPIRED -> ActionHint.RETRY
        NoticeCode.PAIRING_BUSY -> ActionHint.RETRY
        NoticeCode.PAIRING_RATE_LIMITED -> ActionHint.RETRY
    }

    /**
     * Notices that report a state rather than a failure, so there is nothing for the user to do:
     * "another member is now in charge" needs no button. `R8` requires a next step for *failures*,
     * and this is the explicit, closed list of exceptions — not an escape hatch.
     */
    fun isInformational(notice: NoticeCode): Boolean = when (notice) {
        NoticeCode.NONE, NoticeCode.HOST_LEFT -> true
        else -> false
    }

    /** Notices that mean "this stream/title is gone, find another": used by the player UI. */
    fun requiresAnotherSource(notice: NoticeCode): Boolean =
        actionHintFor(notice) == ActionHint.CHOOSE_ANOTHER_SOURCE
}

package com.cinemesh.app.data

import com.cinemesh.core.model.CrockfordBase32
import com.cinemesh.core.model.DeviceId
import com.cinemesh.core.model.GroupId
import com.cinemesh.core.model.PairingMethod
import com.cinemesh.core.model.toLowerHex
import com.cinemesh.core.pairing.PeerRecord
import com.cinemesh.core.proto.DevicePermissions
import java.io.File

/**
 * The trust set on disk.
 *
 * A tab-separated file rather than the library database: the trust set is at most `MAX_PEERS` rows,
 * it is read once at start-up, and a schema for sixteen rows would be more machinery than it is
 * worth. The tombstone fields are kept for every row, including revoked ones, because a late grant
 * has to be refused for as long as the row exists (contract section 6.4).
 */
class PeerStore(private val file: File) {

    fun read(): List<PeerRecord> {
        if (!file.exists()) return emptyList()
        return file.readLines(Charsets.UTF_8)
            .mapNotNull { line -> runCatching { parse(line) }.getOrNull() }
    }

    fun write(records: Collection<PeerRecord>) {
        file.parentFile?.mkdirs()
        // Written beside and renamed, so a kill mid-write cannot leave a half-written trust set
        // that reads as "everyone untrusted".
        val staging = File(file.parentFile, file.name + ".tmp")
        staging.writeText(records.joinToString("\n") { format(it) } + "\n", Charsets.UTF_8)
        if (!staging.renameTo(file)) {
            file.writeText(staging.readText(Charsets.UTF_8), Charsets.UTF_8)
            staging.delete()
        }
    }

    private fun format(record: PeerRecord): String = listOf(
        record.deviceId.value,
        record.displayName.replace('\t', ' '),
        record.identityPublicKey.toLowerHex(),
        record.tlsPin.toLowerHex(),
        record.trustedEpochMs.toString(),
        (record.revokedEpochMs ?: -1L).toString(),
        record.groupId?.value ?: "-",
        record.addedVia.wire.toString(),
        record.lastSeenEpochMs.toString(),
        record.addresses.joinToString(",") { it.replace(',', ';') }.ifEmpty { "-" },
    ).joinToString("\t")

    private fun parse(line: String): PeerRecord? {
        if (line.isBlank()) return null
        val parts = line.split('\t')
        if (parts.size < 9) return null
        val groupText = parts[6]
        return PeerRecord(
            deviceId = DeviceId.parse(parts[0]),
            displayName = parts[1],
            identityPublicKey = parts[2].fromLowerHex(),
            tlsPin = parts[3].fromLowerHex(),
            trustedEpochMs = parts[4].toLong(),
            revokedEpochMs = parts[5].toLong().takeIf { it >= 0 },
            groupId = if (groupText == "-") null else GroupId.parse(groupText),
            addedVia = PairingMethod.fromWire(parts[7].toIntOrNull() ?: 0),
            permissions = DevicePermissions(),
            lastSeenEpochMs = parts[8].toLongOrNull() ?: 0L,
            addresses = parts.getOrNull(9)?.takeIf { it != "-" }?.split(',')?.map { it.replace(';', ',') }
                ?: emptyList(),
        )
    }

    private fun String.fromLowerHex(): ByteArray {
        require(length % 2 == 0) { "a hex string has an even length" }
        return ByteArray(length / 2) { index ->
            val high = Character.digit(this[index * 2], 16)
            val low = Character.digit(this[index * 2 + 1], 16)
            require(high >= 0 && low >= 0) { "not hex" }
            ((high shl 4) or low).toByte()
        }
    }

    /** The group this phone believes it is in, taken from its own most recent trust row. */
    fun groupIdFrom(records: Collection<PeerRecord>): GroupId? =
        records.maxByOrNull { it.trustedEpochMs }?.groupId

    /** A helper for the join screen: the raw bytes behind a ticket's join secret id. */
    fun secretBytes(secretId: String): ByteArray = CrockfordBase32.decode(secretId)
}

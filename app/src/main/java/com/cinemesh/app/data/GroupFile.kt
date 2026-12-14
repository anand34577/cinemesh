package com.cinemesh.app.data

import com.cinemesh.core.model.GroupId
import java.io.File

/**
 * The group this phone is in, remembered across launches.
 *
 * A group id has to survive a restart on its own: the trust set is empty until somebody joins, so
 * deriving the group from peer rows means the host silently drops out of the group it is
 * advertising, and hands out a different code next launch.
 *
 * The role is remembered with it because closing the app is not leaving the group, and the two roles
 * come back differently: a host has to put its listeners and its advertisement back up, a member has
 * to dial the phone that admitted it. Guessing from the trust set would be wrong for the first phone
 * in a group that has just been started.
 */
data class SavedGroup(
    val groupId: GroupId,
    val role: GroupRole,
    /** The phone that admitted this one, so a member knows who to dial after a restart. */
    val hostDeviceId: String? = null,
)

/** Which part this phone plays in its group. */
enum class GroupRole {
    /** Started the group: it listens, advertises and hands out codes. */
    HOST,

    /** Was admitted by the host: it dials, and still serves whatever it shares. */
    MEMBER,
}

class GroupFile(private val file: File) {

    fun read(): SavedGroup? = runCatching {
        val lines = file.readText(Charsets.UTF_8).lines().map { it.trim() }
        val groupId = lines.firstOrNull()
            ?.takeIf { it.length == GroupId.LENGTH }
            ?.let(GroupId::parse)
            ?: return null
        SavedGroup(
            groupId = groupId,
            // A file written before this line existed says nothing about the role, and a member is
            // the safe reading: it puts no listener up on a phone that may not have been the host.
            role = if (lines.getOrNull(1) == ROLE_HOST) GroupRole.HOST else GroupRole.MEMBER,
            hostDeviceId = lines.getOrNull(2)?.takeIf { it.isNotBlank() },
        )
    }.getOrNull()

    fun write(group: SavedGroup?) {
        if (group == null) {
            file.delete()
            return
        }
        file.parentFile?.mkdirs()
        val role = if (group.role == GroupRole.HOST) ROLE_HOST else ROLE_MEMBER
        file.writeText(
            listOf(group.groupId.value, role, group.hostDeviceId.orEmpty()).joinToString("\n"),
            Charsets.UTF_8,
        )
    }

    private companion object {
        const val ROLE_HOST = "host"
        const val ROLE_MEMBER = "member"
    }
}

/** The battery percentage, or null when the platform will not say. */
object BatteryMeter {

    fun read(context: android.content.Context): Int? = runCatching {
        val manager = context.getSystemService(android.content.Context.BATTERY_SERVICE)
            as android.os.BatteryManager
        val percent = manager.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        percent.takeIf { it in 0..100 }
    }.getOrNull()

    /** True while the phone is on power, which is what suppresses the low-battery stop. */
    fun charging(context: android.content.Context): Boolean = runCatching {
        val manager = context.getSystemService(android.content.Context.BATTERY_SERVICE)
            as android.os.BatteryManager
        manager.isCharging
    }.getOrDefault(false)
}

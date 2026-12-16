package dk.azp.jellybook.data.progress

import dk.azp.jellybook.data.local.LocalProgress
import dk.azp.jellybook.data.model.PartPosition
import dk.azp.jellybook.data.model.RemoteProgress
import kotlin.math.abs

/**
 * Whether a position this device has not synced yet can simply be pushed, or the user has to choose between it and the
 * server's. Pure, so the rules can be tested on their own.
 *
 * The device remembers where it last knew the server to be ([LocalProgress.serverPositionMs]). The server counts as
 * changed by someone else only when it moved away from that and from everything this device itself listened to since.
 */
object Checkpoints {

    const val TOLERANCE_MS = 5_000L
    const val MIN_AUDIOBOOK_RESUME_MS = 5 * 60_000L
    const val MAX_AUDIOBOOK_RESUME_MS = 5 * 60_000L

    fun canPush(local: LocalProgress, remote: RemoteProgress?, durationMs: Long): Boolean =
        remote == null ||
                serverUnchanged(local, remote, durationMs) ||
                near(remote.effectivePositionMs(durationMs), local.positionMs) ||
                withinOwnListening(local, remote) ||
                stillOverruled(local, remote, durationMs)

    /**
     * True when the server still holds what this device last wrote. Jellyfin rounds audiobook positions inside the first
     * minutes to zero and marks an item played near its end, so those two cases count as unchanged as well.
     */
    fun serverUnchanged(local: LocalProgress, remote: RemoteProgress, durationMs: Long): Boolean {
        val known = local.serverPositionMs ?: return false
        val remotePosition = remote.positionMs
        val roundedToStart = remotePosition == 0L && !remote.played && known < MIN_AUDIOBOOK_RESUME_MS
        val markedPlayed = remote.played && (durationMs <= 0 || durationMs - known < MAX_AUDIOBOOK_RESUME_MS || local.finished)
        return near(remotePosition, known) || roundedToStart || markedPlayed
    }

    /**
     * True when the server's position lies between where this device last knew the server to be and where it is now:
     * this device's own listening. On a fading connection a progress report can reach the server while its reply never
     * comes back, so the server moves on without the device knowing. Listening elsewhere that stays inside the same stretch
     * is covered by this device's position anyway.
     */
    fun withinOwnListening(local: LocalProgress, remote: RemoteProgress): Boolean {
        val known = local.serverPositionMs ?: return false
        if (remote.played) return false
        val low = minOf(known, local.positionMs) - TOLERANCE_MS
        val high = maxOf(known, local.positionMs) + TOLERANCE_MS
        return remote.positionMs in low..high
    }

    /** True when the server still holds the position the user already chose to replace with this device's. */
    fun stillOverruled(local: LocalProgress, remote: RemoteProgress, durationMs: Long): Boolean {
        val overruled = local.overruledServerPositionMs ?: return false
        return near(remote.effectivePositionMs(durationMs), overruled)
    }

    /**
     * Where to stop a session left open on part [partIndex], given the book position [split] this device is pushing: the
     * part's end when the book has moved past it, the position itself inside it, and its start when the book went back
     * before it.
     */
    fun closingPositionMs(partIndex: Int, partDurationMs: Long, split: PartPosition, finished: Boolean): Long = when {
        finished || partIndex < split.partIndex -> partDurationMs
        partIndex == split.partIndex -> split.offsetMs
        else -> 0L
    }

    fun near(a: Long, b: Long): Boolean = abs(a - b) <= TOLERANCE_MS
}

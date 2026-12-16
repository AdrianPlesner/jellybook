package dk.azp.jellybook.data.progress

import dk.azp.jellybook.data.local.LocalProgress
import dk.azp.jellybook.data.model.RemoteProgress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckpointsTest {

    private val duration = 15 * MINUTE

    @Test
    fun anUntouchedServerIsPushedOver() {
        assertTrue(Checkpoints.canPush(local(position = 7 * MINUTE, known = 6 * MINUTE), remote(6 * MINUTE), duration))
    }

    @Test
    fun aServerWithNoPositionIsPushedOver() {
        assertTrue(Checkpoints.canPush(local(position = 7 * MINUTE, known = null), remote = null, durationMs = duration))
    }

    /** The basement: a heartbeat reached the server but its reply did not, then listening went on offline. */
    @Test
    fun aReportWhoseReplyWasLostIsNotAConflict() {
        val local = local(position = 7 * MINUTE + 26 * SECOND, known = 6 * MINUTE + 20 * SECOND)

        assertTrue(Checkpoints.canPush(local, remote(6 * MINUTE + 50 * SECOND), duration))
    }

    @Test
    fun listeningElsewherePastThisDeviceIsAConflict() {
        val local = local(position = 7 * MINUTE, known = 6 * MINUTE)

        assertFalse(Checkpoints.canPush(local, remote(9 * MINUTE), duration))
    }

    @Test
    fun rewindingElsewhereIsAConflict() {
        val local = local(position = 7 * MINUTE, known = 6 * MINUTE)

        assertFalse(Checkpoints.canPush(local, remote(2 * MINUTE), duration))
    }

    @Test
    fun withoutAKnownServerPositionOnlyClosePositionsAgree() {
        val local = local(position = 7 * MINUTE, known = null)

        assertTrue(Checkpoints.canPush(local, remote(7 * MINUTE + 3 * SECOND), duration))
        assertFalse(Checkpoints.canPush(local, remote(6 * MINUTE + 30 * SECOND), duration))
    }

    @Test
    fun aBookMarkedPlayedElsewhereIsNotOwnListening() {
        val local = local(position = 7 * MINUTE, known = 6 * MINUTE)

        assertFalse(Checkpoints.withinOwnListening(local, RemoteProgress(0, played = true, lastPlayedEpochMs = null)))
        assertFalse(Checkpoints.canPush(local, RemoteProgress(0, played = true, lastPlayedEpochMs = null), duration))
    }

    @Test
    fun jellyfinRoundingEarlyPositionsToTheStartCountsAsUnchanged() {
        val local = local(position = 4 * MINUTE, known = 2 * MINUTE)

        assertTrue(Checkpoints.serverUnchanged(local, remote(0), duration))
    }

    /** Keeping this device's position records the server's as known, so the next sync must not ask again. */
    @Test
    fun aServerPositionOverruledByTheUserIsPushedOver() {
        val afterChoosing = local(position = 7 * MINUTE, known = 9 * MINUTE)

        assertTrue(Checkpoints.canPush(afterChoosing, remote(9 * MINUTE), duration))
    }

    private fun remote(positionMs: Long) = RemoteProgress(positionMs, played = false, lastPlayedEpochMs = null)

    private fun local(position: Long, known: Long?) = LocalProgress(
        itemId = "book",
        title = "Book",
        positionMs = position,
        durationMs = duration,
        updatedAtEpochMs = 0,
        pendingSync = true,
        serverPositionMs = known,
    )

    private companion object {
        const val SECOND = 1_000L
        const val MINUTE = 60 * SECOND
    }
}

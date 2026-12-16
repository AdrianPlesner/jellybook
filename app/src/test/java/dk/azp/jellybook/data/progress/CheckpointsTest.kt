package dk.azp.jellybook.data.progress

import dk.azp.jellybook.data.local.LocalProgress
import dk.azp.jellybook.data.model.PartPosition
import dk.azp.jellybook.data.model.RemoteProgress
import org.junit.Assert.assertEquals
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

    /** The user kept this device's 7:00 over the server's 9:00 while offline; the next sync pushes without asking. */
    @Test
    fun aServerStillAtTheOverruledPositionIsPushedOver() {
        val afterChoosing = local(position = 7 * MINUTE, known = 6 * MINUTE, overruled = 9 * MINUTE)

        assertTrue(Checkpoints.canPush(afterChoosing, remote(9 * MINUTE), duration))
    }

    @Test
    fun listeningOnAfterChoosingStillPushesOverTheOverruledPosition() {
        val listenedOn = local(position = 7 * MINUTE + 40 * SECOND, known = 6 * MINUTE, overruled = 9 * MINUTE)

        assertTrue(Checkpoints.canPush(listenedOn, remote(9 * MINUTE), duration))
        // A report from that listening that reached the server with its reply lost is still this device's own.
        assertTrue(Checkpoints.canPush(listenedOn, remote(7 * MINUTE + 20 * SECOND), duration))
    }

    /** The answer covered the server's 9:00 only; the server moving again before the push lands is a new conflict. */
    @Test
    fun theServerMovingAfterTheAnswerAsksAgain() {
        val afterChoosing = local(position = 7 * MINUTE, known = 6 * MINUTE, overruled = 9 * MINUTE)

        assertFalse(Checkpoints.canPush(afterChoosing, remote(8 * MINUTE), duration))
        assertFalse(Checkpoints.canPush(afterChoosing, remote(11 * MINUTE), duration))
    }

    /** Once the kept position reached the server, the answer is used up and the next difference asks as usual. */
    @Test
    fun aLaterConflictAfterTheAnswerSyncedAsks() {
        val synced = local(position = 8 * MINUTE, known = 7 * MINUTE)

        assertFalse(Checkpoints.canPush(synced, remote(9 * MINUTE), duration))
    }

    /** A session left open on the 3rd of five 3-minute parts, closed while the device pushes 7:30 (the 3rd part, 1:30 in). */
    @Test
    fun anOpenSessionIsClosedAtTheDevicesPositionInItsPart() {
        val split = PartPosition(partIndex = 2, offsetMs = 90 * SECOND)
        val part = 3 * MINUTE

        assertEquals(90 * SECOND, Checkpoints.closingPositionMs(2, part, split, finished = false))
        assertEquals(part, Checkpoints.closingPositionMs(1, part, split, finished = false))
        assertEquals(0L, Checkpoints.closingPositionMs(3, part, split, finished = false))
        assertEquals(part, Checkpoints.closingPositionMs(3, part, split, finished = true))
    }

    private fun remote(positionMs: Long) = RemoteProgress(positionMs, played = false, lastPlayedEpochMs = null)

    private fun local(position: Long, known: Long?, overruled: Long? = null) = LocalProgress(
        itemId = "book",
        title = "Book",
        positionMs = position,
        durationMs = duration,
        updatedAtEpochMs = 0,
        pendingSync = true,
        serverPositionMs = known,
        overruledServerPositionMs = overruled,
    )

    private companion object {
        const val SECOND = 1_000L
        const val MINUTE = 60 * SECOND
    }
}

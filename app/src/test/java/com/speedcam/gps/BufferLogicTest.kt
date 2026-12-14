package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tester för dashcam-bufferten: 2 min rullande, låsning +10 s, manuell REC. */
class BufferLogicTest {

    private fun record(
        uri: String,
        createdAtMs: Long,
        locked: Boolean = false,
        bufferOwned: Boolean = true,
    ) = SegmentRecord(uri, 1_000L, createdAtMs, locked, bufferOwned)

    @Test fun manualRecIsNeverStoppedByIncident() {
        assertEquals(
            BufferLogic.IncidentAction.LOCK_ONLY,
            BufferLogic.incidentAction(BufferLogic.SessionKind.MANUAL),
        )
        assertFalse(BufferLogic.incidentMayStopRecording(BufferLogic.SessionKind.MANUAL))
    }

    @Test fun bufferIncidentSavesPlusTenSecondsAndContinues() {
        assertEquals(
            BufferLogic.IncidentAction.SAVE_BUFFER_PLUS_10S,
            BufferLogic.incidentAction(BufferLogic.SessionKind.BUFFER),
        )
        assertFalse(BufferLogic.incidentMayStopRecording(BufferLogic.SessionKind.BUFFER))
        assertEquals(10_000L, BufferLogic.POST_EVENT_MS)
        assertEquals(120_000L, BufferLogic.BUFFER_MS)
    }

    @Test fun autostartIncidentStillStopsAfterTenSeconds() {
        assertTrue(BufferLogic.incidentMayStopRecording(BufferLogic.SessionKind.AUTOSTART))
        assertEquals(
            BufferLogic.IncidentAction.EXTEND_PARKING,
            BufferLogic.incidentAction(BufferLogic.SessionKind.PARKING),
        )
    }

    @Test fun expiredBufferSegmentsAreDeletedAfterTwoMinutes() {
        val now = 1_000_000L
        val records = listOf(
            record("old", now - 121_000L),
            record("edge", now - 120_000L),
            record("fresh", now - 30_000L),
            record("just-now", now),
        )
        assertEquals(listOf("old", "edge"), BufferLogic.expiredBufferUris(records, now))
    }

    @Test fun lockedAndNonBufferFilesAreNeverExpired() {
        val now = 1_000_000L
        val records = listOf(
            record("locked-old", now - 600_000L, locked = true),
            record("manual-old", now - 600_000L, bufferOwned = false),
            record("unknown-time", 0L),
        )
        assertTrue(BufferLogic.expiredBufferUris(records, now).isEmpty())
    }

    @Test fun eventLocksUpToTwoMinutesBefore() {
        val event = 1_000_000L
        val records = listOf(
            record("too-old", event - 121_000L),
            record("in-window", event - 119_000L),
            record("recent", event - 5_000L),
            record("already-locked", event - 60_000L, locked = true),
            record("manual", event - 60_000L, bufferOwned = false),
        )
        assertEquals(
            listOf("in-window", "recent"),
            BufferLogic.bufferUrisToLock(records, event),
        )
    }

    @Test fun savedBufferSurvivesExpiry() {
        // Efter låsning vid händelse får segmenten aldrig raderas av bufferten.
        val event = 1_000_000L
        val before = listOf(record("a", event - 90_000L), record("b", event - 30_000L))
        val toLock = BufferLogic.bufferUrisToLock(before, event).toSet()
        val after = before.map { if (it.uri in toLock) it.copy(locked = true) else it }
        assertTrue(BufferLogic.expiredBufferUris(after, event + 600_000L).isEmpty())
    }

    @Test fun invalidBufferWindowDeletesNothing() {
        val records = listOf(record("old", 1L))
        assertTrue(BufferLogic.expiredBufferUris(records, 1_000_000L, bufferMs = 0L).isEmpty())
        assertTrue(BufferLogic.bufferUrisToLock(records, 1_000_000L, bufferMs = -1L).isEmpty())
    }
}

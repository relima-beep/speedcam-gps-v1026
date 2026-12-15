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

    // ---- Uppskjuten HUD-export (v10.32) ----

    @Test fun unlockedBufferSegmentIsNotExportedImmediately() {
        // Olåst buffertsegment: exporten skjuts upp, segmentet kan hinna
        // raderas efter 2 min utan att någonsin ha omkodats.
        assertTrue(BufferLogic.shouldDeferExport(bufferOwned = true, locked = false))
    }

    @Test fun lockedAndNonBufferSegmentsExportImmediately() {
        // Låst buffertklipp (SPARA/ryck) får allt inbränt direkt, och
        // manuell/autostart/parkering utan buffert påverkas inte alls.
        assertFalse(BufferLogic.shouldDeferExport(bufferOwned = true, locked = true))
        assertFalse(BufferLogic.shouldDeferExport(bufferOwned = false, locked = false))
        assertFalse(BufferLogic.shouldDeferExport(bufferOwned = false, locked = true))
    }

    @Test fun lockedPendingSegmentIsExportedExactlyOnce() {
        val pending = listOf(
            BufferLogic.PendingBufferSegment("a", 900_000L),
            BufferLogic.PendingBufferSegment("b", 930_000L),
            BufferLogic.PendingBufferSegment("a", 900_000L), // dubblettpost
        )
        val released = BufferLogic.pendingToExportOnLock(pending, setOf("a"))
        assertEquals(listOf("a"), released.map { it.uri })
        // Olåsta väntande segment släpps inte av någon annans låsning.
        assertTrue(BufferLogic.pendingToExportOnLock(pending, setOf("z")).isEmpty())
        assertTrue(BufferLogic.pendingToExportOnLock(pending, emptySet()).isEmpty())
    }

    @Test fun allLensesShareTheSameDeferredExportRule() {
        // Alla linser: huvud + ultravid + tele + front för samma segment
        // väntar var för sig och släpps alla när fönstret låses.
        val t = 950_000L
        val pending = listOf("main", "ultrawide", "tele", "front")
            .map { BufferLogic.PendingBufferSegment(it, t) }
        val locked = BufferLogic.bufferUrisToLock(
            pending.map { record(it.uri, it.createdAtMs) }, eventMs = t + 5_000L,
        ).toSet()
        assertEquals(
            listOf("main", "ultrawide", "tele", "front"),
            BufferLogic.pendingToExportOnLock(pending, locked).map { it.uri },
        )
    }

    @Test fun expiredPendingSegmentIsDiscardedWithoutExport() {
        val now = 1_000_000L
        val pending = listOf(
            BufferLogic.PendingBufferSegment("old", now - 121_000L),
            BufferLogic.PendingBufferSegment("edge", now - 120_000L),
            BufferLogic.PendingBufferSegment("fresh", now - 30_000L),
        )
        assertEquals(
            listOf("old", "edge"),
            BufferLogic.pendingExpired(pending, now).map { it.uri },
        )
        // Samma segment raderas som filer av buffertregeln – aldrig exporterade.
        val records = pending.map { record(it.uri, it.createdAtMs) }
        assertEquals(
            listOf("old", "edge"),
            BufferLogic.expiredBufferUris(records, now),
        )
    }

    @Test fun sessionStopKeepsOnlyInWindowPendingSegments() {
        val now = 1_000_000L
        val pending = listOf(
            BufferLogic.PendingBufferSegment("expired", now - 180_000L),
            BufferLogic.PendingBufferSegment("in-window", now - 60_000L),
            BufferLogic.PendingBufferSegment("just-now", now),
            BufferLogic.PendingBufferSegment("unknown-time", 0L),
        )
        assertEquals(
            listOf("in-window", "just-now", "unknown-time"),
            BufferLogic.pendingToKeepOnSessionStop(pending, now).map { it.uri },
        )
    }

    @Test fun exportCopyInheritsSegmentTimeAndBufferOwnership() {
        // Exporten blev klar långt efter segmentet (och efter buffertstopp):
        // kopian ärver ändå segmentets tid/ägande och raderas med originalet.
        val segmentEnd = 800_000L
        val copy = BufferLogic.exportCopyRecord(
            copyUri = "copy", sizeBytes = 5_000L,
            sourceCreatedAtMs = segmentEnd, locked = false, bufferOwned = true,
        )
        assertEquals(segmentEnd, copy.createdAtMs)
        assertTrue(copy.bufferOwned)
        assertFalse(copy.locked)
        // 2 min efter segmentet är kopian utgången, trots sen export.
        assertEquals(
            listOf("copy"),
            BufferLogic.expiredBufferUris(listOf(copy), segmentEnd + 121_000L),
        )
    }

    @Test fun lockedExportCopyIsNeverExpired() {
        val copy = BufferLogic.exportCopyRecord(
            copyUri = "locked-copy", sizeBytes = -1L,
            sourceCreatedAtMs = 100_000L, locked = true, bufferOwned = true,
        )
        assertEquals(0L, copy.sizeBytes)
        assertTrue(
            BufferLogic.expiredBufferUris(listOf(copy), 100_000L + 3_600_000L).isEmpty()
        )
    }
}

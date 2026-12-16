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

    // ---- v10.38: städning får inte använda kortare fönster (fynd 5) ----

    @Test fun cleanupNeverUsesShorterWindowThanSession() {
        // Pro-session med 5-minutersbuffert autostoppas; segmentet är
        // 4 minuter gammalt. Profilbyte/Pro av ger aktuellt fönster
        // 2 min – segmentet får ändå inte raderas i efterhand.
        val now = 1_000_000L
        val proSegment = SegmentRecord(
            uri = "pro", sizeBytes = 1_000L, createdAtMs = now - 240_000L,
            locked = false, bufferOwned = true, bufferWindowMs = 300_000L,
        )
        assertTrue(
            BufferLogic.expiredBufferUris(
                listOf(proSegment), now, bufferMs = 120_000L).isEmpty())
        // Efter sessionens eget fönster raderas det som vanligt.
        assertEquals(
            listOf("pro"),
            BufferLogic.expiredBufferUris(
                listOf(proSegment), now + 61_000L, bufferMs = 120_000L),
        )
        // Äldre poster utan eget fönster använder aktuellt fönster.
        val legacy = record("legacy", now - 240_000L)
        assertEquals(
            listOf("legacy"),
            BufferLogic.expiredBufferUris(
                listOf(legacy), now, bufferMs = 120_000L),
        )
        // Längre aktuellt fönster behåller längre, som förut.
        val freeSegment = SegmentRecord(
            uri = "free", sizeBytes = 1_000L, createdAtMs = now - 240_000L,
            locked = false, bufferOwned = true, bufferWindowMs = 120_000L,
        )
        assertTrue(
            BufferLogic.expiredBufferUris(
                listOf(freeSegment), now, bufferMs = 300_000L).isEmpty())
    }

    @Test fun cleanupProtectsSourcesWaitingForExport() {
        // Källor som köar för/pågår i HUD-export raderas aldrig av
        // städningen, oavsett fönster.
        val now = 1_000_000L
        val queued = record("queued", now - 600_000L)
        val other = record("other", now - 600_000L)
        assertEquals(
            listOf("other"),
            BufferLogic.expiredBufferUris(
                listOf(queued, other), now, bufferMs = 120_000L,
                protectedUris = setOf("queued")),
        )
    }

    @Test fun pendingAndCopyInheritSessionWindow() {
        val now = 1_000_000L
        val pending = BufferLogic.PendingBufferSegment(
            uri = "pending", createdAtMs = now - 240_000L,
            bufferWindowMs = 300_000L,
        )
        assertTrue(
            BufferLogic.pendingExpired(listOf(pending), now, 120_000L).isEmpty())
        assertEquals(
            listOf(pending),
            BufferLogic.pendingExpired(listOf(pending), now + 61_000L, 120_000L),
        )
        // Behålls vid sessionsslut inom sessionens fönster.
        assertEquals(
            listOf(pending),
            BufferLogic.pendingToKeepOnSessionStop(listOf(pending), now, 120_000L),
        )
        // Exportkopian ärver fönstret: städningen i exportcallbacken
        // raderar den inte direkt trots kortare aktuellt fönster.
        val copy = BufferLogic.exportCopyRecord(
            copyUri = "copy", sizeBytes = 1_000L,
            sourceCreatedAtMs = now - 240_000L, locked = false,
            bufferOwned = true, bufferWindowMs = 300_000L,
        )
        assertEquals(300_000L, copy.bufferWindowMs)
        assertTrue(
            BufferLogic.expiredBufferUris(
                listOf(copy), now, bufferMs = 120_000L).isEmpty())
    }

    @Test
    fun segmentLengthIsSixtySeconds() {
        // v10.41: 60 s-segment (var 30 s) ger hälften så många filer.
        assertEquals(60_000L, BufferLogic.SEGMENT_MS)
    }
}

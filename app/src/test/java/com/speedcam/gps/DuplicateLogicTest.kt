package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dubblettskydd v10.42: en inspelning = max original + HUD-kopia. */
class DuplicateLogicTest {

    private fun row(
        uri: String,
        name: String = "SpeedCam_PARKERING_1797461048779.mp4",
        size: Long = 37_400_000L,
        duration: Long = 30_000L,
        added: Long = 1_797_461_048L,
        path: String = "Movies/SpeedCamGPS",
    ) = DuplicateLogic.MediaVideoRow(uri, name, size, duration, added, path)

    @Test
    fun `tre identiska original - registrerade behalls, tva stadas`() {
        val rows = listOf(
            row("content://v/1", added = 100),
            row("content://v/2", added = 100),
            row("content://v/3", added = 160),
        )
        val toDelete = DuplicateLogic.duplicatesToDelete(
            rows, registeredUris = setOf("content://v/1"), lockedUris = emptySet())
        assertEquals(setOf("content://v/2", "content://v/3"), toDelete.toSet())
    }

    @Test
    fun `last post behalls alltid och raderas aldrig`() {
        val rows = listOf(row("content://v/1", added = 100), row("content://v/2", added = 200))
        val toDelete = DuplicateLogic.duplicatesToDelete(
            rows, registeredUris = setOf("content://v/1", "content://v/2"),
            lockedUris = setOf("content://v/2"))
        assertEquals(listOf("content://v/1"), toDelete)
    }

    @Test
    fun `flera lasta i samma grupp - ingen rors`() {
        val rows = listOf(row("content://v/1"), row("content://v/2"), row("content://v/3"))
        val toDelete = DuplicateLogic.duplicatesToDelete(
            rows, registeredUris = emptySet(),
            lockedUris = setOf("content://v/1", "content://v/2"))
        assertTrue(toDelete.isEmpty())
    }

    @Test
    fun `bevisklippskopior i Download rors aldrig`() {
        val rows = listOf(
            row("content://v/1"),
            row("content://d/1", path = "Download/SpeedCamGPS/Bevis/2026-12-16_234500-000"),
            row("content://d/2", path = "Download/SpeedCamGPS/Bevis/2026-12-16_234600-000"),
        )
        val toDelete = DuplicateLogic.duplicatesToDelete(
            rows, registeredUris = setOf("content://v/1"), lockedUris = emptySet())
        assertTrue(toDelete.isEmpty())
    }

    @Test
    fun `olika storlek eller langd ar ingen dubblett`() {
        val rows = listOf(
            row("content://v/1"),
            row("content://v/2", size = 37_400_001L),
            row("content://v/3", duration = 31_000L),
            row("content://v/4", name = "SpeedCam_PARKERING_1797461078779.mp4"),
        )
        assertTrue(
            DuplicateLogic.duplicatesToDelete(rows, emptySet(), emptySet()).isEmpty())
    }

    @Test
    fun `okand storlek och frammande filer stadas aldrig`() {
        val rows = listOf(
            row("content://v/1", size = 0L),
            row("content://v/2", size = 0L),
            row("content://v/3", name = "Semester.mp4"),
            row("content://v/4", name = "Semester.mp4"),
            row("content://v/5", path = "Movies/AnnanApp"),
            row("content://v/6", path = "Movies/AnnanApp"),
        )
        assertTrue(
            DuplicateLogic.duplicatesToDelete(rows, emptySet(), emptySet()).isEmpty())
    }

    @Test
    fun `utan registrering behalls aldsta posten`() {
        val rows = listOf(row("content://v/9", added = 300), row("content://v/8", added = 200))
        assertEquals(
            listOf("content://v/9"),
            DuplicateLogic.duplicatesToDelete(rows, emptySet(), emptySet()))
    }

    @Test
    fun `dedupeRecords slar ihop samma uri utan att tappa las`() {
        val records = listOf(
            SegmentRecord("content://v/1", 100L, 5_000L, locked = false,
                bufferOwned = true, bufferWindowMs = 120_000L),
            SegmentRecord("content://v/2", 200L, 6_000L, locked = false),
            SegmentRecord("content://v/1", 0L, 4_000L, locked = true,
                bufferOwned = false, bufferWindowMs = 300_000L),
        )
        val deduped = DuplicateLogic.dedupeRecords(records)
        assertEquals(2, deduped.size)
        val merged = deduped.first { it.uri == "content://v/1" }
        assertEquals(100L, merged.sizeBytes)
        assertEquals(4_000L, merged.createdAtMs)
        assertTrue(merged.locked)
        assertTrue(merged.bufferOwned)
        assertEquals(300_000L, merged.bufferWindowMs)
    }
}

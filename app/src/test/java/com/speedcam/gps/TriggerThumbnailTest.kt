package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Startorsak, exportbeslut per startorsak, miniatyrer och filmlistmärkning (v10.29). */
class TriggerThumbnailTest {

    // --- Startorsak ---

    @Test
    fun trigger_fromFlags() {
        assertEquals(RecordingTrigger.MANUAL, TriggerLogic.fromFlags(autoStarted = false, parkingEvent = false))
        assertEquals(RecordingTrigger.AUTOSTART, TriggerLogic.fromFlags(autoStarted = true, parkingEvent = false))
        assertEquals(RecordingTrigger.PARKING, TriggerLogic.fromFlags(autoStarted = false, parkingEvent = true))
        // Parkering väger tyngst om båda flaggorna råkar vara satta.
        assertEquals(RecordingTrigger.PARKING, TriggerLogic.fromFlags(autoStarted = true, parkingEvent = true))
    }

    @Test
    fun trigger_incidentUpgradesExceptParking() {
        assertEquals(RecordingTrigger.INCIDENT, TriggerLogic.upgradedForIncident(RecordingTrigger.MANUAL))
        assertEquals(RecordingTrigger.INCIDENT, TriggerLogic.upgradedForIncident(RecordingTrigger.AUTOSTART))
        assertEquals(RecordingTrigger.INCIDENT, TriggerLogic.upgradedForIncident(RecordingTrigger.INCIDENT))
        // Parkeringsevent är redan sensorstartat och låst: behåll märkningen.
        assertEquals(RecordingTrigger.PARKING, TriggerLogic.upgradedForIncident(RecordingTrigger.PARKING))
    }

    @Test
    fun trigger_labelsAndFileTagsAreSwedishAndFilenameSafe() {
        assertEquals("MANUELL", RecordingTrigger.MANUAL.label)
        assertEquals("AUTOSTART", RecordingTrigger.AUTOSTART.label)
        assertEquals("PARKERING", RecordingTrigger.PARKING.label)
        assertEquals("INCIDENT", RecordingTrigger.INCIDENT.label)
        RecordingTrigger.entries.forEach { trigger ->
            assertTrue(trigger.fileTag.all { it.isLetterOrDigit() || it == '_' })
        }
    }

    // --- Exportbeslut: samma för alla startorsaker ---

    @Test
    fun export_sameDecisionForEveryTrigger() {
        RecordingTrigger.entries.forEach { trigger ->
            // HUD på (standard): alltid export/inbränning, oavsett startorsak.
            assertTrue(ExportLogic.shouldExport(burnHud = true, stabilizationOff = true, trigger = trigger))
            assertTrue(ExportLogic.shouldExport(burnHud = true, stabilizationOff = false, trigger = trigger))
            // HUD av men stabilisering på: export ändå.
            assertTrue(ExportLogic.shouldExport(burnHud = false, stabilizationOff = false, trigger = trigger))
            // Bara när användaren stängt av båda hoppas omkodning över –
            // lika för manuell, autostart, parkering och incident.
            assertFalse(ExportLogic.shouldExport(burnHud = false, stabilizationOff = true, trigger = trigger))
        }
    }

    @Test
    fun export_triggerDecisionMatchesPlainDecision() {
        for (burnHud in listOf(true, false)) {
            for (stabilizationOff in listOf(true, false)) {
                RecordingTrigger.entries.forEach { trigger ->
                    assertEquals(
                        ExportLogic.shouldExport(burnHud, stabilizationOff),
                        ExportLogic.shouldExport(burnHud, stabilizationOff, trigger),
                    )
                }
            }
        }
    }

    // --- Miniatyrer ---

    @Test
    fun thumbnail_cacheKeySeparatesUriAndSize() {
        val a = ThumbnailLogic.cacheKey("content://video/1", 192, 108)
        assertEquals(a, ThumbnailLogic.cacheKey("content://video/1", 192, 108))
        assertTrue(a != ThumbnailLogic.cacheKey("content://video/2", 192, 108))
        assertTrue(a != ThumbnailLogic.cacheKey("content://video/1", 96, 54))
        // Ogiltiga storlekar kläms till minst 1 px i stället för att krascha.
        assertEquals(
            ThumbnailLogic.cacheKey("content://video/1", 1, 1),
            ThumbnailLogic.cacheKey("content://video/1", 0, -5),
        )
    }

    @Test
    fun thumbnail_frameTime() {
        // Okänd/ogiltig längd: första bildrutan.
        assertEquals(0L, ThumbnailLogic.frameTimeUs(0L))
        assertEquals(0L, ThumbnailLogic.frameTimeUs(-1_000L))
        // Korta klipp: mitten, aldrig förbi slutet.
        assertEquals(250_000L, ThumbnailLogic.frameTimeUs(500L))
        assertEquals(500_000L, ThumbnailLogic.frameTimeUs(1_000L))
        // Längre klipp: en sekund in.
        assertEquals(1_000_000L, ThumbnailLogic.frameTimeUs(2_000L))
        assertEquals(1_000_000L, ThumbnailLogic.frameTimeUs(180_000L))
    }

    // --- Märkning i filmlistan ---

    @Test
    fun badge_lockedAndTriggerAndKind() {
        assertEquals(
            "🔒 LÅST · 🅿 PARKERING · ✓ HUD INBRÄND",
            VideoLabelLogic.badge("SpeedCam_EDITED_PARKERING_1700000000000.mp4", locked = true),
        )
        // Original märks alltid som utan HUD (v10.34) – aldrig tyst.
        assertEquals(
            "⚠ INCIDENT · ORIGINAL · UTAN HUD",
            VideoLabelLogic.badge("SpeedCam_INCIDENT_1700000000000.mp4", locked = false),
        )
        assertEquals(
            "▶ AUTOSTART · ✓ HUD INBRÄND",
            VideoLabelLogic.badge("SpeedCam_EDITED_AUTOSTART_1700000000000.mp4", locked = false),
        )
        assertEquals(
            "🤳 FRONT · ORIGINAL · UTAN HUD",
            VideoLabelLogic.badge("SpeedCam_SELFIE_MANUELL_1700000000000.mp4", locked = false),
        )
        assertEquals(
            "🔒 LÅST · ORIGINAL · UTAN HUD",
            VideoLabelLogic.badge("SpeedCam_1700000000000.mp4", locked = true),
        )
    }

    @Test
    fun badge_plainManualOriginalIsMarkedWithoutHud() {
        assertEquals(
            "ORIGINAL · UTAN HUD",
            VideoLabelLogic.badge("SpeedCam_MANUELL_1700000000000.mp4", locked = false),
        )
        assertEquals(
            "ORIGINAL · UTAN HUD",
            VideoLabelLogic.badge("SpeedCam_1700000000000.mp4", locked = false),
        )
        assertNull(VideoLabelLogic.badge("", locked = false))
    }

    @Test
    fun badge_caseInsensitive() {
        assertEquals(
            "🅿 PARKERING · ORIGINAL · UTAN HUD",
            VideoLabelLogic.badge("speedcam_parkering_1.mp4", locked = false),
        )
    }
}

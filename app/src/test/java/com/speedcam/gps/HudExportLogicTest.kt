package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HUD-inbränning på varje inspelningsväg (v10.34): beslutet exportera
 * direkt / vänta som buffert / ingen omkodning, sent avslutade
 * front-/extralinsfiler, ärlig märkning och exportomförsök.
 */
class HudExportLogicTest {

    private fun decide(
        burnHud: Boolean = true,
        stabilizationOff: Boolean = false,
        bufferOwned: Boolean = false,
        locked: Boolean = false,
        exportOnFinalize: Boolean = false,
        sessionEndedForSegment: Boolean = false,
    ) = HudExportLogic.decide(
        burnHud, stabilizationOff, bufferOwned, locked,
        exportOnFinalize, sessionEndedForSegment,
    )

    // --- Direkt export: alla vägar utom olåst buffert ---

    @Test
    fun manualAutostartParkingIncident_exportNow() {
        // Icke-buffert (manuell, autostart utan buffert, parkering,
        // incident) exporteras alltid direkt med HUD som standard.
        assertEquals(HudExportLogic.Decision.EXPORT_NOW, decide())
        assertEquals(HudExportLogic.Decision.EXPORT_NOW, decide(locked = true))
        assertEquals(
            HudExportLogic.Decision.EXPORT_NOW,
            decide(exportOnFinalize = true),
        )
    }

    @Test
    fun hudOnStabilizationOff_stillExportsForHud() {
        assertEquals(
            HudExportLogic.Decision.EXPORT_NOW,
            decide(burnHud = true, stabilizationOff = true),
        )
    }

    @Test
    fun hudOffStabilizationOn_exportsWithoutHud() {
        // Användarens eget val: omkodning för stabilisering, utan HUD.
        // Filen märks NOHUD så listan aldrig påstår HUD (se badge-tester).
        assertEquals(
            HudExportLogic.Decision.EXPORT_NOW,
            decide(burnHud = false, stabilizationOff = false),
        )
    }

    @Test
    fun hudAndStabilizationOff_noExportOnlyByUserChoice() {
        assertEquals(
            HudExportLogic.Decision.NO_EXPORT,
            decide(burnHud = false, stabilizationOff = true),
        )
        assertEquals(
            HudExportLogic.Decision.NO_EXPORT,
            decide(
                burnHud = false, stabilizationOff = true,
                bufferOwned = true, locked = true,
            ),
        )
    }

    // --- Buffert ---

    @Test
    fun unlockedBufferSegment_defers() {
        assertEquals(
            HudExportLogic.Decision.DEFER_BUFFER,
            decide(bufferOwned = true),
        )
    }

    @Test
    fun lockedBufferSegment_exportsNow() {
        // SPARA/ryck/STOPPA BUFFERT: låst buffert får HUD direkt.
        assertEquals(
            HudExportLogic.Decision.EXPORT_NOW,
            decide(bufferOwned = true, locked = true),
        )
    }

    @Test
    fun bufferSegmentAtSessionStop_exportsNow() {
        assertEquals(
            HudExportLogic.Decision.EXPORT_NOW,
            decide(bufferOwned = true, exportOnFinalize = true),
        )
    }

    @Test
    fun lateFrontOrExtraAfterSessionEnd_exportsNowNotDeferred() {
        // Regression v10.34: front/extralins som avslutas efter att
        // huvudlinsen slutat sessionen väntade förgäves som olåst
        // buffert och raderades utan HUD. Nu exporteras den direkt.
        assertEquals(
            HudExportLogic.Decision.EXPORT_NOW,
            decide(bufferOwned = true, sessionEndedForSegment = true),
        )
    }

    // --- Sent avslutade filer i låsfönstret ---

    @Test
    fun lateSegmentInLockWindow() {
        val event = 1_000_000L
        // Segment som startade 60 s före händelsen hör till fönstret.
        assertTrue(
            HudExportLogic.lateSegmentInLockWindow(
                bufferOwned = true, segmentStartedMs = event - 60_000L,
                lockEventMs = event,
            ),
        )
        // Äldsta möjliga: startade precis före fönstret (2 min + segment).
        assertTrue(
            HudExportLogic.lateSegmentInLockWindow(
                bufferOwned = true,
                segmentStartedMs = event - BufferLogic.BUFFER_MS - BufferLogic.SEGMENT_MS,
                lockEventMs = event,
            ),
        )
        // För gammalt, efter händelsen, icke-buffert och okända tider: nej.
        assertFalse(
            HudExportLogic.lateSegmentInLockWindow(
                bufferOwned = true,
                segmentStartedMs = event - BufferLogic.BUFFER_MS - BufferLogic.SEGMENT_MS - 1L,
                lockEventMs = event,
            ),
        )
        assertFalse(
            HudExportLogic.lateSegmentInLockWindow(
                bufferOwned = true, segmentStartedMs = event + 1L,
                lockEventMs = event,
            ),
        )
        assertFalse(
            HudExportLogic.lateSegmentInLockWindow(
                bufferOwned = false, segmentStartedMs = event - 60_000L,
                lockEventMs = event,
            ),
        )
        assertFalse(
            HudExportLogic.lateSegmentInLockWindow(
                bufferOwned = true, segmentStartedMs = 0L, lockEventMs = event,
            ),
        )
        assertFalse(
            HudExportLogic.lateSegmentInLockWindow(
                bufferOwned = true, segmentStartedMs = event - 60_000L,
                lockEventMs = 0L,
            ),
        )
    }

    @Test
    fun lateSegmentInLockWindow_proFiveMinuteWindow() {
        // Regression v10.36: med Pro-buffert 5 min ska sent avslutad
        // lins som startade 3 min före SPARA höra till låsfönstret.
        val event = 2_000_000L
        assertTrue(
            HudExportLogic.lateSegmentInLockWindow(
                bufferOwned = true, segmentStartedMs = event - 180_000L,
                lockEventMs = event, bufferMs = 300_000L,
            ),
        )
        // 200 s före ligger utanför 2-minutersfönstret + 60 s segment.
        assertFalse(
            HudExportLogic.lateSegmentInLockWindow(
                bufferOwned = true, segmentStartedMs = event - 200_000L,
                lockEventMs = event, bufferMs = 120_000L,
            ),
        )
    }

    // --- Incident låser alla linser + klara HUD-kopior ---

    @Test
    fun incidentLockWindow_coversAllLensesAndCopies() {
        val from = 500_000L
        val records = listOf(
            SegmentRecord("main-prev", 1L, from, locked = false, bufferOwned = false),
            SegmentRecord("front-prev", 1L, from + 1_000L, locked = false, bufferOwned = false),
            SegmentRecord("edited-copy", 1L, from + 2_000L, locked = false, bufferOwned = false),
            SegmentRecord("old", 1L, from - 1L, locked = false, bufferOwned = false),
            SegmentRecord("already", 1L, from + 3_000L, locked = true, bufferOwned = false),
        )
        assertEquals(
            listOf("main-prev", "front-prev", "edited-copy"),
            BufferLogic.urisToLockInWindow(records, from),
        )
        assertTrue(BufferLogic.urisToLockInWindow(records, 0L).isEmpty())
    }

    // --- Ärlig märkning ---

    @Test
    fun outputTag_saysHudOrNoHud() {
        assertEquals("MANUELL_HUD", HudExportLogic.outputTag("MANUELL", burnHud = true))
        assertEquals(
            "BUFFERT_INCIDENT_HUD",
            HudExportLogic.outputTag("BUFFERT_INCIDENT", burnHud = true),
        )
        assertEquals("MANUELL_NOHUD", HudExportLogic.outputTag("MANUELL", burnHud = false))
    }

    @Test
    fun badge_editedHudVsNoHudVsOriginalStates() {
        assertEquals(
            "✓ HUD INBRÄND",
            VideoLabelLogic.badge("SpeedCam_EDITED_MANUELL_HUD_1.mp4", locked = false),
        )
        assertEquals(
            "UTAN HUD",
            VideoLabelLogic.badge("SpeedCam_EDITED_MANUELL_NOHUD_1.mp4", locked = false),
        )
        assertEquals(
            "ORIGINAL · ⏳ HUD EXPORTERAS",
            VideoLabelLogic.badge(
                "SpeedCam_MANUELL_1.mp4", locked = false,
                hudState = HudExportLogic.HudState.EXPORTING,
            ),
        )
        assertEquals(
            "⏺ BUFFERT · ORIGINAL · HUD VID LÅS/SPARA",
            VideoLabelLogic.badge(
                "SpeedCam_BUFFERT_MANUELL_1.mp4", locked = false,
                hudState = HudExportLogic.HudState.DEFERRED_BUFFER,
            ),
        )
        assertEquals(
            "ORIGINAL · ⚠ HUD-EXPORT MISSLYCKADES",
            VideoLabelLogic.badge(
                "SpeedCam_MANUELL_1.mp4", locked = false,
                hudState = HudExportLogic.HudState.FAILED,
            ),
        )
    }

    // --- Exportomförsök och analyssteg ---

    @Test
    fun retryExport_onceAndOnlyForHud() {
        assertTrue(HudExportLogic.shouldRetryExport(burnHud = true, attempt = 0))
        assertFalse(HudExportLogic.shouldRetryExport(burnHud = true, attempt = 1))
        assertFalse(HudExportLogic.shouldRetryExport(burnHud = false, attempt = 0))
    }

    @Test
    fun analysisStep_capsFrameCount() {
        // Korta klipp: ursprungliga 33 ms.
        assertEquals(33_333L, HudExportLogic.analysisStepUs(10_000_000L))
        // 60 s buffertsegment: högst ~450 bildrutor.
        val step30 = HudExportLogic.analysisStepUs(30_000_000L)
        assertTrue(30_000_000L / step30 <= 450L)
        // 3 minuters segment: fortfarande högst ~450 bildrutor, så
        // HUD-exporten inte blockeras i minuter per lins.
        val step180 = HudExportLogic.analysisStepUs(180_000_000L)
        assertTrue(180_000_000L / step180 <= 450L)
        assertEquals(33_333L, HudExportLogic.analysisStepUs(0L))
        assertEquals(33_333L, HudExportLogic.analysisStepUs(-5L))
    }
}

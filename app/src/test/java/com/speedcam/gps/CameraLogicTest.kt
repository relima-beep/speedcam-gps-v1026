package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tester för v10.31-kamera: stabilisering, linsval, alla linser, kvalitet. */
class CameraLogicTest {

    private fun lens(
        id: String,
        logical: String = id,
        back: Boolean = true,
        physical: Boolean = false,
        mm: Float = 24f,
        ois: Boolean = false,
        eis: Boolean = false,
    ) = LensCandidate(id, logical, back, physical, mm, ois, eis)

    // --- Stabilisering ---

    @Test fun offModeDisablesEverything() {
        val result = StabilizationLogic.decide(StabilizationMode.OFF, listOf(0, 1), listOf(0, 1))
        assertFalse(result.eisOn); assertFalse(result.oisOn); assertEquals("av", result.label)
    }

    @Test fun hardwareModeEnablesSupportedModes() {
        val result = StabilizationLogic.decide(StabilizationMode.HARDWARE, listOf(0, 1), listOf(0, 1))
        assertTrue(result.eisOn); assertTrue(result.oisOn); assertEquals("OIS+EIS", result.label)
    }

    @Test fun hardwareDigitalAlsoEnablesHardware() {
        val result = StabilizationLogic.decide(StabilizationMode.HARDWARE_DIGITAL, listOf(0, 1), listOf(0))
        assertTrue(result.eisOn); assertFalse(result.oisOn); assertEquals("EIS", result.label)
    }

    @Test fun unsupportedLensReportsOffHonestly() {
        val result = StabilizationLogic.decide(StabilizationMode.HARDWARE, listOf(0), emptyList())
        assertFalse(result.anyOn); assertEquals("av", result.label)
    }

    @Test fun oisOnlyLabel() {
        val result = StabilizationLogic.decide(StabilizationMode.HARDWARE, emptyList(), listOf(1))
        assertEquals("OIS", result.label)
    }

    @Test fun digitalExportOnlyInHardwareDigitalMode() {
        assertTrue(StabilizationLogic.digitalExportEnabled(StabilizationMode.HARDWARE_DIGITAL))
        assertFalse(StabilizationLogic.digitalExportEnabled(StabilizationMode.HARDWARE))
        assertFalse(StabilizationLogic.digitalExportEnabled(StabilizationMode.OFF))
    }

    @Test fun stabilizationModeFromPrefFallsBack() {
        assertEquals(StabilizationMode.OFF, StabilizationMode.fromPref(0))
        assertEquals(StabilizationMode.HARDWARE, StabilizationMode.fromPref(1))
        assertEquals(StabilizationMode.HARDWARE_DIGITAL, StabilizationMode.fromPref(99))
        assertEquals(StabilizationMode.HARDWARE_DIGITAL, StabilizationMode.fromPref(-1))
    }

    // --- Bästa lins ---

    @Test fun bestLensPrefersMainWithOis() {
        val ultra = lens("ultra", mm = 13f)
        val main = lens("main", mm = 24f, ois = true, eis = true)
        val tele = lens("tele", mm = 70f, ois = true)
        assertEquals(main, LensLogic.bestBackLens(listOf(ultra, tele, main)))
    }

    @Test fun bestLensIgnoresFrontCamera() {
        val front = lens("front", back = false, mm = 24f, ois = true, eis = true)
        val back = lens("back", mm = 13f)
        assertEquals(back, LensLogic.bestBackLens(listOf(front, back)))
        assertNull(LensLogic.bestBackLens(listOf(front)))
        assertNull(LensLogic.bestBackLens(emptyList()))
    }

    @Test fun oisBeatsSameFocalWithoutOis() {
        val plain = lens("a", mm = 24f)
        val ois = lens("b", mm = 26f, ois = true)
        assertEquals(ois, LensLogic.bestBackLens(listOf(plain, ois)))
    }

    // --- Alla linser samtidigt ---

    @Test fun extraLensesNeedConcurrentSupport() {
        val main = lens("main", mm = 24f, ois = true)
        val ultra = lens("ultra", mm = 13f)
        // Ingen concurrent-kombination alls: fallback, inga extralinser.
        assertTrue(LensLogic.extraLenses(main, listOf(main, ultra), emptyList()).isEmpty())
        // Kombination utan huvudlinsen hjälper inte.
        assertTrue(LensLogic.extraLenses(main, listOf(main, ultra), listOf(setOf("ultra", "front"))).isEmpty())
    }

    @Test fun extraLensesFromConcurrentSet() {
        val main = lens("main", mm = 24f, ois = true)
        val ultra = lens("ultra", mm = 13f)
        val tele = lens("tele", mm = 70f, ois = true)
        val extras = LensLogic.extraLenses(
            main, listOf(main, ultra, tele),
            listOf(setOf("main", "ultra"), setOf("main", "ultra", "tele")),
        )
        assertEquals(setOf("ultra", "tele"), extras.map { it.cameraId }.toSet())
    }

    @Test fun physicalSubLensesUnderSameLogicalCameraCannotRunTogether() {
        // Fysiska underlinser delar logisk kamera: kan inte bindas samtidigt.
        val main = lens("phys-main", logical = "logical0", physical = true, mm = 24f, ois = true)
        val ultra = lens("phys-ultra", logical = "logical0", physical = true, mm = 13f)
        val extras = LensLogic.extraLenses(
            main, listOf(main, ultra), listOf(setOf("logical0", "front1")),
        )
        assertTrue(extras.isEmpty())
    }

    @Test fun extraLensesCappedAndFrontExcluded() {
        val main = lens("main", mm = 24f, ois = true)
        val others = (1..4).map { lens("l$it", mm = 13f + it) }
        val front = lens("front", back = false)
        val set = setOf("main", "front") + others.map { it.cameraId }
        val extras = LensLogic.extraLenses(main, listOf(main, front) + others, listOf(set), maxExtras = 2)
        assertEquals(2, extras.size)
        assertTrue(extras.none { it.cameraId == "front" })
    }

    @Test fun fileTags() {
        assertEquals("ULTRAVID", LensLogic.fileTag(lens("u", mm = 13f), 0))
        assertEquals("TELE", LensLogic.fileTag(lens("t", mm = 70f), 0))
        assertEquals("LINS2", LensLogic.fileTag(lens("m", mm = 24f), 0))
        assertEquals("LINS3", LensLogic.fileTag(lens("m", mm = 0f), 1))
    }

    // --- Kvalitet och lägen ---

    @Test fun qualityLevels() {
        assertEquals(0, QualityLogic.targetLevel(RecordingQualityLevel.STANDARD, legacyHd = true))
        assertEquals(1, QualityLogic.targetLevel(RecordingQualityLevel.STANDARD, legacyHd = false))
        assertEquals(1, QualityLogic.targetLevel(RecordingQualityLevel.HIGH, legacyHd = true))
        assertEquals(2, QualityLogic.targetLevel(RecordingQualityLevel.MAX, legacyHd = true))
    }

    @Test fun orderedLevels_neverAboveTarget() {
        // Fallback får aldrig gå över målkvaliteten (Pro-låset på Max).
        assertEquals(listOf(2, 1), QualityLogic.orderedLevels(RecordingQualityLevel.MAX, false))
        assertEquals(listOf(1, 0, -1), QualityLogic.orderedLevels(RecordingQualityLevel.HIGH, false))
        assertEquals(listOf(1, 0, -1), QualityLogic.orderedLevels(RecordingQualityLevel.STANDARD, false))
        assertEquals(listOf(0, -1), QualityLogic.orderedLevels(RecordingQualityLevel.STANDARD, true))
    }

    @Test fun lensModeAndQualityFromPrefFallBack() {
        assertEquals(LensMode.ALL, LensMode.fromPref(1))
        assertEquals(LensMode.SELECTED, LensMode.fromPref(42))
        assertEquals(RecordingQualityLevel.MAX, RecordingQualityLevel.fromPref(2))
        assertEquals(RecordingQualityLevel.HIGH, RecordingQualityLevel.fromPref(-3))
    }
}

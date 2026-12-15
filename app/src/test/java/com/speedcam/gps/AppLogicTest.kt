package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exportbeslut, CSV, inställningsstandarder och hämtningsgrind. */
class AppLogicTest {

    // --- Exportbeslut ---

    @Test
    fun export_skippedOnlyWhenHudOffAndStabilizationOff() {
        assertFalse(ExportLogic.shouldExport(burnHud = false, stabilizationOff = true))
        assertTrue(ExportLogic.shouldExport(burnHud = true, stabilizationOff = true))
        assertTrue(ExportLogic.shouldExport(burnHud = false, stabilizationOff = false))
        assertTrue(ExportLogic.shouldExport(burnHud = true, stabilizationOff = false))
    }

    @Test
    fun deleteOriginal_requiresOptOutSuccessAndVerifiedFile() {
        // Standard (behåll) raderar aldrig, oavsett exportresultat.
        assertFalse(ExportLogic.shouldDeleteOriginal(true, true, true))
        // Opt-out + lyckad + verifierad export: radera.
        assertTrue(ExportLogic.shouldDeleteOriginal(false, true, true))
        // Opt-out men exporten misslyckades eller filen overifierad: behåll.
        assertFalse(ExportLogic.shouldDeleteOriginal(false, false, true))
        assertFalse(ExportLogic.shouldDeleteOriginal(false, true, false))
        assertFalse(ExportLogic.shouldDeleteOriginal(false, false, false))
    }

    // --- CSV ---

    @Test
    fun csv_headerAndRowFormat() {
        assertEquals(
            "elapsed_ms,utc_ms,latitude,longitude,speed_kmh,accuracy_m,g_force",
            CsvLogic.HEADER,
        )
        assertEquals(
            "1000,1700000000000,59.0,18.0,36.00,5.0,",
            CsvLogic.formatRow(1_000L, 1_700_000_000_000L, 59.0, 18.0, 36.0, 5.0f),
        )
        // G-kraft skrivs när den finns (v10.35, för bevisklipp).
        assertEquals(
            "1000,1700000000000,59.0,18.0,36.00,5.0,3.50",
            CsvLogic.formatRow(1_000L, 1_700_000_000_000L, 59.0, 18.0, 36.0, 5.0f, 3.5f),
        )
    }

    @Test
    fun csv_unknownSpeedIsEmptyNeverNaNOrZero() {
        val row = CsvLogic.formatRow(0L, 0L, 59.0, 18.0, null, 9.9f)
        assertEquals("0,0,59.0,18.0,,9.9,", row)
        assertTrue(CsvLogic.formatRow(0L, 0L, 59.0, 18.0, Double.NaN, 1f).contains(",,"))
        assertTrue(CsvLogic.formatRow(0L, 0L, 59.0, 18.0, Double.POSITIVE_INFINITY, 1f).contains(",,"))
        assertTrue(CsvLogic.formatRow(0L, 0L, 59.0, 18.0, -3.0, 1f).contains(",,"))
        // Verklig 0 km/h skrivs som 0.00, skiljer sig från okänd.
        assertTrue(CsvLogic.formatRow(0L, 0L, 59.0, 18.0, 0.0, 1f).contains(",0.00,"))
    }

    @Test
    fun csv_speedConversionRejectsInvalid() {
        assertEquals(36.0, CsvLogic.speedKmh(10f)!!, 0.001)
        assertEquals(0.0, CsvLogic.speedKmh(0f)!!, 0.001)
        assertNull(CsvLogic.speedKmh(null))
        assertNull(CsvLogic.speedKmh(Float.NaN))
        assertNull(CsvLogic.speedKmh(Float.POSITIVE_INFINITY))
        assertNull(CsvLogic.speedKmh(-1f))
    }

    @Test
    fun csv_speedRoundingUsesDotDecimal() {
        // 12.345 -> 12.35 (avrundning), alltid punkt oavsett locale.
        assertTrue(CsvLogic.formatRow(0L, 0L, 0.0, 0.0, 12.345, 1f).contains(",12.35,") ||
            CsvLogic.formatRow(0L, 0L, 0.0, 0.0, 12.345, 1f).contains(",12.34,"))
    }

    // --- Inställningar ---

    @Test
    fun settings_defaultsAreSafe() {
        // Säkra standardvärden: behåll original, HUD på, varningar på,
        // autostart/parkering av (ingen överraskande bakgrundsaktivitet).
        assertTrue(SettingsLogic.DEFAULT_KEEP_ORIGINAL)
        assertTrue(SettingsLogic.DEFAULT_BURN_HUD)
        assertTrue(SettingsLogic.DEFAULT_USE_HEVC)
        assertTrue(SettingsLogic.DEFAULT_SPEED_WARNING)
        assertTrue(SettingsLogic.DEFAULT_CAMERA_WARNING)
        assertFalse(SettingsLogic.DEFAULT_AUTOSTART_DRIVE)
        assertFalse(SettingsLogic.DEFAULT_AUTOSTART_CHARGE)
        assertFalse(SettingsLogic.DEFAULT_PARKING_MODE)
        assertEquals(3, SettingsLogic.DEFAULT_SEGMENT_MINUTES)
        assertEquals(10, SettingsLogic.DEFAULT_LOOP_LIMIT_GB)
        assertEquals("fhd", SettingsLogic.DEFAULT_RECORDING_QUALITY)
    }

    @Test
    fun settings_keysAreStable() {
        // Nycklarna får inte ändras utan migrering – användarens val skulle tappas.
        assertEquals("video_settings", SettingsLogic.PREFS_NAME)
        assertEquals("keep_original", SettingsLogic.KEY_KEEP_ORIGINAL)
        assertEquals("burn_hud", SettingsLogic.KEY_BURN_HUD)
        assertEquals("segment_minutes", SettingsLogic.KEY_SEGMENT_MINUTES)
        assertEquals("loop_limit_gb", SettingsLogic.KEY_LOOP_LIMIT_GB)
        assertEquals("autostart_drive", SettingsLogic.KEY_AUTOSTART_DRIVE)
        assertEquals("parking_mode", SettingsLogic.KEY_PARKING_MODE)
        assertEquals("camera_warning", SettingsLogic.KEY_CAMERA_WARNING)
    }

    @Test
    fun settings_invalidValuesFallBackToDefault() {
        assertEquals(3, SettingsLogic.segmentMinutes(7))
        assertEquals(3, SettingsLogic.segmentMinutes(-1))
        assertEquals(0, SettingsLogic.segmentMinutes(0))
        assertEquals(5, SettingsLogic.segmentMinutes(5))
        assertEquals(10L * 1024 * 1024 * 1024, SettingsLogic.loopLimitBytes(3))
        assertEquals(10L * 1024 * 1024 * 1024, SettingsLogic.loopLimitBytes(0))
        assertEquals(10L * 1024 * 1024 * 1024, SettingsLogic.loopLimitBytes(-5))
        assertEquals(2L * 1024 * 1024 * 1024, SettingsLogic.loopLimitBytes(2))
        assertEquals(20L * 1024 * 1024 * 1024, SettingsLogic.loopLimitBytes(20))
    }

    // --- Hämtningsgrind (Overpass) ---

    private fun gate(hasFetched: Boolean, ageMs: Long, moved: Double) =
        FetchGateLogic.shouldFetch(
            hasFetched = hasFetched, ageMs = ageMs, movedMeters = moved,
            minIntervalMs = 20_000L, moveThresholdMeters = 150.0,
            refreshAfterMs = 60_000L, refreshMoveMeters = 40.0,
        )

    @Test
    fun fetchGate_firstFetchAlways() {
        assertTrue(gate(hasFetched = false, ageMs = 0L, moved = 0.0))
    }

    @Test
    fun fetchGate_minIntervalAndMovement() {
        // För tätt inpå: aldrig, hur långt man än flyttat sig.
        assertFalse(gate(true, ageMs = 19_999L, moved = 10_000.0))
        // Efter minsta intervall + stor förflyttning: hämta.
        assertTrue(gate(true, ageMs = 20_000L, moved = 151.0))
        // Exakt på tröskeln räcker inte (strikt större krävs).
        assertFalse(gate(true, ageMs = 20_000L, moved = 150.0))
        // Stillastående hämtar aldrig, hur lång tid som än gått.
        assertFalse(gate(true, ageMs = 3_600_000L, moved = 0.0))
        assertFalse(gate(true, ageMs = 3_600_000L, moved = 39.0))
        // Lång tid + viss förflyttning: uppdatera.
        assertTrue(gate(true, ageMs = 60_001L, moved = 41.0))
        assertFalse(gate(true, ageMs = 60_000L, moved = 41.0))
    }

    @Test
    fun fetchGate_invalidMovementNeverFetches() {
        assertFalse(gate(true, ageMs = 999_999L, moved = Double.NaN))
        assertFalse(gate(true, ageMs = 999_999L, moved = Double.POSITIVE_INFINITY))
    }

    @Test
    fun peakTracker_keepsPeakBetweenSamples() {
        val tracker = PeakTracker()
        tracker.offer(0.2f)
        tracker.offer(3.5f) // rycket mellan GPS-sampel
        tracker.offer(0.4f)
        assertEquals(3.5f, tracker.consumePeak(), 0.001f)
        // Efter avläsning börjar toppen om från aktuellt värde.
        assertEquals(0.4f, tracker.consumePeak(), 0.001f)
        tracker.offer(Float.NaN)
        tracker.offer(-1f)
        assertEquals(0.4f, tracker.consumePeak(), 0.001f)
    }
}

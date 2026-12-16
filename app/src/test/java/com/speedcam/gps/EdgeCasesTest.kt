package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Gränsfall och negativa fall för all ren logik: exakt på trösklar,
 * NaN/oändligt/negativt, tomma listor, tidsgränser, korrupt OSM-data
 * och prestanda för HUD-uppslagning.
 */
class EdgeCasesTest {

    private fun sample(elapsed: Long, lat: Double = 59.0, lon: Double = 18.0, kmh: Double = 0.0) =
        SpeedCamHudSample(elapsed, lat, lon, kmh, 0f)

    private fun record(uri: String, size: Long, created: Long, locked: Boolean = false) =
        SegmentRecord(uri, size, created, locked)

    // ---------- GPS-status ----------

    @Test
    fun gps_exactlyAtStaleBoundaryIsStillLive() {
        assertEquals(
            GpsStatusLogic.State.LIVE,
            GpsStatusLogic.state(1_000L, 1_000L + GpsStatusLogic.STALE_AFTER_MS, true),
        )
        assertEquals(
            GpsStatusLogic.State.STALE,
            GpsStatusLogic.state(1_000L, 1_001L + GpsStatusLogic.STALE_AFTER_MS, true),
        )
    }

    @Test
    fun gps_negativeAndFutureTimestamps() {
        assertEquals(GpsStatusLogic.State.SEARCHING, GpsStatusLogic.state(-5L, 1_000L, true))
        // Position "från framtiden" (klockfel) ska inte visas som live.
        assertEquals(GpsStatusLogic.State.STALE, GpsStatusLogic.state(10_000L, 5_000L, true))
        assertEquals(
            GpsStatusLogic.State.NO_SPEED,
            GpsStatusLogic.state(1_000L, 1_000L, hasSpeed = false),
        )
    }

    // ---------- HUD-uppslagning ----------

    @Test
    fun hud_beforeFirstSampleReturnsFirst() {
        val samples = listOf(sample(5_000L), sample(6_000L))
        assertEquals(5_000L, HudSampleLookup.sampleAt(samples, 0L)?.elapsedMs)
        assertEquals(5_000L, HudSampleLookup.sampleAt(samples, -1_000L)?.elapsedMs)
    }

    @Test
    fun hud_singleAndDuplicateTimestamps() {
        assertEquals(7L, HudSampleLookup.sampleAt(listOf(sample(7L)), 0L)?.elapsedMs)
        val dup = listOf(sample(1_000L, kmh = 10.0), sample(1_000L, kmh = 20.0), sample(2_000L))
        // Vid dubbla tidsstämplar vinner det senare samplet.
        assertEquals(20.0, HudSampleLookup.sampleAt(dup, 1_000L)?.speedKmh)
    }

    @Test
    fun hud_lookupPerformanceOnLongRecording() {
        // 3 timmar à 1 sampel/s = 10 800 sampel; 30 fps-export gör ~324 000 uppslag.
        val samples = (0 until 10_800).map { sample(it * 1_000L, kmh = it.toDouble()) }
        val started = System.nanoTime()
        var checksum = 0.0
        for (frame in 0 until 324_000) {
            val t = frame * 33L
            checksum += HudSampleLookup.sampleAt(samples, t)?.speedKmh ?: 0.0
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("uppslagning för långsam: ${elapsedMs}ms", elapsedMs < 5_000)
        assertTrue(checksum > 0.0)
        // Korrekthet i stor lista.
        assertEquals(5_400L * 1_000L, HudSampleLookup.sampleAt(samples, 5_400_500L)?.elapsedMs)
    }

    // ---------- Loop / segment ----------

    @Test
    fun loop_exactlyAtLimitDeletesNothing() {
        val records = listOf(record("a", 500, 1), record("b", 500, 2))
        assertTrue(LoopLogic.selectForDeletion(records, 1_000).isEmpty())
        assertEquals(listOf("a"), LoopLogic.selectForDeletion(records, 999).map { it.uri })
    }

    @Test
    fun loop_allLockedDeletesNothingEvenFarOverLimit() {
        val records = listOf(record("a", 10_000, 1, locked = true), record("b", 10_000, 2, locked = true))
        assertTrue(LoopLogic.selectForDeletion(records, 1).isEmpty())
    }

    @Test
    fun loop_zeroAndNegativeSizesNeverSelected() {
        val records = listOf(
            record("zero", 0, 1),
            record("negative", -500, 2),
            record("big", 2_000, 3),
        )
        val delete = LoopLogic.selectForDeletion(records, 1_000)
        assertEquals(listOf("big"), delete.map { it.uri })
    }

    @Test
    fun loop_hugeSizesDoNotOverflow() {
        val records = listOf(
            record("a", Long.MAX_VALUE - 10, 1),
            record("b", Long.MAX_VALUE - 10, 2),
        )
        // Ska inte slå över till negativ total och tro att allt ryms.
        assertTrue(LoopLogic.selectForDeletion(records, 1_000).isNotEmpty())
    }

    @Test
    fun loop_unsortedInputDeletesOldestFirst() {
        val records = listOf(record("new", 400, 30), record("old", 400, 10), record("mid", 400, 20))
        assertEquals(listOf("old", "mid"), LoopLogic.selectForDeletion(records, 500).map { it.uri })
    }

    @Test
    fun loop_emptyAndNegativeLimit() {
        assertTrue(LoopLogic.selectForDeletion(emptyList(), 100).isEmpty())
        assertTrue(LoopLogic.selectForDeletion(listOf(record("a", 100, 1)), -1).isEmpty())
    }

    @Test
    fun segment_boundariesAndOverflow() {
        assertFalse(SegmentLogic.isSegmentDue(1_000L, 1_000L + 59_999L, 1))
        assertTrue(SegmentLogic.isSegmentDue(1_000L, 1_000L + 60_000L, 1))
        assertFalse(SegmentLogic.isSegmentDue(0L, Long.MAX_VALUE / 2, -3))
        // Stora minutvärden får inte overflow:a till negativ tröskel.
        assertFalse(SegmentLogic.isSegmentDue(0L, 60_000L, Int.MAX_VALUE))
        // Start i framtiden: inte due.
        assertFalse(SegmentLogic.isSegmentDue(10_000L, 5_000L, 1))
    }

    // ---------- Ruttprojektion ----------

    @Test
    fun route_invalidDimensionsGiveEmpty() {
        val samples = listOf(sample(0L), sample(1_000L, 59.001, 18.001))
        assertTrue(RouteProjection.project(samples, 0L, Float.NaN, 100f, 8f).points.isEmpty())
        assertTrue(RouteProjection.project(samples, 0L, 100f, Float.POSITIVE_INFINITY, 8f).points.isEmpty())
        assertTrue(RouteProjection.project(samples, 0L, 0f, 100f, 8f).points.isEmpty())
        assertTrue(RouteProjection.project(samples, 0L, 100f, -10f, 8f).points.isEmpty())
        assertTrue(RouteProjection.project(samples, 0L, 100f, 100f, -1f).points.isEmpty())
        assertEquals(-1, RouteProjection.project(emptyList(), 0L, 100f, 100f, 8f).currentIndex)
    }

    @Test
    fun route_allInvalidSamplesGiveEmpty() {
        val samples = listOf(
            sample(0L, Double.NaN, 18.0),
            sample(1_000L, 91.0, 18.0),
            sample(2_000L, 59.0, 181.0),
            sample(3_000L, Double.POSITIVE_INFINITY, 18.0),
        )
        val route = RouteProjection.project(samples, 3_000L, 100f, 100f, 8f)
        assertTrue(route.points.isEmpty())
        assertEquals(-1, route.currentIndex)
    }

    @Test
    fun route_singlePointIsCentered() {
        val route = RouteProjection.project(listOf(sample(0L)), 0L, 200f, 100f, 10f)
        assertEquals(1, route.points.size)
        assertEquals(0, route.currentIndex)
        assertTrue(abs(route.points[0].x - 100f) < 1f)
        assertTrue(abs(route.points[0].y - 50f) < 1f)
    }

    @Test
    fun route_currentIndexBeforeAndAfterRecording() {
        val samples = listOf(sample(5_000L), sample(6_000L, 59.001, 18.0))
        assertEquals(0, RouteProjection.project(samples, 0L, 100f, 100f, 8f).currentIndex)
        assertEquals(1, RouteProjection.project(samples, 999_999L, 100f, 100f, 8f).currentIndex)
    }

    @Test
    fun route_longRouteStaysInBounds() {
        // 1 timmes körning rakt norrut, ~30 km.
        val samples = (0 until 3_600).map { sample(it * 1_000L, 59.0 + it * 0.000075, 18.0 + it * 0.00002) }
        val route = RouteProjection.project(samples, 1_800_000L, 300f, 200f, 12f)
        assertEquals(3_600, route.points.size)
        route.points.forEach {
            assertTrue(it.x in 0f..300f && it.y in 0f..200f)
            assertTrue(it.x.isFinite() && it.y.isFinite())
        }
    }

    // ---------- Hastighetsgräns ----------

    @Test
    fun maxspeed_moreFormats() {
        assertEquals(30, SpeedLimitLogic.parseMaxspeed(" 30 "))
        assertEquals(30, SpeedLimitLogic.parseMaxspeed("30km/h"))
        assertEquals(30, SpeedLimitLogic.parseMaxspeed("30 KM/H"))
        assertEquals(97, SpeedLimitLogic.parseMaxspeed("60 mph"))
        assertEquals(50, SpeedLimitLogic.parseMaxspeed("se:urban"))
        assertEquals(5, SpeedLimitLogic.parseMaxspeed("5"))
        assertEquals(130, SpeedLimitLogic.parseMaxspeed("130"))
    }

    @Test
    fun maxspeed_corruptAndAmbiguousGiveNull() {
        assertNull(SpeedLimitLogic.parseMaxspeed("-50"))
        assertNull(SpeedLimitLogic.parseMaxspeed("50-70"))
        assertNull(SpeedLimitLogic.parseMaxspeed("50;70"))
        assertNull(SpeedLimitLogic.parseMaxspeed("0"))
        assertNull(SpeedLimitLogic.parseMaxspeed("4"))
        assertNull(SpeedLimitLogic.parseMaxspeed("131"))
        assertNull(SpeedLimitLogic.parseMaxspeed("abc"))
        assertNull(SpeedLimitLogic.parseMaxspeed("   "))
        assertNull(SpeedLimitLogic.parseMaxspeed("signals"))
        assertNull(SpeedLimitLogic.parseMaxspeed("SE:unknown"))
    }

    @Test
    fun chooseLimit_edgeCases() {
        assertEquals(30, SpeedLimitLogic.chooseLimit(listOf(30)))
        assertEquals(30, SpeedLimitLogic.chooseLimit(listOf(30, 30, 50, 50, 70)))
        assertEquals(30, SpeedLimitLogic.chooseLimit(listOf(70, 50, 30)))
    }

    @Test
    fun overLimit_exactMarginAndInvalidSpeed() {
        // Exakt gräns+marginal varnar inte; strax över gör det.
        assertFalse(SpeedLimitLogic.isOverLimit(55.0, 50))
        assertTrue(SpeedLimitLogic.isOverLimit(55.1, 50))
        assertFalse(SpeedLimitLogic.isOverLimit(Double.POSITIVE_INFINITY, 50))
        assertFalse(SpeedLimitLogic.isOverLimit(-10.0, 50))
        assertFalse(SpeedLimitLogic.isOverLimit(null, 50))
        assertFalse(SpeedLimitLogic.isOverLimit(100.0, null))
    }

    @Test
    fun speedWarning_cooldownBoundary() {
        val last = 100_000L
        assertFalse(
            SpeedLimitLogic.shouldWarn(80.0, 50, true, last, last + SpeedLimitLogic.WARNING_COOLDOWN_MS - 1),
        )
        assertTrue(
            SpeedLimitLogic.shouldWarn(80.0, 50, true, last, last + SpeedLimitLogic.WARNING_COOLDOWN_MS),
        )
    }

    @Test
    fun limitFreshness_boundaryAndFuture() {
        assertTrue(SpeedLimitLogic.isLimitFresh(1_000L, 1_000L + SpeedLimitLogic.LIMIT_MAX_AGE_MS, true))
        assertFalse(SpeedLimitLogic.isLimitFresh(1_000L, 1_001L + SpeedLimitLogic.LIMIT_MAX_AGE_MS, true))
        assertFalse(SpeedLimitLogic.isLimitFresh(10_000L, 5_000L, true))
        assertFalse(SpeedLimitLogic.isLimitFresh(-1L, 5_000L, true))
    }

    // ---------- Incidentdetektor ----------

    @Test
    fun incident_exactThresholds() {
        val detector = IncidentDetector()
        // Strax under stark-ryck-tröskeln (44, v10.41) bekräftar aldrig.
        assertFalse(detector.onMagnitude(43.9f, 1_000L))
        assertFalse(detector.onMagnitude(43.9f, 1_100L))
        assertFalse(detector.onMagnitude(43.9f, 1_200L))
        // Exakt 44 med tillräcklig förändring + två bekräftelser på
        // exakt 36 inom fönstret.
        val d2 = IncidentDetector()
        assertFalse(d2.onMagnitude(44f, 1_000L))
        assertFalse(d2.onMagnitude(36f, 1_100L))
        assertTrue(d2.onMagnitude(36f, 1_200L))
    }

    @Test
    fun incident_confirmationWindowBoundary() {
        val inTime = IncidentDetector()
        assertFalse(inTime.onMagnitude(46f, 1_000L))
        assertFalse(inTime.onMagnitude(38f, 1_250L))
        assertTrue(inTime.onMagnitude(38f, 1_500L)) // exakt 500 ms: bekräftat

        val tooLate = IncidentDetector()
        assertFalse(tooLate.onMagnitude(46f, 1_000L))
        assertFalse(tooLate.onMagnitude(38f, 1_250L))
        assertFalse(tooLate.onMagnitude(38f, 1_501L)) // 501 ms: för sent
    }

    @Test
    fun incident_unconfirmedSpikeDoesNotTrigger() {
        val detector = IncidentDetector()
        assertFalse(detector.onMagnitude(40f, 1_000L)) // enstaka stöt
        assertFalse(detector.onMagnitude(9.8f, 1_050L)) // tillbaka till vila
        assertFalse(detector.onMagnitude(9.8f, 1_100L))
    }

    @Test
    fun incident_severeNeedsChangeToo() {
        val detector = IncidentDetector()
        // Redan hög nivå som stiger långsamt till 45 utan snabb förändring:
        // bekräftelsevägen kan utlösa, men inte direktvägen på första värdet.
        assertFalse(detector.onMagnitude(30f, 1_000L))
        assertFalse(detector.onMagnitude(38f, 1_100L))
        // Gradvis stigning till 45 utan snabb förändring är inget ryck:
        // varken direkt- eller bekräftelsevägen utlöser.
        assertFalse(detector.onMagnitude(45f, 1_200L))
    }

    @Test
    fun incident_invalidMagnitudesIgnoredAndDoNotPoison() {
        val detector = IncidentDetector()
        assertFalse(detector.onMagnitude(Float.NaN, 1_000L))
        assertFalse(detector.onMagnitude(Float.POSITIVE_INFINITY, 1_050L))
        assertFalse(detector.onMagnitude(-50f, 1_100L))
        // Detektorn fungerar fortfarande efter ogiltiga värden.
        assertFalse(detector.onMagnitude(46f, 2_000L))
        assertFalse(detector.onMagnitude(38f, 2_100L))
        assertTrue(detector.onMagnitude(38f, 2_200L))
    }

    @Test
    fun incident_cooldownAndReset() {
        val detector = IncidentDetector()
        assertTrue(detector.onMagnitude(65f, 10_000L))
        // Inom 60 s spärrtid (v10.41): ingen ny incident ens vid
        // kraftig smäll.
        assertFalse(detector.onMagnitude(9.8f, 15_000L))
        assertFalse(detector.onMagnitude(65f, 69_999L))
        // Efter spärrtiden: ny incident möjlig.
        assertFalse(detector.onMagnitude(9.8f, 70_100L))
        assertTrue(detector.onMagnitude(65f, 70_200L))
        // Reset nollställer även spärrtiden (ny vakt/inspelning).
        detector.reset()
        assertTrue(detector.onMagnitude(65f, 71_000L))
    }

    @Test
    fun incident_freeFallThenImpact() {
        val detector = IncidentDetector()
        assertFalse(detector.onMagnitude(1.0f, 1_000L)) // fritt fall
        assertFalse(detector.onMagnitude(50f, 1_500L)) // nedslag = kandidat
        assertFalse(detector.onMagnitude(38f, 1_600L)) // bekräftelse 1
        assertTrue(detector.onMagnitude(38f, 1_700L)) // bekräftelse 2
    }

    @Test
    fun incident_restingPhoneNeverTriggers() {
        val detector = IncidentDetector()
        var t = 0L
        repeat(500) {
            t += 20L
            // Vila med små vibrationer runt 1 g.
            assertFalse(detector.onMagnitude(9.8f + (it % 5 - 2) * 0.4f, t))
        }
    }

    // ---------- Autostart / parkering ----------

    @Test
    fun autostart_exactSpeedThresholds() {
        // Exakt 15 km/h räknas som körning.
        var r = AutoStartLogic.evaluate(15.0, 1_000L, false, false, true, 0L, 0L)
        assertEquals(1_000L, r.second)
        r = AutoStartLogic.evaluate(15.0, 6_000L, false, false, true, r.second, r.third)
        assertEquals(AutoStartLogic.Action.START, r.first)
        // 14,9 bygger ingen körbekräftelse.
        val slow = AutoStartLogic.evaluate(14.9, 1_000L, false, false, true, 0L, 0L)
        assertEquals(0L, slow.second)
        // Exakt 3 km/h är varken stilla eller körning.
        val mid = AutoStartLogic.evaluate(3.0, 1_000L, true, true, true, 0L, 0L)
        assertEquals(0L, mid.third)
        // Strax under 3 är stilla.
        val still = AutoStartLogic.evaluate(2.9, 1_000L, true, true, true, 0L, 0L)
        assertEquals(1_000L, still.third)
    }

    @Test
    fun autostart_invalidSpeedIsUnknown() {
        for (bad in listOf<Double?>(null, Double.NaN, Double.POSITIVE_INFINITY, -20.0)) {
            val r = AutoStartLogic.evaluate(bad, 500_000L, false, false, true, 1L, 1L)
            assertEquals(AutoStartLogic.Action.NONE, r.first)
            assertEquals(0L, r.second) // körbekräftelse nollställs
            assertEquals(1L, r.third) // stillatid behålls (tunnel ska inte autostoppa)
        }
    }

    @Test
    fun autostart_confirmBoundaryAndInterruption() {
        var r = AutoStartLogic.evaluate(30.0, 10_000L, false, false, true, 0L, 0L)
        r = AutoStartLogic.evaluate(30.0, 14_999L, false, false, true, r.second, r.third)
        assertEquals(AutoStartLogic.Action.NONE, r.first)
        r = AutoStartLogic.evaluate(30.0, 15_000L, false, false, true, r.second, r.third)
        assertEquals(AutoStartLogic.Action.START, r.first)
        // Avbrott i körningen (rödljus) nollställer bekräftelsen.
        var s = AutoStartLogic.evaluate(30.0, 10_000L, false, false, true, 0L, 0L)
        s = AutoStartLogic.evaluate(0.0, 14_000L, false, false, true, s.second, s.third)
        s = AutoStartLogic.evaluate(30.0, 14_500L, false, false, true, s.second, s.third)
        assertEquals(AutoStartLogic.Action.NONE, s.first)
        assertEquals(14_500L, s.second)
    }

    @Test
    fun autostop_boundary() {
        val stillSince = 10_000L
        val justBefore = AutoStartLogic.evaluate(
            0.0, stillSince + AutoStartLogic.STILL_CONFIRM_MS - 1, true, true, true, 0L, stillSince,
        )
        assertEquals(AutoStartLogic.Action.NONE, justBefore.first)
        val atBoundary = AutoStartLogic.evaluate(
            0.0, stillSince + AutoStartLogic.STILL_CONFIRM_MS, true, true, true, 0L, stillSince,
        )
        assertEquals(AutoStartLogic.Action.STOP, atBoundary.first)
    }

    @Test
    fun parking_boundariesAndInvalidSpeed() {
        assertFalse(ParkingLogic.shouldAutoGuard(true, false, false, 1L, ParkingLogic.AUTO_GUARD_STILL_MS))
        assertTrue(ParkingLogic.shouldAutoGuard(true, false, false, 1L, ParkingLogic.AUTO_GUARD_STILL_MS + 1))
        assertFalse(ParkingLogic.shouldAutoGuard(true, false, true, 1L, 999_999L))
        assertFalse(ParkingLogic.shouldAutoGuard(true, false, false, 0L, 999_999L))
        assertTrue(ParkingLogic.shouldLeaveGuard(15.0))
        assertFalse(ParkingLogic.shouldLeaveGuard(14.9))
        assertFalse(ParkingLogic.shouldLeaveGuard(Double.NaN))
        assertFalse(ParkingLogic.shouldLeaveGuard(Double.POSITIVE_INFINITY))
    }

    // ---------- Fartkameror ----------

    @Test
    fun camera_distanceKnownValues() {
        assertEquals(0.0, SpeedCameraLogic.distanceMeters(59.0, 18.0, 59.0, 18.0), 0.001)
        // 1 grad latitud ≈ 111,2 km.
        val oneDegree = SpeedCameraLogic.distanceMeters(59.0, 18.0, 60.0, 18.0)
        assertTrue(oneDegree in 110_000.0..112_500.0)
        // Antipod: ska inte bli NaN.
        val antipodal = SpeedCameraLogic.distanceMeters(0.0, 0.0, 0.0, 180.0)
        assertTrue(antipodal.isFinite() && antipodal > 19_000_000.0)
        // Symmetri.
        val ab = SpeedCameraLogic.distanceMeters(59.0, 18.0, 57.7, 11.97)
        val ba = SpeedCameraLogic.distanceMeters(57.7, 11.97, 59.0, 18.0)
        assertEquals(ab, ba, 0.001)
    }

    @Test
    fun camera_bearingCardinalDirections() {
        assertTrue(SpeedCameraLogic.bearingDifference(
            SpeedCameraLogic.bearingDegrees(59.0, 18.0, 59.01, 18.0), 0.0) < 1.0)
        assertTrue(SpeedCameraLogic.bearingDifference(
            SpeedCameraLogic.bearingDegrees(59.0, 18.0, 58.99, 18.0), 180.0) < 1.0)
        assertTrue(SpeedCameraLogic.bearingDifference(
            SpeedCameraLogic.bearingDegrees(59.0, 18.0, 59.0, 18.01), 90.0) < 1.0)
        assertTrue(SpeedCameraLogic.bearingDifference(
            SpeedCameraLogic.bearingDegrees(59.0, 18.0, 59.0, 17.99), 270.0) < 1.0)
        assertEquals(0.0, SpeedCameraLogic.bearingDifference(10.0, 370.0), 0.001)
        assertEquals(180.0, SpeedCameraLogic.bearingDifference(0.0, 180.0), 0.001)
    }

    @Test
    fun camera_warningStageBoundariesAndInvalid() {
        assertEquals(2, SpeedCameraLogic.warningStage(200.0))
        assertEquals(1, SpeedCameraLogic.warningStage(200.1))
        assertEquals(1, SpeedCameraLogic.warningStage(500.0))
        assertEquals(0, SpeedCameraLogic.warningStage(500.1))
        assertEquals(0, SpeedCameraLogic.warningStage(Double.NaN))
        assertEquals(0, SpeedCameraLogic.warningStage(-10.0))
        assertEquals(0, SpeedCameraLogic.warningStage(Double.POSITIVE_INFINITY))
        assertFalse(SpeedCameraLogic.shouldWarn(Double.NaN, 0, true))
    }

    @Test
    fun camera_nearestAheadPicksClosestAndRespectsRange() {
        val far = SpeedCamera(1L, 59.004, 18.0, 50)   // ~445 m
        val near = SpeedCamera(2L, 59.002, 18.0, 50)  // ~222 m
        val outOfRange = SpeedCamera(3L, 59.01, 18.0, 50) // ~1,1 km
        val nearest = SpeedCameraLogic.nearestAhead(59.0, 18.0, 0.0, listOf(far, near, outOfRange))
        assertEquals(2L, nearest?.camera?.id)
        assertNull(SpeedCameraLogic.nearestAhead(59.0, 18.0, 0.0, listOf(outOfRange)))
        assertNull(SpeedCameraLogic.nearestAhead(59.0, 18.0, 0.0, emptyList()))
    }

    @Test
    fun camera_sideCameraWithinBearingTolerance() {
        // Kamera nordost, kör norrut: inom 60° -> framför.
        val northeast = SpeedCamera(1L, 59.002, 18.002, 50)
        assertTrue(SpeedCameraLogic.nearestAhead(59.0, 18.0, 0.0, listOf(northeast)) != null)
        // Kamera rakt österut, kör norrut: 90° avvikelse -> inte framför.
        val east = SpeedCamera(2L, 59.0, 18.004, 50)
        assertNull(SpeedCameraLogic.nearestAhead(59.0, 18.0, 0.0, listOf(east)))
        // NaN-kurs behandlas som okänd kurs.
        val close = SpeedCamera(3L, 59.001, 18.0, 50)
        assertTrue(SpeedCameraLogic.nearestAhead(59.0, 18.0, Double.NaN, listOf(close)) != null)
    }

    @Test
    fun camera_parsingMoreCorruptData() {
        val tags = mapOf("highway" to "speed_camera")
        assertNull(SpeedCameraLogic.cameraFromTags(0L, 59.0, 18.0, tags))
        assertNull(SpeedCameraLogic.cameraFromTags(-1L, 59.0, 18.0, tags))
        assertNull(SpeedCameraLogic.cameraFromTags(1L, Double.NaN, 18.0, tags))
        assertNull(SpeedCameraLogic.cameraFromTags(1L, 59.0, Double.POSITIVE_INFINITY, tags))
        assertNull(SpeedCameraLogic.cameraFromTags(1L, -91.0, 18.0, tags))
        assertNull(SpeedCameraLogic.cameraFromTags(1L, 59.0, 18.0, emptyMap()))
        // Kamera utan maxspeed är fortfarande en kamera, gräns okänd.
        val noLimit = SpeedCameraLogic.cameraFromTags(2L, 59.0, 18.0, tags)
        assertEquals(2L, noLimit?.id)
        assertNull(noLimit?.maxspeedKmh)
        // Korrupt maxspeed ger okänd gräns, inte krasch.
        val corrupt = SpeedCameraLogic.cameraFromTags(
            3L, 59.0, 18.0, mapOf("highway" to "speed_camera", "maxspeed" to "??"),
        )
        assertNull(corrupt?.maxspeedKmh)
    }

    @Test
    fun camera_dataFreshnessBoundaryAndFuture() {
        assertTrue(SpeedCameraLogic.isDataFresh(1_000L, 1_000L + SpeedCameraLogic.DATA_MAX_AGE_MS, true))
        assertFalse(SpeedCameraLogic.isDataFresh(1_000L, 1_001L + SpeedCameraLogic.DATA_MAX_AGE_MS, true))
        assertFalse(SpeedCameraLogic.isDataFresh(10_000L, 5_000L, true))
        assertFalse(SpeedCameraLogic.isDataFresh(0L, 5_000L, true))
    }
}

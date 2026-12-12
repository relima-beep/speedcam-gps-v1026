package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardLogicTest {

    @Test
    fun autostartRequiresSustainedDriving() {
        var driving = 0L
        var still = 0L
        // Första sampel över tröskeln: ingen start ännu.
        var result = AutoStartLogic.evaluate(30.0, 1_000L, recording = false, autoStarted = false,
            autostartDriveEnabled = true, drivingSinceElapsedMs = driving, stillSinceElapsedMs = still)
        assertEquals(AutoStartLogic.Action.NONE, result.first)
        driving = result.second; still = result.third
        // Efter 5 sekunder körning: start.
        result = AutoStartLogic.evaluate(30.0, 6_500L, recording = false, autoStarted = false,
            autostartDriveEnabled = true, drivingSinceElapsedMs = driving, stillSinceElapsedMs = still)
        assertEquals(AutoStartLogic.Action.START, result.first)
    }

    @Test
    fun autostartOffByDefaultAndUnknownSpeedNeverStarts() {
        val off = AutoStartLogic.evaluate(80.0, 100_000L, recording = false, autoStarted = false,
            autostartDriveEnabled = false, drivingSinceElapsedMs = 1L, stillSinceElapsedMs = 0L)
        assertEquals(AutoStartLogic.Action.NONE, off.first)
        val unknown = AutoStartLogic.evaluate(null, 100_000L, recording = false, autoStarted = false,
            autostartDriveEnabled = true, drivingSinceElapsedMs = 1L, stillSinceElapsedMs = 0L)
        assertEquals(AutoStartLogic.Action.NONE, unknown.first)
        assertEquals(0L, unknown.second)
    }

    @Test
    fun autostopOnlyForAutoStartedAfterLongStill() {
        val stop = AutoStartLogic.evaluate(0.0, 200_000L, recording = true, autoStarted = true,
            autostartDriveEnabled = true, drivingSinceElapsedMs = 0L, stillSinceElapsedMs = 10_000L)
        assertEquals(AutoStartLogic.Action.STOP, stop.first)
        // Manuellt startad inspelning autostoppas aldrig.
        val manual = AutoStartLogic.evaluate(0.0, 200_000L, recording = true, autoStarted = false,
            autostartDriveEnabled = true, drivingSinceElapsedMs = 0L, stillSinceElapsedMs = 10_000L)
        assertEquals(AutoStartLogic.Action.NONE, manual.first)
        // Kort stillastående (rödljus) stoppar inte.
        val brief = AutoStartLogic.evaluate(0.0, 60_000L, recording = true, autoStarted = true,
            autostartDriveEnabled = true, drivingSinceElapsedMs = 0L, stillSinceElapsedMs = 10_000L)
        assertEquals(AutoStartLogic.Action.NONE, brief.first)
    }

    @Test
    fun parkingAutoGuardAndLeave() {
        assertTrue(ParkingLogic.shouldAutoGuard(true, recording = false, guardActive = false,
            stillSinceElapsedMs = 0L + 1L, nowElapsedMs = 200_000L))
        assertFalse(ParkingLogic.shouldAutoGuard(false, recording = false, guardActive = false,
            stillSinceElapsedMs = 1L, nowElapsedMs = 200_000L))
        assertFalse(ParkingLogic.shouldAutoGuard(true, recording = true, guardActive = false,
            stillSinceElapsedMs = 1L, nowElapsedMs = 200_000L))
        assertTrue(ParkingLogic.shouldLeaveGuard(30.0))
        assertFalse(ParkingLogic.shouldLeaveGuard(0.0))
        assertFalse(ParkingLogic.shouldLeaveGuard(null))
    }

    @Test
    fun incidentDetectorNeedsProperJerk() {
        val detector = IncidentDetector()
        // Vanlig skakning/gupp utlöser inte.
        assertFalse(detector.onMagnitude(18f, 1_000L))
        assertFalse(detector.onMagnitude(22f, 1_100L))
        assertFalse(detector.onMagnitude(9.8f, 1_200L))
        // Ordentligt ryck bekräftat av ännu ett högt värde.
        assertFalse(detector.onMagnitude(36f, 2_000L))
        assertTrue(detector.onMagnitude(30f, 2_100L))
        // Cooldown: direkt igen utlöser inte.
        assertFalse(detector.onMagnitude(50f, 2_300L))
    }

    @Test
    fun incidentDetectorSevereImpactDirect() {
        val detector = IncidentDetector()
        assertTrue(detector.onMagnitude(48f, 5_000L))
    }

    @Test
    fun cameraDistanceAndBearing() {
        // Cirka 1 km norrut.
        val distance = SpeedCameraLogic.distanceMeters(59.0, 18.0, 59.009, 18.0)
        assertTrue(distance in 950.0..1050.0)
        val bearing = SpeedCameraLogic.bearingDegrees(59.0, 18.0, 59.009, 18.0)
        assertTrue(SpeedCameraLogic.bearingDifference(bearing, 0.0) < 1.0)
        assertEquals(20.0, SpeedCameraLogic.bearingDifference(350.0, 10.0), 0.001)
    }

    @Test
    fun cameraAheadFiltering() {
        val north = SpeedCamera(1L, 59.003, 18.0, 50) // ~330 m norr
        val south = SpeedCamera(2L, 58.997, 18.0, 50) // ~330 m söder
        // Kör norrut: bara norra kameran varnas.
        val nearest = SpeedCameraLogic.nearestAhead(59.0, 18.0, 0.0, listOf(north, south))
        assertEquals(1L, nearest?.camera?.id)
        // Utan kurs: 330 m är för långt för avståndsvarning utan riktning.
        assertNull(SpeedCameraLogic.nearestAhead(59.0, 18.0, null, listOf(north)))
        // Utan kurs men nära: varna.
        val close = SpeedCamera(3L, 59.001, 18.0, null) // ~110 m
        assertEquals(3L, SpeedCameraLogic.nearestAhead(59.0, 18.0, null, listOf(close))?.camera?.id)
    }

    @Test
    fun cameraWarningStages() {
        assertEquals(0, SpeedCameraLogic.warningStage(600.0))
        assertEquals(1, SpeedCameraLogic.warningStage(400.0))
        assertEquals(2, SpeedCameraLogic.warningStage(150.0))
        assertTrue(SpeedCameraLogic.shouldWarn(400.0, alreadyWarnedStage = 0, enabled = true))
        assertFalse(SpeedCameraLogic.shouldWarn(400.0, alreadyWarnedStage = 1, enabled = true))
        assertTrue(SpeedCameraLogic.shouldWarn(150.0, alreadyWarnedStage = 1, enabled = true))
        assertFalse(SpeedCameraLogic.shouldWarn(150.0, alreadyWarnedStage = 0, enabled = false))
    }

    @Test
    fun cameraParsingDefensive() {
        val camera = SpeedCameraLogic.cameraFromTags(
            7L, 59.0, 18.0, mapOf("highway" to "speed_camera", "maxspeed" to "50"),
        )
        assertEquals(50, camera?.maxspeedKmh)
        assertNull(SpeedCameraLogic.cameraFromTags(8L, null, 18.0, mapOf("highway" to "speed_camera")))
        assertNull(SpeedCameraLogic.cameraFromTags(9L, 59.0, 18.0, mapOf("highway" to "traffic_signals")))
        val enforcement = SpeedCameraLogic.cameraFromTags(
            10L, 59.0, 18.0, mapOf("enforcement" to "maxspeed", "maxspeed" to "SE:urban"),
        )
        assertEquals(50, enforcement?.maxspeedKmh)
    }

    @Test
    fun cameraDataFreshness() {
        assertTrue(SpeedCameraLogic.isDataFresh(1_000L, 60_000L, gpsFresh = true))
        assertFalse(SpeedCameraLogic.isDataFresh(1_000L, 900_000L, gpsFresh = true))
        assertFalse(SpeedCameraLogic.isDataFresh(1_000L, 60_000L, gpsFresh = false))
    }
}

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
        // Vanlig skakning/gupp utlöser inte (v10.41: mycket mindre
        // känslig efter Olegs gångtest).
        assertFalse(detector.onMagnitude(18f, 1_000L))
        assertFalse(detector.onMagnitude(22f, 1_100L))
        assertFalse(detector.onMagnitude(9.8f, 1_200L))
        // Gamla tröskeln (~3,5 g + ett bekräftande värde) räcker
        // inte längre.
        assertFalse(detector.onMagnitude(36f, 2_000L))
        assertFalse(detector.onMagnitude(30f, 2_100L))
        assertFalse(detector.onMagnitude(9.8f, 2_200L))
        // Ordentligt ryck (~4,5 g) bekräftat av TVÅ höga värden
        // inom 500 ms utlöser.
        assertFalse(detector.onMagnitude(46f, 3_000L))
        assertFalse(detector.onMagnitude(38f, 3_100L))
        assertTrue(detector.onMagnitude(37f, 3_200L))
        // Spärrtid 60 s: direkt igen utlöser inte, inte ens en
        // mycket kraftig stöt.
        assertFalse(detector.onMagnitude(65f, 3_400L))
        assertFalse(detector.onMagnitude(65f, 30_000L))
        // Efter spärrtiden kan en ny incident utlösas.
        assertFalse(detector.onMagnitude(9.8f, 64_000L))
        assertTrue(detector.onMagnitude(65f, 64_100L))
    }

    @Test
    fun incidentDetectorWalkingShakeNeverTriggers() {
        // Simulerad gång med telefonen i handen i 3 minuter:
        // stegtoppar upp till ~3,2 g var ~550 ms med dalar emellan,
        // plus enstaka högre toppar när handen svänger. Det var
        // exakt det här som låste segment var 2-3:e minut i v10.40.
        val detector = IncidentDetector()
        var t = 0L
        var triggers = 0
        for (step in 0 until 330) {
            val peak = when {
                step % 47 == 0 -> 38f   // enstaka sväng-topp ~3,9 g
                step % 13 == 0 -> 34f
                else -> 24f + (step % 5) * 2f
            }
            if (detector.onMagnitude(peak, t)) triggers++
            if (detector.onMagnitude(peak * 0.55f, t + 120L)) triggers++
            if (detector.onMagnitude(6f, t + 280L)) triggers++
            if (detector.onMagnitude(12f, t + 420L)) triggers++
            t += 550L
        }
        assertEquals(0, triggers)
    }

    @Test
    fun incidentDetectorSevereImpactDirect() {
        val detector = IncidentDetector()
        // Mycket kraftig stöt (~6,6 g) utlöser direkt.
        assertTrue(detector.onMagnitude(65f, 5_000L))
        // ~4,9 g ensamt gör det inte längre (var direkt i v10.40).
        val other = IncidentDetector()
        assertFalse(other.onMagnitude(48f, 5_000L))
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

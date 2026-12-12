package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TelemetryLogicTest {
    @Test
    fun gpsState_searchingBeforeFirstFix() {
        assertEquals(
            GpsStatusLogic.State.SEARCHING,
            GpsStatusLogic.state(0L, 10_000L, hasSpeed = false)
        )
    }

    @Test
    fun gpsState_staleAfterFiveSeconds() {
        assertEquals(
            GpsStatusLogic.State.STALE,
            GpsStatusLogic.state(1_000L, 6_001L, hasSpeed = true)
        )
    }

    @Test
    fun gpsState_noSpeedIsNotZeroSpeed() {
        assertEquals(
            GpsStatusLogic.State.NO_SPEED,
            GpsStatusLogic.state(1_000L, 2_000L, hasSpeed = false)
        )
    }

    @Test
    fun gpsState_liveWithFreshSpeed() {
        assertEquals(
            GpsStatusLogic.State.LIVE,
            GpsStatusLogic.state(1_000L, 2_000L, hasSpeed = true)
        )
    }

    @Test
    fun hudLookup_returnsLatestSampleAtOrBeforeTime() {
        val samples = listOf(
            SpeedCamHudSample(0L, 59.0, 18.0, 0.0, 0f),
            SpeedCamHudSample(1_000L, 59.1, 18.1, 30.0, 0.1f),
            SpeedCamHudSample(2_000L, 59.2, 18.2, 50.0, 0.2f)
        )
        assertEquals(0L, HudSampleLookup.sampleAt(samples, 999L)?.elapsedMs)
        assertEquals(1_000L, HudSampleLookup.sampleAt(samples, 1_000L)?.elapsedMs)
        assertEquals(2_000L, HudSampleLookup.sampleAt(samples, 99_000L)?.elapsedMs)
        assertNull(HudSampleLookup.sampleAt(emptyList(), 1_000L))
    }
}

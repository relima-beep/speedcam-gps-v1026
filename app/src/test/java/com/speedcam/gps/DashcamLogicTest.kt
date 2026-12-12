package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DashcamLogicTest {

    private fun record(uri: String, size: Long, created: Long, locked: Boolean = false) =
        SegmentRecord(uri, size, created, locked)

    @Test
    fun loop_deletesOldestUnlockedUntilWithinLimit() {
        val records = listOf(
            record("a", 400, 1),
            record("b", 400, 2),
            record("c", 400, 3),
        )
        val delete = LoopLogic.selectForDeletion(records, limitBytes = 500)
        assertEquals(listOf("a", "b"), delete.map { it.uri })
    }

    @Test
    fun loop_neverDeletesLockedOrProtected() {
        val records = listOf(
            record("locked", 900, 1, locked = true),
            record("current", 900, 2),
            record("old", 100, 3),
        )
        val delete = LoopLogic.selectForDeletion(records, 500, protectedUris = setOf("current"))
        assertEquals(listOf("old"), delete.map { it.uri })
    }

    @Test
    fun loop_noDeletionWithinLimitOrWhenDisabled() {
        val records = listOf(record("a", 100, 1))
        assertTrue(LoopLogic.selectForDeletion(records, 500).isEmpty())
        assertTrue(LoopLogic.selectForDeletion(records, 0).isEmpty())
    }

    @Test
    fun segment_dueAfterConfiguredMinutes() {
        assertFalse(SegmentLogic.isSegmentDue(0L, 179_999L, 3))
        assertTrue(SegmentLogic.isSegmentDue(0L, 180_000L, 3))
        assertFalse(SegmentLogic.isSegmentDue(0L, 999_999L, 0))
    }

    @Test
    fun route_projectsAndMarksCurrentPosition() {
        val samples = listOf(
            SpeedCamHudSample(0L, 59.0000, 18.0000, 0.0, 0f),
            SpeedCamHudSample(1_000L, 59.0010, 18.0010, 30.0, 0f),
            SpeedCamHudSample(2_000L, 59.0020, 18.0020, 50.0, 0f),
        )
        val route = RouteProjection.project(samples, timeMs = 1_500L, width = 200f, height = 200f, padding = 10f)
        assertEquals(3, route.points.size)
        assertEquals(1, route.currentIndex)
        // Norrut/österut: x växer, y minskar (norr uppåt).
        assertTrue(route.points[2].x > route.points[0].x)
        assertTrue(route.points[2].y < route.points[0].y)
        route.points.forEach {
            assertTrue(it.x in 0f..200f)
            assertTrue(it.y in 0f..200f)
        }
    }

    @Test
    fun route_handlesStationaryAndInvalidSamples() {
        val samples = listOf(
            SpeedCamHudSample(0L, 59.0, 18.0, Double.NaN, 0f),
            SpeedCamHudSample(1_000L, Double.NaN, 18.0, 0.0, 0f),
            SpeedCamHudSample(2_000L, 59.0, 18.0, 0.0, 0f),
        )
        val route = RouteProjection.project(samples, 2_000L, 100f, 100f, 8f)
        assertEquals(2, route.points.size)
        assertEquals(1, route.currentIndex)
        assertTrue(RouteProjection.project(emptyList(), 0L, 100f, 100f, 8f).points.isEmpty())
    }

    @Test
    fun maxspeed_parsesCommonFormats() {
        assertEquals(50, SpeedLimitLogic.parseMaxspeed("50"))
        assertEquals(70, SpeedLimitLogic.parseMaxspeed("70 km/h"))
        assertEquals(48, SpeedLimitLogic.parseMaxspeed("30 mph"))
        assertEquals(50, SpeedLimitLogic.parseMaxspeed("SE:urban"))
        assertEquals(70, SpeedLimitLogic.parseMaxspeed("SE:rural"))
        assertEquals(110, SpeedLimitLogic.parseMaxspeed("SE:motorway"))
    }

    @Test
    fun maxspeed_unknownFormatsGiveNull() {
        assertNull(SpeedLimitLogic.parseMaxspeed(null))
        assertNull(SpeedLimitLogic.parseMaxspeed(""))
        assertNull(SpeedLimitLogic.parseMaxspeed("none"))
        assertNull(SpeedLimitLogic.parseMaxspeed("DE:urban"))
        assertNull(SpeedLimitLogic.parseMaxspeed("999"))
    }

    @Test
    fun chooseLimit_prefersMostCommonThenLowest() {
        assertEquals(50, SpeedLimitLogic.chooseLimit(listOf(70, 50, 50)))
        assertEquals(50, SpeedLimitLogic.chooseLimit(listOf(70, 50)))
        assertNull(SpeedLimitLogic.chooseLimit(emptyList()))
    }

    @Test
    fun warning_requiresMarginEnabledAndCooldown() {
        assertFalse(SpeedLimitLogic.isOverLimit(54.0, 50))
        assertTrue(SpeedLimitLogic.isOverLimit(56.0, 50))
        assertTrue(SpeedLimitLogic.shouldWarn(60.0, 50, enabled = true, 0L, 100_000L))
        assertFalse(SpeedLimitLogic.shouldWarn(60.0, 50, enabled = false, 0L, 100_000L))
        assertFalse(SpeedLimitLogic.shouldWarn(60.0, 50, enabled = true, 100_000L, 110_000L))
        assertTrue(SpeedLimitLogic.shouldWarn(60.0, 50, enabled = true, 100_000L, 116_000L))
        assertFalse(SpeedLimitLogic.shouldWarn(Double.NaN, 50, enabled = true, 0L, 100_000L))
    }

    @Test
    fun limit_freshnessRequiresRecentFetchAndFreshGps() {
        assertTrue(SpeedLimitLogic.isLimitFresh(1_000L, 60_000L, gpsFresh = true))
        assertFalse(SpeedLimitLogic.isLimitFresh(1_000L, 60_000L, gpsFresh = false))
        assertFalse(SpeedLimitLogic.isLimitFresh(1_000L, 999_999L, gpsFresh = true))
        assertFalse(SpeedLimitLogic.isLimitFresh(0L, 60_000L, gpsFresh = true))
    }
}

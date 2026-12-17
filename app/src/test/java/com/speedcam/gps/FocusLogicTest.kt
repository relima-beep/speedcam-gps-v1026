package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tester för v10.33-fokus: mittfokus, tryckfokus och återgång. */
class FocusLogicTest {

    @Test
    fun `mittfokus direkt efter bindning och sedan var sjätte sekund`() {
        val focus = FocusStateMachine()
        assertEquals(FocusAction.FOCUS_CENTER, focus.tick(1_000L))
        assertEquals(FocusAction.NONE, focus.tick(1_500L))
        assertEquals(FocusAction.NONE, focus.tick(1_000L + FocusLogic.REFOCUS_INTERVAL_MS - 1))
        assertEquals(FocusAction.FOCUS_CENTER, focus.tick(1_000L + FocusLogic.REFOCUS_INTERVAL_MS))
        assertEquals(FocusAction.NONE, focus.tick(1_000L + FocusLogic.REFOCUS_INTERVAL_MS + 100L))
    }

    @Test
    fun `tryckfokus gäller i fem sekunder och återgår sedan till mitten`() {
        val focus = FocusStateMachine()
        assertEquals(FocusAction.FOCUS_CENTER, focus.tick(0L))
        focus.onTap(0.25f, 0.75f, nowMs = 1_000L)
        assertTrue(focus.tapActiveAt(1_000L))
        assertEquals(0.25f, focus.tapX, 0.0001f)
        assertEquals(0.75f, focus.tapY, 0.0001f)
        // Ingen mitt-omfokusering medan tryckfokus gäller.
        assertEquals(FocusAction.NONE, focus.tick(1_000L + FocusLogic.TAP_HOLD_MS - 1))
        assertFalse(focus.tapActiveAt(1_000L + FocusLogic.TAP_HOLD_MS))
        assertEquals(FocusAction.FOCUS_CENTER, focus.tick(1_000L + FocusLogic.TAP_HOLD_MS))
        // Och därefter rullar mittintervallet igen från återgången.
        assertEquals(FocusAction.NONE, focus.tick(1_000L + FocusLogic.TAP_HOLD_MS + 100L))
    }

    @Test
    fun `nytt tryck förlänger tryckfokus`() {
        val focus = FocusStateMachine()
        focus.onTap(0.2f, 0.2f, nowMs = 0L)
        focus.onTap(0.8f, 0.8f, nowMs = 4_000L)
        assertEquals(FocusAction.NONE, focus.tick(4_000L + FocusLogic.TAP_HOLD_MS - 1))
        assertEquals(0.8f, focus.tapX, 0.0001f)
        assertEquals(FocusAction.FOCUS_CENTER, focus.tick(4_000L + FocusLogic.TAP_HOLD_MS))
    }

    @Test
    fun `auto-läget omfokuserar aldrig på mitten men släpper tryckfokus`() {
        val focus = FocusStateMachine(FocusMode.AUTO)
        assertEquals(FocusAction.NONE, focus.tick(0L))
        assertEquals(FocusAction.NONE, focus.tick(60_000L))
        focus.onTap(0.5f, 0.5f, nowMs = 60_000L)
        assertEquals(FocusAction.NONE, focus.tick(60_000L + FocusLogic.TAP_HOLD_MS - 1))
        assertEquals(FocusAction.RELEASE_TO_AUTO, focus.tick(60_000L + FocusLogic.TAP_HOLD_MS))
        // Släppet sker bara en gång.
        assertEquals(FocusAction.NONE, focus.tick(60_000L + FocusLogic.TAP_HOLD_MS + 1_000L))
    }

    @Test
    fun `lägesbyte och ny bindning tvingar fram mittfokus direkt`() {
        val focus = FocusStateMachine(FocusMode.AUTO)
        assertEquals(FocusAction.NONE, focus.tick(0L))
        focus.setMode(FocusMode.CENTER)
        assertEquals(FocusAction.FOCUS_CENTER, focus.tick(100L))
        assertEquals(FocusAction.NONE, focus.tick(200L))
        focus.onCameraBound()
        assertEquals(FocusAction.FOCUS_CENTER, focus.tick(300L))
    }

    @Test
    fun `inspelningsstart begär omfokusering men stör inte tryckfokus`() {
        val focus = FocusStateMachine()
        assertEquals(FocusAction.FOCUS_CENTER, focus.tick(0L))
        focus.requestCenterRefocus(nowMs = 500L)
        assertEquals(FocusAction.FOCUS_CENTER, focus.tick(500L))
        focus.onTap(0.3f, 0.3f, nowMs = 1_000L)
        focus.requestCenterRefocus(nowMs = 1_500L)
        assertEquals(FocusAction.NONE, focus.tick(1_500L))
        assertTrue(focus.tapActiveAt(1_500L))
    }

    @Test
    fun `tryckkoordinater kläms och ogiltiga värden blir mitten`() {
        assertEquals(0f, FocusLogic.clampCoordinate(-0.5f), 0.0001f)
        assertEquals(1f, FocusLogic.clampCoordinate(1.5f), 0.0001f)
        assertEquals(0.5f, FocusLogic.clampCoordinate(Float.NaN), 0.0001f)
        assertEquals(0.5f, FocusLogic.clampCoordinate(Float.POSITIVE_INFINITY), 0.0001f)
        val focus = FocusStateMachine()
        focus.onTap(Float.NaN, 2f, nowMs = 0L)
        assertEquals(FocusLogic.CENTER_X, focus.tapX, 0.0001f)
        assertEquals(1f, focus.tapY, 0.0001f)
    }

    @Test
    fun `läge från inställning och etiketter`() {
        assertEquals(FocusMode.CENTER, FocusMode.fromPref(0))
        assertEquals(FocusMode.AUTO, FocusMode.fromPref(1))
        assertEquals(FocusMode.CENTER, FocusMode.fromPref(99))
        assertEquals(FocusMode.CENTER, FocusMode.fromPref(-1))
        assertEquals("FOKUS MITTEN", FocusLogic.label(FocusMode.CENTER, tapActive = false))
        assertEquals("FOKUS AUTO", FocusLogic.label(FocusMode.AUTO, tapActive = false))
        assertEquals("FOKUS TRYCK", FocusLogic.label(FocusMode.CENTER, tapActive = true))
        assertEquals("FOKUS TRYCK", FocusLogic.label(FocusMode.AUTO, tapActive = true))
    }

    @Test
    fun `kraftig rörelse skjuter upp omfokusering men inte första fokus`() {
        val focus = FocusStateMachine()
        // Första fokuseringen efter bindning görs även vid skak.
        assertEquals(FocusAction.FOCUS_CENTER, focus.tick(1_000L, shaking = true))
        // Periodisk omfokusering skjuts upp så länge det skakar...
        assertEquals(FocusAction.NONE,
            focus.tick(1_000L + FocusLogic.REFOCUS_INTERVAL_MS, shaking = true))
        assertEquals(FocusAction.NONE,
            focus.tick(1_000L + FocusLogic.REFOCUS_INTERVAL_MS + 2_000L, shaking = true))
        // ...och görs direkt när det lugnat sig.
        assertEquals(FocusAction.FOCUS_CENTER,
            focus.tick(1_000L + FocusLogic.REFOCUS_INTERVAL_MS + 2_500L, shaking = false))
    }

    @Test
    fun `konstant skakning skjuter upp högst max tid sedan omfokuseras ändå`() {
        val focus = FocusStateMachine()
        assertEquals(FocusAction.FOCUS_CENTER, focus.tick(0L))
        val due = FocusLogic.REFOCUS_INTERVAL_MS
        // Skakar konstant från förfallodatumet: uppskjutet...
        assertEquals(FocusAction.NONE, focus.tick(due, shaking = true))
        assertEquals(FocusAction.NONE,
            focus.tick(due + FocusLogic.MAX_SHAKE_POSTPONE_MS - 1, shaking = true))
        // ...men efter max uppskjutning görs åtgärden trots skak (v10.46),
        // annars fastnar fokus vid konstant vibration.
        assertEquals(FocusAction.FOCUS_CENTER,
            focus.tick(due + FocusLogic.MAX_SHAKE_POSTPONE_MS, shaking = true))
    }

    @Test
    fun `tryckfokus återgår till mitten trots konstant skakning efter max tid`() {
        val focus = FocusStateMachine()
        assertEquals(FocusAction.FOCUS_CENTER, focus.tick(0L))
        focus.onTap(0.2f, 0.2f, nowMs = 1_000L)
        val expiry = 1_000L + FocusLogic.TAP_HOLD_MS
        assertEquals(FocusAction.NONE, focus.tick(expiry, shaking = true))
        assertEquals(FocusAction.NONE,
            focus.tick(expiry + FocusLogic.MAX_SHAKE_POSTPONE_MS - 1, shaking = true))
        assertEquals(FocusAction.FOCUS_CENTER,
            focus.tick(expiry + FocusLogic.MAX_SHAKE_POSTPONE_MS, shaking = true))
        assertFalse(focus.tapActiveAt(expiry + FocusLogic.MAX_SHAKE_POSTPONE_MS))
    }

    @Test
    fun `mittregionen är centrerad tjugo procent och alltid giltig`() {
        val bounds = FocusLogic.centerRegionBounds(4000, 3000)
        assertEquals(1600, bounds[0])
        assertEquals(1200, bounds[1])
        assertEquals(2400, bounds[2])
        assertEquals(1800, bounds[3])
        // Små/ogiltiga mått ger minst 1x1 inom ytan, aldrig krasch.
        val tiny = FocusLogic.centerRegionBounds(0, -5)
        assertTrue(tiny[2] > tiny[0])
        assertTrue(tiny[3] > tiny[1])
        val odd = FocusLogic.centerRegionBounds(4032, 3024)
        assertTrue(odd[0] >= 0 && odd[2] <= 4032)
        assertTrue(odd[1] >= 0 && odd[3] <= 3024)
        // Centrerad: marginalerna skiljer högst 1 px.
        assertTrue(kotlin.math.abs(odd[0] - (4032 - odd[2])) <= 1)
        assertTrue(kotlin.math.abs(odd[1] - (3024 - odd[3])) <= 1)
    }
}

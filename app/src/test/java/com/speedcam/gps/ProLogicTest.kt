package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tester för Pro-lås, entitlement och prenumeration (v10.35/v10.40). */
class ProLogicTest {

    @Test
    fun entitlement_purchaseOrTestUnlockGivesPro() {
        assertTrue(ProLogic.isPro(purchased = true, testUnlock = false))
        assertTrue(ProLogic.isPro(purchased = false, testUnlock = true))
        assertTrue(ProLogic.isPro(purchased = true, testUnlock = true))
        assertFalse(ProLogic.isPro(purchased = false, testUnlock = false))
    }

    @Test
    fun features_lockedWithoutProUnlockedWithPro() {
        for (feature in ProLogic.ProFeature.entries) {
            assertTrue(ProLogic.featureLocked(feature, isPro = false))
            assertFalse(ProLogic.featureLocked(feature, isPro = true))
        }
    }

    @Test
    fun quality_maxLockedWithoutProDowngradesToHigh() {
        assertTrue(ProLogic.qualityLocked(RecordingQualityLevel.MAX, isPro = false))
        assertFalse(ProLogic.qualityLocked(RecordingQualityLevel.MAX, isPro = true))
        assertFalse(ProLogic.qualityLocked(RecordingQualityLevel.HIGH, isPro = false))
        assertFalse(ProLogic.qualityLocked(RecordingQualityLevel.STANDARD, isPro = false))
        assertEquals(
            RecordingQualityLevel.HIGH,
            ProLogic.effectiveQuality(RecordingQualityLevel.MAX, isPro = false),
        )
        assertEquals(
            RecordingQualityLevel.MAX,
            ProLogic.effectiveQuality(RecordingQualityLevel.MAX, isPro = true),
        )
        assertEquals(
            RecordingQualityLevel.STANDARD,
            ProLogic.effectiveQuality(RecordingQualityLevel.STANDARD, isPro = false),
        )
    }

    @Test
    fun lensMode_allLockedWithoutProDowngradesToSelected() {
        assertTrue(ProLogic.lensModeLocked(LensMode.ALL, isPro = false))
        assertFalse(ProLogic.lensModeLocked(LensMode.ALL, isPro = true))
        assertFalse(ProLogic.lensModeLocked(LensMode.SELECTED, isPro = false))
        assertFalse(ProLogic.lensModeLocked(LensMode.AUTO_BEST, isPro = false))
        assertEquals(
            LensMode.SELECTED,
            ProLogic.effectiveLensMode(LensMode.ALL, isPro = false),
        )
        assertEquals(
            LensMode.ALL,
            ProLogic.effectiveLensMode(LensMode.ALL, isPro = true),
        )
        assertEquals(
            LensMode.AUTO_BEST,
            ProLogic.effectiveLensMode(LensMode.AUTO_BEST, isPro = false),
        )
    }

    @Test
    fun buffer_fiveMinutesLockedWithoutPro() {
        assertTrue(ProLogic.bufferChoiceLocked(5, isPro = false))
        assertFalse(ProLogic.bufferChoiceLocked(5, isPro = true))
        assertFalse(ProLogic.bufferChoiceLocked(2, isPro = false))
        assertEquals(2, ProLogic.effectiveBufferMinutes(5, isPro = false))
        assertEquals(5, ProLogic.effectiveBufferMinutes(5, isPro = true))
        assertEquals(2, ProLogic.effectiveBufferMinutes(2, isPro = false))
        assertEquals(120_000L, ProLogic.effectiveBufferMs(5, isPro = false))
        assertEquals(300_000L, ProLogic.effectiveBufferMs(5, isPro = true))
        assertEquals(120_000L, ProLogic.effectiveBufferMs(2, isPro = true))
    }

    @Test
    fun buffer_invalidPrefFallsBackToFree() {
        assertEquals(2, ProLogic.normalizedBufferMinutes(0))
        assertEquals(2, ProLogic.normalizedBufferMinutes(3))
        assertEquals(2, ProLogic.normalizedBufferMinutes(-5))
        assertEquals(2, ProLogic.effectiveBufferMinutes(99, isPro = true))
    }

    @Test
    fun evidence_lockedWithoutPro() {
        assertTrue(ProLogic.evidenceLocked(isPro = false))
        assertFalse(ProLogic.evidenceLocked(isPro = true))
    }

    @Test
    fun savedSettingsAboveFreeLimit_detectsEachProChoice() {
        assertFalse(
            ProLogic.savedSettingsAboveFreeLimit(
                RecordingQualityLevel.HIGH, LensMode.SELECTED, 2,
            )
        )
        assertTrue(
            ProLogic.savedSettingsAboveFreeLimit(
                RecordingQualityLevel.MAX, LensMode.SELECTED, 2,
            )
        )
        assertTrue(
            ProLogic.savedSettingsAboveFreeLimit(
                RecordingQualityLevel.HIGH, LensMode.ALL, 2,
            )
        )
        assertTrue(
            ProLogic.savedSettingsAboveFreeLimit(
                RecordingQualityLevel.HIGH, LensMode.SELECTED, 5,
            )
        )
    }

    @Test
    fun lockLabel_marksOnlyLockedChoices() {
        assertEquals("Max (4K) 🔒 PRO", ProLogic.lockLabel("Max (4K)", locked = true))
        assertEquals("Max (4K)", ProLogic.lockLabel("Max (4K)", locked = false))
    }

    @Test
    fun bufferWindow_fiveMinutesKeepsOlderSegments() {
        // Samma segment: utgånget i 2-minutersfönstret, kvar i 5-minuters.
        val now = 1_000_000L
        val record = SegmentRecord(
            uri = "content://video/1",
            sizeBytes = 1L,
            createdAtMs = now - 3 * 60_000L,
            locked = false,
            bufferOwned = true,
        )
        assertEquals(
            listOf("content://video/1"),
            BufferLogic.expiredBufferUris(
                listOf(record), now, ProLogic.effectiveBufferMs(5, isPro = false),
            ),
        )
        assertTrue(
            BufferLogic.expiredBufferUris(
                listOf(record), now, ProLogic.effectiveBufferMs(5, isPro = true),
            ).isEmpty()
        )
        // Låsning vid händelse tar med 3 minuter gamla segment med Pro.
        assertTrue(
            BufferLogic.bufferUrisToLock(
                listOf(record), now, ProLogic.effectiveBufferMs(5, isPro = false),
            ).isEmpty()
        )
        assertEquals(
            listOf("content://video/1"),
            BufferLogic.bufferUrisToLock(
                listOf(record), now, ProLogic.effectiveBufferMs(5, isPro = true),
            ),
        )
    }

    @Test
    fun sessionBufferMs_capturedWindowSurvivesProToggleMidSession() {
        // Sessionen startade med Pro/5 min: testupplåsning av mitt i
        // inspelningen får inte radera 2–5 min gamla segment (v10.36).
        assertEquals(
            300_000L,
            ProLogic.sessionBufferMs(
                sessionActive = true, capturedSessionMs = 300_000L,
                prefMinutes = 5, isPro = false,
            ),
        )
        // Och tvärtom: gratissession förlängs inte i efterhand.
        assertEquals(
            120_000L,
            ProLogic.sessionBufferMs(
                sessionActive = true, capturedSessionMs = 120_000L,
                prefMinutes = 5, isPro = true,
            ),
        )
        // Utanför session gäller aktuellt effektivt fönster.
        assertEquals(
            120_000L,
            ProLogic.sessionBufferMs(
                sessionActive = false, capturedSessionMs = 300_000L,
                prefMinutes = 5, isPro = false,
            ),
        )
        assertEquals(
            300_000L,
            ProLogic.sessionBufferMs(
                sessionActive = false, capturedSessionMs = 0L,
                prefMinutes = 5, isPro = true,
            ),
        )
    }

    // ---- Prenumeration (v10.40) ----

    @Test
    fun subscription_plansAndPrices() {
        assertEquals("speedcam_pro", ProLogic.PRODUCT_ID)
        assertEquals("monthly", ProLogic.BillingPlan.MONTHLY.basePlanId)
        assertEquals("P1M", ProLogic.BillingPlan.MONTHLY.billingPeriod)
        assertEquals(89, ProLogic.BillingPlan.MONTHLY.fallbackPriceSek)
        assertEquals("yearly", ProLogic.BillingPlan.YEARLY.basePlanId)
        assertEquals("P1Y", ProLogic.BillingPlan.YEARLY.billingPeriod)
        assertEquals(700, ProLogic.BillingPlan.YEARLY.fallbackPriceSek)
        // Årsplanen sparar 89*12-700 = 368 kr.
        assertEquals(368, ProLogic.YEARLY_SAVINGS_SEK)
        assertEquals(
            ProLogic.BillingPlan.MONTHLY,
            ProLogic.BillingPlan.fromBasePlanId("monthly"),
        )
        assertEquals(
            ProLogic.BillingPlan.YEARLY,
            ProLogic.BillingPlan.fromBasePlanId("yearly"),
        )
        assertEquals(null, ProLogic.BillingPlan.fromBasePlanId("weekly"))
        assertEquals(null, ProLogic.BillingPlan.fromBasePlanId(null))
    }

    @Test
    fun subscription_selectOfferPicksBasePlanWithoutIntro() {
        val offers = listOf(
            ProLogic.OfferInfo("monthly", "P1M", "intro-offer"),
            ProLogic.OfferInfo("monthly", "P1M", null),
            ProLogic.OfferInfo("yearly", "P1Y", null),
            // Fel period för yearly ska aldrig väljas.
            ProLogic.OfferInfo("yearly", "P1M", null),
        )
        assertEquals(
            ProLogic.OfferInfo("monthly", "P1M", null),
            ProLogic.selectOffer(ProLogic.BillingPlan.MONTHLY, offers),
        )
        assertEquals(
            ProLogic.OfferInfo("yearly", "P1Y", null),
            ProLogic.selectOffer(ProLogic.BillingPlan.YEARLY, offers),
        )
        // Saknas planen hos Play blir det null (appen säger det ärligt).
        assertEquals(
            null,
            ProLogic.selectOffer(ProLogic.BillingPlan.YEARLY, offers.take(2)),
        )
        assertEquals(
            null,
            ProLogic.selectOffer(ProLogic.BillingPlan.MONTHLY, emptyList()),
        )
    }

    @Test
    fun subscription_onlyPurchasedEntitles() {
        // PURCHASED = aktiv, grace period eller uppsagd till periodslut.
        assertTrue(
            ProLogic.subscriptionEntitled(ProLogic.PurchaseStateKind.PURCHASED)
        )
        // Väntande betalning låser aldrig upp.
        assertFalse(
            ProLogic.subscriptionEntitled(ProLogic.PurchaseStateKind.PENDING)
        )
        assertFalse(
            ProLogic.subscriptionEntitled(ProLogic.PurchaseStateKind.UNSPECIFIED)
        )
    }

    @Test
    fun testUnlock_debugOnlyNeverInRelease() {
        assertTrue(ProLogic.testUnlockEffective(testUnlockPref = true, debugBuild = true))
        // Release/AAB: sparad testupplåsning ger aldrig Pro.
        assertFalse(ProLogic.testUnlockEffective(testUnlockPref = true, debugBuild = false))
        assertFalse(ProLogic.testUnlockEffective(testUnlockPref = false, debugBuild = true))
        assertFalse(
            ProLogic.entitlement(
                subscriptionActive = false, testUnlockPref = true, debugBuild = false,
            ).isPro
        )
        assertTrue(
            ProLogic.entitlement(
                subscriptionActive = false, testUnlockPref = true, debugBuild = true,
            ).isPro
        )
        // Aktiv prenumeration ger Pro i båda buildtyperna.
        assertTrue(
            ProLogic.entitlement(
                subscriptionActive = true, testUnlockPref = false, debugBuild = false,
            ).isPro
        )
    }

    @Test
    fun subscription_manageUrl() {
        assertEquals(
            "https://play.google.com/store/account/subscriptions" +
                "?sku=speedcam_pro&package=com.speedcamgps.app",
            ProLogic.manageSubscriptionUrl("com.speedcamgps.app"),
        )
    }
}

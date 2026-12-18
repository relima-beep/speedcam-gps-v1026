package com.speedcam.gps

/**
 * Ren, testbar logik för SpeedCam Pro (v10.35, prenumeration v10.40):
 * vilka funktioner som kräver Pro, hur sparade inställningar över
 * gratisgränsen hanteras och vad som räknas som Pro (aktiv
 * prenumeration via Google Play, eller testupplåsning enbart i
 * debug-build under utveckling).
 *
 * Gratisnivå: upp till Hög kvalitet (1080p), en baklins (+ front som
 * förut), buffert 2 minuter. Pro låser upp Max/4K, Alla linser,
 * buffert 5 minuter och bevisklipp.
 *
 * Sparade inställningar över gratisgränsen raderas INTE: de behålls i
 * inställningarna men den effektiva användningen nedgraderas till
 * gratisnivån tills Pro aktiveras (köp eller testupplåsning). Då
 * återkommer användarens val automatiskt vid upplåsning, och ingen
 * inspelning sker tyst i en låst inställning.
 */
object ProLogic {
    /**
     * Produkt-id för prenumerationen i Google Play Console (v10.40,
     * ersätter engångsköpet med samma id från v10.35 – produkten måste
     * skapas som prenumeration, se docs/PRO.md).
     */
    const val PRODUCT_ID = "speedcam_pro"

    /** Base plan-id:n i Play Console, exakt som de ska skapas där. */
    const val BASE_PLAN_MONTHLY = "monthly"
    const val BASE_PLAN_YEARLY = "yearly"

    /** Fallback-priser (SEK) tills Play svarat med riktiga priser. */
    const val MONTHLY_PRICE_SEK = 49
    const val YEARLY_PRICE_SEK = 399

    /** Vad årsplanen sparar mot 12 månadsbetalningar: 49*12-399 = 189 kr. */
    val YEARLY_SAVINGS_SEK: Int get() = MONTHLY_PRICE_SEK * 12 - YEARLY_PRICE_SEK

    /** Prenumerationsplanerna användaren kan välja mellan. */
    enum class BillingPlan(
        val basePlanId: String,
        /** ISO 8601-period som Play använder för base plan. */
        val billingPeriod: String,
        val fallbackPriceSek: Int,
    ) {
        MONTHLY(BASE_PLAN_MONTHLY, "P1M", MONTHLY_PRICE_SEK),
        YEARLY(BASE_PLAN_YEARLY, "P1Y", YEARLY_PRICE_SEK);

        companion object {
            fun fromBasePlanId(basePlanId: String?): BillingPlan? =
                entries.firstOrNull { it.basePlanId == basePlanId }
        }
    }

    /**
     * Ett erbjudande (base plan) som Play returnerat, i ren form så att
     * valet kan testas utan Billing-biblioteket. [offerId] är null för
     * själva base plan-erbjudandet; introduktions-/proverjudanden har
     * ett offer-id och ska inte väljas i stället för ordinarie pris.
     */
    data class OfferInfo(
        val basePlanId: String,
        val billingPeriod: String,
        val offerId: String?,
    )

    /**
     * Väljer erbjudandet för [plan]: rätt base plan, rätt period och
     * helst utan offer-id (ordinarie pris, ingen intro/provperiod som
     * appen inte utlovar). Null om Play inte returnerat planen.
     */
    fun selectOffer(plan: BillingPlan, offers: List<OfferInfo>): OfferInfo? {
        val matching = offers.filter {
            it.basePlanId == plan.basePlanId && it.billingPeriod == plan.billingPeriod
        }
        return matching.firstOrNull { it.offerId.isNullOrEmpty() }
            ?: matching.firstOrNull()
    }

    /** Köptillstånd i ren form (motsvarar Play Billings PurchaseState). */
    enum class PurchaseStateKind { PURCHASED, PENDING, UNSPECIFIED }

    /**
     * Ger prenumerationen Pro just nu? Bara PURCHASED. Play returnerar
     * prenumerationer som PURCHASED även under grace period och efter
     * uppsägning fram till periodens slut, så de behåller Pro – det är
     * Plays beslut, appen gissar inte. PENDING (väntande betalning)
     * låser aldrig upp, och en prenumeration på hold/utgången
     * returneras inte som PURCHASED av Play, så den ger inte Pro.
     */
    fun subscriptionEntitled(state: PurchaseStateKind): Boolean =
        state == PurchaseStateKind.PURCHASED

    /** Länk för att hantera/avsluta prenumerationen i Google Play. */
    fun manageSubscriptionUrl(packageName: String): String =
        "https://play.google.com/store/account/subscriptions" +
            "?sku=$PRODUCT_ID&package=$packageName"

    const val FREE_BUFFER_MINUTES = 2
    const val PRO_BUFFER_MINUTES = 5

    /** Valbara buffertlängder i minuter. */
    val BUFFER_MINUTE_CHOICES = listOf(FREE_BUFFER_MINUTES, PRO_BUFFER_MINUTES)

    enum class ProFeature(val label: String) {
        MAX_QUALITY("Max-kvalitet (4K)"),
        ALL_LENSES("Alla linser samtidigt"),
        LONG_BUFFER("Buffert 5 minuter"),
        EVIDENCE_PACKAGE("Bevisklipp"),
        CLOUD_VAULT("Molnvalv"),
    }

    /**
     * Vad som ger Pro: en aktiv prenumeration (verifierad mot Play,
     * cachad för offline) eller testupplåsningen. Testupplåsningen
     * gäller ENBART i debug-build (v10.40): i release/AAB kan den
     * aldrig ge Pro, oavsett sparad inställning – se [entitlement].
     * [purchased] behåller namnet från engångsköpstiden men betyder
     * numera "aktiv prenumeration".
     */
    data class Entitlement(
        val purchased: Boolean,
        val testUnlock: Boolean,
    ) {
        val isPro: Boolean get() = purchased || testUnlock
    }

    fun isPro(purchased: Boolean, testUnlock: Boolean): Boolean =
        Entitlement(purchased, testUnlock).isPro

    /** Testupplåsning får bara verka i debug-build, aldrig i release. */
    fun testUnlockEffective(testUnlockPref: Boolean, debugBuild: Boolean): Boolean =
        debugBuild && testUnlockPref

    /**
     * Bygger entitlement säkert: testupplåsningen filtreras bort i
     * release-build så Pro aldrig kan låsas upp gratis där.
     */
    fun entitlement(
        subscriptionActive: Boolean,
        testUnlockPref: Boolean,
        debugBuild: Boolean,
    ): Entitlement = Entitlement(
        purchased = subscriptionActive,
        testUnlock = testUnlockEffective(testUnlockPref, debugBuild),
    )

    /** Sant när funktionen är låst för den här användaren. */
    fun featureLocked(feature: ProFeature, isPro: Boolean): Boolean = !isPro

    // ---- Bildkvalitet ----

    fun qualityLocked(level: RecordingQualityLevel, isPro: Boolean): Boolean =
        level == RecordingQualityLevel.MAX && !isPro

    /** Effektiv kvalitet: Max utan Pro blir Hög (1080p), aldrig tyst 4K. */
    fun effectiveQuality(level: RecordingQualityLevel, isPro: Boolean): RecordingQualityLevel =
        if (qualityLocked(level, isPro)) RecordingQualityLevel.HIGH else level

    // ---- Linser ----

    fun lensModeLocked(mode: LensMode, isPro: Boolean): Boolean =
        mode == LensMode.ALL && !isPro

    /** Effektivt linsläge: Alla linser utan Pro blir Vald lins. */
    fun effectiveLensMode(mode: LensMode, isPro: Boolean): LensMode =
        if (lensModeLocked(mode, isPro)) LensMode.SELECTED else mode

    // ---- Buffertlängd ----

    /** Normaliserar sparat buffertval; okända värden blir gratisnivån. */
    fun normalizedBufferMinutes(prefMinutes: Int): Int =
        if (prefMinutes in BUFFER_MINUTE_CHOICES) prefMinutes else FREE_BUFFER_MINUTES

    fun bufferChoiceLocked(minutes: Int, isPro: Boolean): Boolean =
        normalizedBufferMinutes(minutes) > FREE_BUFFER_MINUTES && !isPro

    /** Effektiv buffertlängd i minuter: 5 utan Pro blir 2. */
    fun effectiveBufferMinutes(prefMinutes: Int, isPro: Boolean): Int =
        if (bufferChoiceLocked(prefMinutes, isPro)) {
            FREE_BUFFER_MINUTES
        } else {
            normalizedBufferMinutes(prefMinutes)
        }

    /** Effektivt buffertfönster i millisekunder för radering/låsning. */
    fun effectiveBufferMs(prefMinutes: Int, isPro: Boolean): Long =
        effectiveBufferMinutes(prefMinutes, isPro) * 60_000L

    /**
     * Buffertfönstret som gäller just nu: under en pågående session det
     * fönster sessionen startade med, så att Pro som slås av/på mitt i
     * inspelningen (testupplåsning, köp, återbetalning) aldrig plötsligt
     * raderar segment som spelades in under 5-minuterslöftet eller
     * förlänger gratisbufferten i efterhand. Utanför session gäller
     * aktuellt effektivt fönster.
     */
    fun sessionBufferMs(
        sessionActive: Boolean,
        capturedSessionMs: Long,
        prefMinutes: Int,
        isPro: Boolean,
    ): Long =
        if (sessionActive && capturedSessionMs > 0L) capturedSessionMs
        else effectiveBufferMs(prefMinutes, isPro)

    // ---- Bevisklipp ----

    fun evidenceLocked(isPro: Boolean): Boolean = !isPro

    /** Molnvalvet (v10.51) kräver Pro, som bevisklippet det bygger på. */
    fun cloudVaultLocked(isPro: Boolean): Boolean = !isPro

    /**
     * Sant när sparade inställningar ligger över gratisgränsen. Används
     * för att visa ett ärligt besked ("dina val behålls men används på
     * gratisnivå tills Pro aktiveras") i stället för tyst nedgradering.
     */
    fun savedSettingsAboveFreeLimit(
        quality: RecordingQualityLevel,
        lensMode: LensMode,
        bufferMinutes: Int,
    ): Boolean =
        quality == RecordingQualityLevel.MAX ||
            lensMode == LensMode.ALL ||
            normalizedBufferMinutes(bufferMinutes) > FREE_BUFFER_MINUTES

    /** Etikett med låsmarkering för inställningsval, t.ex. "Max (4K) 🔒 PRO". */
    fun lockLabel(label: String, locked: Boolean): String =
        if (locked) "$label 🔒 PRO" else label
}

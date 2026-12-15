package com.speedcam.gps

/**
 * Ren, testbar logik för SpeedCam Pro (v10.35): vilka funktioner som
 * kräver Pro, hur sparade inställningar över gratisgränsen hanteras och
 * vad som räknas som Pro (riktigt köp via Google Play eller testupplåsning
 * under utveckling).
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
    /** Produkt-id för engångsköpet i Google Play Console. */
    const val PRODUCT_ID = "speedcam_pro"

    const val FREE_BUFFER_MINUTES = 2
    const val PRO_BUFFER_MINUTES = 5

    /** Valbara buffertlängder i minuter. */
    val BUFFER_MINUTE_CHOICES = listOf(FREE_BUFFER_MINUTES, PRO_BUFFER_MINUTES)

    enum class ProFeature(val label: String) {
        MAX_QUALITY("Max-kvalitet (4K)"),
        ALL_LENSES("Alla linser samtidigt"),
        LONG_BUFFER("Buffert 5 minuter"),
        EVIDENCE_PACKAGE("Bevisklipp"),
    }

    /**
     * Vad som ger Pro: ett verifierat köp (cache från Play Billing) eller
     * testupplåsningen under utveckling. Testupplåsningen ska tas bort
     * eller döljas före publicering på Google Play (se docs/PRO.md).
     */
    data class Entitlement(
        val purchased: Boolean,
        val testUnlock: Boolean,
    ) {
        val isPro: Boolean get() = purchased || testUnlock
    }

    fun isPro(purchased: Boolean, testUnlock: Boolean): Boolean =
        Entitlement(purchased, testUnlock).isPro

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

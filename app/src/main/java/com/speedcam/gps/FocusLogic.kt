package com.speedcam.gps

/**
 * Ren, testbar fokuslogik för v10.33-fokus.
 *
 * Problemet Oleg beskrev: bilden kunde vara ofokuserad väldigt länge.
 * Lösningen är två delar:
 * 1. Kontinuerlig autofokus på mitten av bilden – kamerans
 *    kontinuerliga video-AF (CONTROL_AF_MODE_CONTINUOUS_VIDEO) med
 *    AF-region i mitten, satt via Camera2Interop i MainActivity.
 *    VIKTIGT (v10.46): en FocusMeteringAction med FLAG_AF låser
 *    fokusavståndet och stänger av kontinuerlig AF tills den
 *    avbryts (CameraX-dokumentationen). Tidigare kod körde en sådan
 *    åtgärd mot mitten med disableAutoCancel() var 6:e sekund –
 *    resultatet på Olegs S23+ var exakt det dokumentationen säger:
 *    fokus fastnade på ett avstånd ("samma focus vart man än
 *    tittar"). Mittläget ska därför ALDRIG låsa AF; periodisk
 *    åtgärd är bara att släppa eventuella lås
 *    (cancelFocusAndMetering) så kontinuerlig AF äger fokus.
 * 2. Tryck på förhandsvisningen sätter fokus där användaren trycker;
 *    efter [FocusLogic.TAP_HOLD_MS] utan nytt tryck återgår fokus
 *    automatiskt till mitten (eller till kamerans vanliga auto i
 *    läget AUTO).
 *
 * Den här filen innehåller bara besluten – själva CameraX-anropen
 * (FocusMeteringAction) görs i MainActivity och kan misslyckas utan
 * att logiken påverkas.
 */

/** Fokusläge valt av användaren. */
enum class FocusMode {
    /** Kontinuerlig autofokus på mitten (standard) + tryck för fokus. */
    CENTER,

    /** Kamerans vanliga autofokus + tryck för fokus. */
    AUTO;

    companion object {
        fun fromPref(value: Int): FocusMode = entries.getOrElse(value) { CENTER }
    }
}

/** Vad fokus ska göra just nu, enligt [FocusStateMachine.tick]. */
enum class FocusAction {
    /** Inget – fokus ligger redan rätt / väntar. */
    NONE,

    /** Fokusera (om) på mitten av bilden. */
    FOCUS_CENTER,

    /** Släpp tryckfokus och återgå till kamerans vanliga auto. */
    RELEASE_TO_AUTO,
}

object FocusLogic {
    /** Mittpunkten i normaliserade koordinater (0..1). */
    const val CENTER_X = 0.5f
    const val CENTER_Y = 0.5f

    /**
     * Så ofta mittfokus upprepas. 6 sekunder sedan v10.41 (var 3 s):
     * Olegs telefontest visade fokusjakt vid skak/mörker, och kamerans
     * kontinuerliga AF sköter finjusteringen däremellan. Vid kraftig
     * rörelse skjuts omfokuseringen dessutom upp (se tick).
     */
    const val REFOCUS_INTERVAL_MS = 6_000L

    /** Så länge ett tryckfokus gäller innan fokus återgår till mitten. */
    const val TAP_HOLD_MS = 5_000L

    /**
     * Max tid kraftig rörelse får skjuta upp en omfokusering/återgång
     * till mitten (v10.46). Före detta kunde konstant skakning
     * (sparkcykel, gång, bilvibrationer över tröskeln) skjuta upp
     * för evigt, så fokus aldrig återställdes.
     */
    const val MAX_SHAKE_POSTPONE_MS = 12_000L

    /** AF-regionens storlek som andel av sensorns aktiva yta. */
    const val CENTER_REGION_FRACTION = 0.2f

    /**
     * Mittregionens gränser [left, top, right, bottom] i en yta om
     * [width]×[height] (sensorns aktiva array). Minst 1×1 px, alltid
     * inom ytan; ogiltiga mått ger hela ytan klämd till minst 1×1.
     */
    fun centerRegionBounds(width: Int, height: Int): IntArray {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val regionW = (w * CENTER_REGION_FRACTION).toInt().coerceIn(1, w)
        val regionH = (h * CENTER_REGION_FRACTION).toInt().coerceIn(1, h)
        val left = (w - regionW) / 2
        val top = (h - regionH) / 2
        return intArrayOf(left, top, left + regionW, top + regionH)
    }

    /** Klämmer en tryckkoordinat till 0..1; NaN/oändligt blir mitten. */
    fun clampCoordinate(value: Float): Float =
        if (value.isNaN() || value.isInfinite()) CENTER_X else value.coerceIn(0f, 1f)

    /** Kort svensk etikett för statusraden. */
    fun label(mode: FocusMode, tapActive: Boolean): String = when {
        tapActive -> "FOKUS TRYCK"
        mode == FocusMode.CENTER -> "FOKUS MITTEN"
        else -> "FOKUS AUTO"
    }
}

/**
 * Tillståndsmaskin för fokus. Alla tider är monotona millisekunder
 * (elapsedRealtime i appen) som skickas in, så logiken kan testas
 * utan klocka.
 */
class FocusStateMachine(mode: FocusMode = FocusMode.CENTER) {
    var mode: FocusMode = mode
        private set

    /** Normaliserad tryckpunkt, giltig medan [tapActiveAt] är sann. */
    var tapX: Float = FocusLogic.CENTER_X
        private set
    var tapY: Float = FocusLogic.CENTER_Y
        private set

    private var tapAtMs: Long? = null
    private var lastCenterFocusMs: Long? = null
    private var shakePostponedSinceMs: Long? = null

    /** Sant om skakning fortfarande får skjuta upp vid [nowMs]. */
    private fun shakeMayPostpone(nowMs: Long): Boolean {
        val since = shakePostponedSinceMs
        if (since == null) {
            shakePostponedSinceMs = nowMs
            return true
        }
        return nowMs - since < FocusLogic.MAX_SHAKE_POSTPONE_MS
    }

    /** Byter läge; tryckfokus släpps och mittfokus tvingas fram direkt. */
    fun setMode(newMode: FocusMode) {
        mode = newMode
        tapAtMs = null
        lastCenterFocusMs = null
        shakePostponedSinceMs = null
    }

    /** Ny kamera bunden (start/linsbyte): fokusera om direkt. */
    fun onCameraBound() {
        tapAtMs = null
        lastCenterFocusMs = null
        shakePostponedSinceMs = null
    }

    /** Användaren tryckte på förhandsvisningen (normaliserat 0..1). */
    fun onTap(x: Float, y: Float, nowMs: Long) {
        tapX = FocusLogic.clampCoordinate(x)
        tapY = FocusLogic.clampCoordinate(y)
        tapAtMs = nowMs
        shakePostponedSinceMs = null
    }

    /** Sant medan ett tryckfokus fortfarande gäller vid [nowMs]. */
    fun tapActiveAt(nowMs: Long): Boolean {
        val tapAt = tapAtMs ?: return false
        return nowMs - tapAt < FocusLogic.TAP_HOLD_MS
    }

    /**
     * Beslutar nästa fokusåtgärd. Anropas regelbundet (t.ex. var
     * 500 ms) och efter händelser. Returnerar [FocusAction.FOCUS_CENTER]
     * direkt efter bindning/lägesbyte, när ett tryckfokus gått ut i
     * CENTER-läge, och därefter var [FocusLogic.REFOCUS_INTERVAL_MS].
     * I AUTO-läge returneras [FocusAction.RELEASE_TO_AUTO] en gång när
     * tryckfokus går ut, annars [FocusAction.NONE].
     */
    fun tick(nowMs: Long, shaking: Boolean = false): FocusAction {
        val tapAt = tapAtMs
        if (tapAt != null) {
            if (nowMs - tapAt < FocusLogic.TAP_HOLD_MS) return FocusAction.NONE
            // Tryckfokus har gått ut men telefonen skakar kraftigt:
            // vänta med återgången tills det lugnat sig (v10.41) –
            // men högst MAX_SHAKE_POSTPONE_MS (v10.46), annars kan
            // konstant vibration låsa kvar tryckfokus för evigt.
            if (shaking && mode == FocusMode.CENTER && shakeMayPostpone(nowMs)) {
                return FocusAction.NONE
            }
            // Tryckfokus har gått ut.
            tapAtMs = null
            shakePostponedSinceMs = null
            return if (mode == FocusMode.CENTER) {
                lastCenterFocusMs = nowMs
                FocusAction.FOCUS_CENTER
            } else {
                FocusAction.RELEASE_TO_AUTO
            }
        }
        if (mode == FocusMode.AUTO) return FocusAction.NONE
        // Kraftig rörelse: skjut upp periodisk omfokusering, den ger
        // bara fokusjakt i skak/mörker (v10.41). Första fokuseringen
        // efter bindning/lägesbyte görs alltid. Uppskjutningen är
        // tidsbegränsad (v10.46): efter MAX_SHAKE_POSTPONE_MS görs
        // åtgärden ändå, så fokus aldrig fastnar vid konstant skak.
        val lastFocus = lastCenterFocusMs
        if (shaking && lastFocus != null &&
            nowMs - lastFocus >= FocusLogic.REFOCUS_INTERVAL_MS &&
            shakeMayPostpone(nowMs)
        ) return FocusAction.NONE
        if (!shaking) shakePostponedSinceMs = null
        val last = lastCenterFocusMs
        if (last == null || nowMs - last >= FocusLogic.REFOCUS_INTERVAL_MS) {
            lastCenterFocusMs = nowMs
            shakePostponedSinceMs = null
            return FocusAction.FOCUS_CENTER
        }
        return FocusAction.NONE
    }

    /**
     * Tvingar fram mittfokus vid nästa [tick] (t.ex. inspelningsstart),
     * om inget tryckfokus gäller just nu.
     */
    fun requestCenterRefocus(nowMs: Long) {
        if (!tapActiveAt(nowMs)) lastCenterFocusMs = null
    }
}

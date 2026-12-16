package com.speedcam.gps

/**
 * Ren, testbar fokuslogik för v10.33-fokus.
 *
 * Problemet Oleg beskrev: bilden kunde vara ofokuserad väldigt länge.
 * Lösningen är två delar:
 * 1. Kontinuerlig autofokus på mitten av bilden – en metering-åtgärd
 *    mot mittpunkten som upprepas med jämna mellanrum, så fokus aldrig
 *    fastnar på fel avstånd. (I MainActivity kombineras det med
 *    kamerans kontinuerliga video-AF där linsen stöder det.)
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

    /** Byter läge; tryckfokus släpps och mittfokus tvingas fram direkt. */
    fun setMode(newMode: FocusMode) {
        mode = newMode
        tapAtMs = null
        lastCenterFocusMs = null
    }

    /** Ny kamera bunden (start/linsbyte): fokusera om direkt. */
    fun onCameraBound() {
        tapAtMs = null
        lastCenterFocusMs = null
    }

    /** Användaren tryckte på förhandsvisningen (normaliserat 0..1). */
    fun onTap(x: Float, y: Float, nowMs: Long) {
        tapX = FocusLogic.clampCoordinate(x)
        tapY = FocusLogic.clampCoordinate(y)
        tapAtMs = nowMs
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
            // vänta med omfokusering tills det lugnat sig (v10.41).
            if (shaking && mode == FocusMode.CENTER) return FocusAction.NONE
            // Tryckfokus har gått ut.
            tapAtMs = null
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
        // efter bindning/lägesbyte görs alltid.
        if (shaking && lastCenterFocusMs != null) return FocusAction.NONE
        val last = lastCenterFocusMs
        if (last == null || nowMs - last >= FocusLogic.REFOCUS_INTERVAL_MS) {
            lastCenterFocusMs = nowMs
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

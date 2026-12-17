package com.speedcam.gps

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Bild-i-bild-logik (v10.43): frontkamerans film som liten ruta ovanpå
 * bakkamerans film i samma exporterade video.
 *
 * Ren, testbar logik utan Android-importer – samma mönster som
 * [DuplicateLogic] och övriga *Logic-filer. Tre delar:
 * 1. [layout] – PiP-rutans rektangel (position, storlek, marginal,
 *    hörnradie) för en given utdatastorlek, stående som liggande.
 * 2. [bestFrontFor] – parning: vilken frontfilm hör till en bakfilm,
 *    avgjort på överlappande tidsfönster (starttid + längd).
 * 3. [timingPlan] / [clampedFrontOffsetMs] – tidsförskjutningen mellan
 *    filmerna, översatt till gap/klippning för kompositionen.
 *
 * Bakgrund: bak- och frontsegment startas i samma takt och delar
 * SegmentState i MainActivity, men fronten startar strax före baken
 * (startFrontSegment anropas före bakinspelningens start) och kan
 * avslutas sent vid segmentbyte. Starttiderna skiljer därför typiskt
 * med några hundra millisekunder, ibland mer – parningen bygger på
 * överlapp, inte på exakt samma starttid.
 */
object PipLogic {

    /** Vilket hörn PiP-rutan sitter i. Höger sida i båda fallen. */
    enum class PipCorner { BOTTOM_RIGHT, TOP_RIGHT }

    /**
     * PiP-rutans placering i utdatavideons pixelkoordinater
     * (origo uppe till vänster, som Canvas/Media3-ytan).
     * Bredd/höjd är jämna tal (videokodare kräver det i praktiken).
     */
    data class PipRect(
        val left: Int,
        val top: Int,
        val width: Int,
        val height: Int,
        val cornerRadiusPx: Int,
        val marginPx: Int,
    ) {
        val right: Int get() = left + width
        val bottom: Int get() = top + height
        val centerX: Float get() = left + width / 2f
        val centerY: Float get() = top + height / 2f

        /** Rutans storlek som andel av utdatavideon (0–1). */
        fun widthFractionOf(outputWidth: Int): Float =
            if (outputWidth > 0) width.toFloat() / outputWidth else 0f

        fun heightFractionOf(outputHeight: Int): Float =
            if (outputHeight > 0) height.toFloat() / outputHeight else 0f

        /**
         * Rutans mitt i Media3:s ankar-koordinater (-1..1, y uppåt),
         * för StaticOverlaySettings.setBackgroundFrameAnchor med
         * overlayFrameAnchor (0, 0). Till exempel nere/höger ger
         * positiv x och negativ y.
         */
        fun centerAnchorX(outputWidth: Int): Float =
            if (outputWidth > 0) (centerX / outputWidth) * 2f - 1f else 0f

        fun centerAnchorY(outputHeight: Int): Float =
            if (outputHeight > 0) 1f - (centerY / outputHeight) * 2f else 0f
    }

    /** Standardbredd liggande: ~28 % av videobredden. */
    const val DEFAULT_WIDTH_FRACTION_LANDSCAPE = 0.28

    /**
     * Standardbredd stående: 28 % av en smal bredd blir en oanvändbart
     * liten ruta (302 px på 1080×1920), så stående video får en större
     * andel. Höjdtaket i [layout] hindrar ändå rutan från att ta över.
     */
    const val DEFAULT_WIDTH_FRACTION_PORTRAIT = 0.42

    /** Standardbredd kvadratisk video, mellan de två ovan. */
    const val DEFAULT_WIDTH_FRACTION_SQUARE = 0.34

    /** Marginal mot videokanten, andel av videons korta sida. */
    const val MARGIN_FRACTION_OF_SHORT_SIDE = 0.025

    /** Hörnradie som andel av rutans bredd. */
    const val CORNER_RADIUS_FRACTION_OF_WIDTH = 0.06

    /** Rutans höjd får aldrig överstiga denna andel av videohöjden. */
    const val MAX_HEIGHT_FRACTION = 0.45

    /** Frontaspekt (bredd/höjd) när den är okänd: 16:9. */
    const val DEFAULT_FRONT_ASPECT = 16.0 / 9.0

    // Rimliga gränser för frontaspekten: 9:16 stående (0,5625) till
    // ultrabred. Extremvärden utanför klampas i stället för att ge en
    // trasig ruta.
    private const val MIN_FRONT_ASPECT = 0.4
    private const val MAX_FRONT_ASPECT = 2.5
    private const val MIN_WIDTH_FRACTION = 0.05
    private const val MAX_WIDTH_FRACTION = 0.9

    /**
     * Beräknar PiP-rektangeln för en utdatavideo på
     * [outputWidth]×[outputHeight] pixlar.
     *
     * @param corner nere/höger (standard) eller uppe/höger.
     * @param frontAspectRatio frontvideons bredd/höjd, t.ex. 16.0/9.0
     *   liggande eller 9.0/16.0 stående. Null eller ogiltigt värde ger
     *   16:9. Aspekten bevaras alltid – rutan förvrängs aldrig.
     * @param widthFraction rutans bredd som andel av videobredden.
     *   Null ger automatik: ~28 % liggande, större andel stående (se
     *   [DEFAULT_WIDTH_FRACTION_PORTRAIT]). Explicit värde klampas
     *   till 5–90 %.
     * @return rektangeln, eller null om utdatamåtten är ogiltiga eller
     *   så små att ingen ruta får plats inom marginalerna.
     */
    fun layout(
        outputWidth: Int,
        outputHeight: Int,
        corner: PipCorner = PipCorner.BOTTOM_RIGHT,
        frontAspectRatio: Double? = null,
        widthFraction: Double? = null,
    ): PipRect? {
        if (outputWidth <= 0 || outputHeight <= 0) return null
        val shortSide = min(outputWidth, outputHeight)
        val margin = max(4, (shortSide * MARGIN_FRACTION_OF_SHORT_SIDE).roundToInt())
            .coerceAtMost(shortSide / 4)
        val maxWidth = outputWidth - margin * 2
        val maxHeight = min(
            outputHeight - margin * 2,
            (outputHeight * MAX_HEIGHT_FRACTION).roundToInt(),
        )
        if (maxWidth < 2 || maxHeight < 2) return null

        val aspect = (frontAspectRatio ?: DEFAULT_FRONT_ASPECT)
            .takeIf { it.isFinite() && it > 0.0 }
            ?.coerceIn(MIN_FRONT_ASPECT, MAX_FRONT_ASPECT)
            ?: DEFAULT_FRONT_ASPECT
        val fraction = (widthFraction ?: when {
            outputWidth > outputHeight -> DEFAULT_WIDTH_FRACTION_LANDSCAPE
            outputWidth < outputHeight -> DEFAULT_WIDTH_FRACTION_PORTRAIT
            else -> DEFAULT_WIDTH_FRACTION_SQUARE
        }).takeIf { it.isFinite() }
            ?.coerceIn(MIN_WIDTH_FRACTION, MAX_WIDTH_FRACTION)
            ?: DEFAULT_WIDTH_FRACTION_LANDSCAPE

        var width = min((outputWidth * fraction).roundToInt(), maxWidth)
        var height = (width / aspect).roundToInt()
        if (height > maxHeight) {
            // Stående frontvideo (eller liten videohöjd): höjdtaket
            // styr, bredden krymper så aspekten bevaras.
            height = maxHeight
            width = min((height * aspect).roundToInt(), maxWidth)
        }
        // Jämna mått för videokodaren; avrunda nedåt så rutan aldrig
        // växer förbi marginal/tak.
        width = evenDown(width)
        height = evenDown(height)
        if (width < 2 || height < 2) return null

        val left = outputWidth - margin - width
        val top = when (corner) {
            PipCorner.BOTTOM_RIGHT -> outputHeight - margin - height
            PipCorner.TOP_RIGHT -> margin
        }
        val cornerRadius = (width * CORNER_RADIUS_FRACTION_OF_WIDTH).roundToInt()
            .coerceIn(0, min(width, height) / 2)
        return PipRect(
            left = left,
            top = top,
            width = width,
            height = height,
            cornerRadiusPx = cornerRadius,
            marginPx = margin,
        )
    }

    private fun evenDown(value: Int): Int = if (value % 2 == 0) value else value - 1

    // ---------- Kompositörgeometri (v10.44-pipfix) ----------

    /**
     * Sekvensordning i Media3-kompositionen (v10.49, verifierat mot
     * Media3 1.6.1-källkoden DefaultVideoCompositor + Androids
     * VideoCompositorSettings-guide): FÖRSTA sekvensen är primär och
     * ritas ÖVERST ("the first registered source is on the very
     * top"; guiden: "Use the first sequence as the overlay", andra
     * sekvensen är bakgrund). Fronten MÅSTE därför vara sekvens 0
     * (overlay-rutan) och bakfilmen sekvens 1 (bakgrund, full bild).
     * v10.44–v10.48 hade baken först: baken ritades ovanpå fronten
     * och täckte den helt – exporten "lyckades" men ingen front
     * syntes i filmen (Olegs v10.48-test). v10.43 hade fronten först
     * men utan skalning/ankare, så fronten täckte hela bilden.
     * getOutputSize: inputSizes är ordnade efter inputId, alltså
     * [front, bak]; utdatastorleken ska vara BAKENS mått (index 1),
     * inte primärens. Primären styr dessutom tidsstämplarna, så
     * frontsekvensen fylls ut med gap till bakens längd och görs
     * osynlig (alpha 0) efter frontens slut.
     */
    const val FRONT_SEQUENCE_INDEX = 0
    const val BACK_SEQUENCE_INDEX = 1

    /** Visningsmått efter rotationsmetadata (90/270 byter bredd/höjd). */
    fun displaySize(width: Int, height: Int, rotationDeg: Int): Pair<Int, Int> =
        if (((rotationDeg % 360) + 360) % 360 % 180 == 90) height to width else width to height

    /**
     * Kompositörgeometri ur kodade mått + rotation (t.ex. bak
     * 1920×1080 rot 90 = stående 1080×1920). Media3:s dekoder
     * roterar bildrutorna (applyDecoderRotation), så kompositörens
     * inputSizes är redan visningsmått; den här varianten finns för
     * geometriberäkning/test utifrån filmetadata.
     */
    fun compositorGeometryFromEncoded(
        backWidth: Int, backHeight: Int, backRotationDeg: Int,
        frontWidth: Int, frontHeight: Int, frontRotationDeg: Int,
    ): CompositorGeometry? {
        val (bw, bh) = displaySize(backWidth, backHeight, backRotationDeg)
        val (fw, fh) = displaySize(frontWidth, frontHeight, frontRotationDeg)
        return compositorGeometry(bw, bh, fw, fh)
    }

    /** Gap efter fronten så primärsekvensen når bakens längd (ms). */
    fun frontGapAfterMs(backDurationMs: Long, frontClippedDurationMs: Long): Long =
        if (backDurationMs > 0L && frontClippedDurationMs in 1 until backDurationMs)
            backDurationMs - frontClippedDurationMs else 0L

    /** PiP-rutans bredd som andel av bakfilmens bredd i exporten. */
    const val EXPORT_WIDTH_FRACTION = 0.30

    /**
     * Färdig geometri för Media3:s VideoCompositorSettings:
     * utdatastorleken är alltid bakfilmens, fronten skalas till
     * [rect] (~30 % bredd, aspekt bevarad) uppe till höger.
     * [frontScaleX]/[frontScaleY] är rutans storlek som andel av
     * FRONTfilmens mått (StaticOverlaySettings.setScale – Media3
     * multiplicerar dessutom med front/bak-aspektkvoten i
     * OverlayMatrixProvider, så skalan måste räknas mot fronten,
     * inte mot utdata­ramen) och
     * [frontAnchorX]/[frontAnchorY] rutans mitt i NDC (-1..1, y uppåt)
     * för setBackgroundFrameAnchor med overlayFrameAnchor (0, 0).
     */
    data class CompositorGeometry(
        val outputWidth: Int,
        val outputHeight: Int,
        val rect: PipRect,
        val frontScaleX: Float,
        val frontScaleY: Float,
        val frontAnchorX: Float,
        val frontAnchorY: Float,
    )

    /**
     * Beräknar kompositörgeometrin ur bak- och frontfilmens mått.
     * Ogiltiga bakmått ger null (ingen PiP – exportera bakfilmen
     * ensam). Ogiltiga frontmått ger 16:9-antagande via [layout].
     */
    fun compositorGeometry(
        backWidth: Int,
        backHeight: Int,
        frontWidth: Int,
        frontHeight: Int,
    ): CompositorGeometry? {
        if (backWidth <= 0 || backHeight <= 0) return null
        val frontAspect = if (frontWidth > 0 && frontHeight > 0) {
            frontWidth.toDouble() / frontHeight
        } else {
            null
        }
        val rect = layout(
            backWidth, backHeight,
            corner = PipCorner.TOP_RIGHT,
            frontAspectRatio = frontAspect,
            widthFraction = EXPORT_WIDTH_FRACTION,
        ) ?: return null
        // Okända frontmått: layout antog 16:9, så använd en
        // antagen frontstorlek med samma aspekt som rutan.
        val effectiveFrontWidth = if (frontWidth > 0) frontWidth else rect.width * 10 / 3
        val effectiveFrontHeight = if (frontHeight > 0) frontHeight else rect.height * 10 / 3
        return CompositorGeometry(
            outputWidth = backWidth,
            outputHeight = backHeight,
            rect = rect,
            frontScaleX = rect.width.toFloat() / effectiveFrontWidth,
            frontScaleY = rect.height.toFloat() / effectiveFrontHeight,
            frontAnchorX = rect.centerAnchorX(backWidth),
            frontAnchorY = rect.centerAnchorY(backHeight),
        )
    }

    /**
     * Ett segments tidsfönster. [id] är anroparens nyckel, lämpligen
     * filmens URI-sträng. [startMs] är väggklocka (samma klocka för
     * bak och front, t.ex. System.currentTimeMillis vid segmentstart)
     * och [durationMs] filmens längd. Okänd längd (≤ 0) kan aldrig
     * paras – den måste hämtas (MediaStore DURATION eller
     * MediaMetadataRetriever) innan parning.
     */
    data class SegmentTiming(
        val id: String,
        val startMs: Long,
        val durationMs: Long,
    ) {
        val endMs: Long get() = startMs + durationMs
        val hasKnownDuration: Boolean get() = durationMs > 0L
    }

    /** En vald parning: frontfilmen, överlappet och förskjutningen. */
    data class PipPairing(
        val front: SegmentTiming,
        val overlapMs: Long,
        /** Frontens start minus bakens start; se [clampedFrontOffsetMs]. */
        val offsetMs: Long,
        /** Överlapp som andel av den kortare filmen (0–1). */
        val overlapFractionOfShorter: Double,
    )

    /**
     * Minsta överlapp för att två filmer ska räknas som samma segment,
     * utöver andelskravet i [belongsTo]. Hindrar att en frontfilm som
     * bara råkar nudda bakfilmens slut (nästa segment) paras.
     */
    const val MIN_OVERLAP_MS = 1_000L

    /**
     * Minsta överlapp som andel av den kortare filmen. Andel av den
     * kortare (inte av bakfilmen) så att en avbruten/kort frontfilm
     * som ligger helt inom bakfilmen ändå paras, medan nästa segments
     * frontfilm – som bara överlappar bakens sista sekunder – inte gör det.
     */
    const val MIN_OVERLAP_FRACTION_OF_SHORTER = 0.5

    /** Överlapp i millisekunder mellan två tidsfönster; 0 om de inte möts. */
    fun overlapMs(
        firstStartMs: Long,
        firstDurationMs: Long,
        secondStartMs: Long,
        secondDurationMs: Long,
    ): Long {
        if (firstDurationMs <= 0L || secondDurationMs <= 0L) return 0L
        val start = max(firstStartMs, secondStartMs)
        val end = min(firstStartMs + firstDurationMs, secondStartMs + secondDurationMs)
        return max(0L, end - start)
    }

    fun overlapMs(first: SegmentTiming, second: SegmentTiming): Long =
        overlapMs(first.startMs, first.durationMs, second.startMs, second.durationMs)

    /**
     * Hör [front] till [back]? Kräver kända längder, överlapp på
     * minst [MIN_OVERLAP_MS] och minst
     * [MIN_OVERLAP_FRACTION_OF_SHORTER] av den kortare filmen.
     * Samma id (samma film) hör aldrig till sig själv.
     */
    fun belongsTo(back: SegmentTiming, front: SegmentTiming): Boolean {
        if (back.id == front.id) return false
        if (!back.hasKnownDuration || !front.hasKnownDuration) return false
        val overlap = overlapMs(back, front)
        if (overlap < MIN_OVERLAP_MS) return false
        val shorter = min(back.durationMs, front.durationMs)
        return overlap.toDouble() / shorter >= MIN_OVERLAP_FRACTION_OF_SHORTER
    }

    /**
     * Väljer den frontfilm bland [candidates] som hör till [back], eller
     * null om ingen gör det. Störst överlapp vinner; vid lika överlapp
     * den med minst tidsförskjutning, sedan tidigast start, sedan id –
     * deterministiskt oavsett kandidatlistans ordning.
     */
    fun bestFrontFor(back: SegmentTiming, candidates: List<SegmentTiming>): PipPairing? {
        return candidates
            .filter { belongsTo(back, it) }
            .map { front ->
                val overlap = overlapMs(back, front)
                PipPairing(
                    front = front,
                    overlapMs = overlap,
                    offsetMs = clampedFrontOffsetMs(back, front),
                    overlapFractionOfShorter =
                        overlap.toDouble() / min(back.durationMs, front.durationMs),
                )
            }
            .sortedWith(
                compareByDescending<PipPairing> { it.overlapMs }
                    .thenBy { abs(it.offsetMs) }
                    .thenBy { it.front.startMs }
                    .thenBy { it.front.id }
            )
            .firstOrNull()
    }

    /** Bekvämlighetsvariant när baksegmentet ännu inte är en [SegmentTiming]. */
    fun bestFrontFor(
        backStartMs: Long,
        backDurationMs: Long,
        candidates: List<SegmentTiming>,
    ): PipPairing? = bestFrontFor(SegmentTiming("", backStartMs, backDurationMs), candidates)

    /**
     * Frontfilmens förskjutning relativt bakfilmen i millisekunder:
     * positiv = fronten startade efter baken (PiP-rutan ska dyka upp
     * [offset] ms in i filmen), negativ = fronten startade före baken
     * (vanliga fallet i appen – fronten startas först, så dess första
     * |offset| ms ska klippas bort).
     *
     * Klampad så att minst 1 ms överlapp återstår inom båda filmerna:
     * offset ∈ [-(frontlängd-1), baklängd-1]. Okänd längd ger 0
     * (ingen förskjutning hellre än en gissad).
     */
    fun clampedFrontOffsetMs(back: SegmentTiming, front: SegmentTiming): Long {
        if (!back.hasKnownDuration || !front.hasKnownDuration) return 0L
        return (front.startMs - back.startMs)
            .coerceIn(-(front.durationMs - 1L), back.durationMs - 1L)
    }

    /**
     * Hur frontfilmen ska läggas på kompositionens tidslinje så att den
     * är synkron med bakfilmen:
     * - [frontGapMs] > 0: vänta så länge innan fronten visas
     *   (EditedMediaItemSequence.Builder.addGap).
     * - [frontClipStartMs] > 0: klipp bort så mycket av frontens början
     *   (MediaItem.ClippingConfiguration.setStartPositionMs).
     * Exakt en av dem är > 0, eller båda 0 vid samtidig start.
     * [visibleDurationMs] är hur länge PiP-rutan faktiskt syns
     * (= överlappet); efter det ska frontsekvensen ta slut, inte
     * förlänga utdatavideon.
     */
    data class PipTimingPlan(
        val offsetMs: Long,
        val frontGapMs: Long,
        val frontClipStartMs: Long,
        val visibleDurationMs: Long,
    )

    fun timingPlan(back: SegmentTiming, front: SegmentTiming): PipTimingPlan {
        val offset = clampedFrontOffsetMs(back, front)
        return PipTimingPlan(
            offsetMs = offset,
            frontGapMs = max(0L, offset),
            frontClipStartMs = max(0L, -offset),
            visibleDurationMs = overlapMs(back, front),
        )
    }

    // ---------- Exportkedja (v10.45-pipfix2) ----------

    /** PiP är på som standard – nyinstallation/profil Standard. */
    const val DEFAULT_ENABLED = true

    /** Så länge bakexporten väntar på frontfilen innan den kör utan PiP. */
    const val FRONT_WAIT_MS = 15_000L

    /**
     * Ska bakfilmens export vänta på frontfilen? Gäller alla
     * startorsaker (manuell, buffertlås, autostart, parkering) –
     * beslutet beror bara på att segmentet spelades in med dubbel
     * kamera ([dualExpected] fångat vid segmentstart, inte aktuell
     * kamerabindning vid avslut) och att frontfilen ännu saknas.
     */
    fun shouldWaitForFront(
        isMain: Boolean,
        pipEnabled: Boolean,
        dualExpected: Boolean,
        frontUriPresent: Boolean,
    ): Boolean = isMain && pipEnabled && dualExpected && !frontUriPresent

    /** Front-URI att skicka till exportören, eller null. */
    fun pipUriOrNull(pipEnabled: Boolean, frontUri: String?): String? =
        if (pipEnabled) frontUri?.takeIf { it.isNotBlank() } else null

    /**
     * Kort, rapporterbar orsak till att PiP-exporten föll tillbaka
     * till export utan PiP. Fallbacken får aldrig vara tyst (v10.45):
     * orsaken visas i appen så den kan rapporteras från telefonen.
     */
    fun failureReason(
        errorCode: Int?,
        message: String?,
        causeClass: String?,
        causeMessage: String? = null,
    ): String {
        val parts = mutableListOf<String>()
        if (errorCode != null) parts += "kod $errorCode"
        val clean = message?.replace(Regex("\\s+"), " ")?.trim()?.take(120)
        if (!clean.isNullOrBlank()) parts += clean
        // Underliggande orsak (v10.48): Media3:s ExportException bär
        // ofta bara "Asset loader error" som meddelande medan den
        // verkliga orsaken (t.ex. IllegalStateException med text)
        // ligger i cause-kedjan. Utan den säger felbilden ingenting.
        val causeClean = causeMessage?.replace(Regex("\\s+"), " ")?.trim()?.take(200)
        val causeName = causeClass?.substringAfterLast('.')?.takeIf { it.isNotBlank() }
        when {
            !causeClean.isNullOrBlank() && causeName != null ->
                parts += "orsak: $causeName: $causeClean"
            !causeClean.isNullOrBlank() -> parts += "orsak: $causeClean"
            clean.isNullOrBlank() && causeName != null -> parts += causeName
        }
        return parts.joinToString(": ").ifBlank { "okänt fel" }
    }

    /**
     * Frontfilmens klippslut i kompositionen (v10.48): fronten får
     * aldrig vara längre än bakfilmen (Olegs test: bak 27 s, front
     * 28 s). Sekundärsekvensen ska ta slut senast med primären, så
     * fronten klipps till bakens längd via
     * MediaItem.ClippingConfiguration. Okänd längd ger null
     * (ingen klippning hellre än en gissad).
     */
    fun frontClipEndMs(backDurationMs: Long, frontDurationMs: Long): Long? {
        if (backDurationMs <= 0L || frontDurationMs <= 0L) return null
        return min(backDurationMs, frontDurationMs)
    }

    /**
     * En film-designen (v10.45, Olegs krav): vid dubbelinspelning
     * med PiP på ska fronten INTE exporteras som egen EDITED-film –
     * den ingår i bakfilmens PiP-export. Gäller bara när bakfilmen
     * faktiskt kommer att exporteras ([mainWillExport]); annars
     * behåller fronten sin egen export som förut.
     */
    fun shouldSuppressFrontExport(
        pipEnabled: Boolean,
        dualExpected: Boolean,
        mainWillExport: Boolean,
    ): Boolean = pipEnabled && dualExpected && mainWillExport

    /**
     * Får originalen (bak + front) raderas så bara den kombinerade
     * PiP-filmen finns kvar? Bara när PiP-exporten är verifierat
     * klar och läsbar. Misslyckad PiP (fallback utan PiP eller helt
     * fel) behåller alltid originalen.
     */
    fun shouldDeleteOriginalsAfterPip(
        pipIncluded: Boolean,
        exportReadableNonEmpty: Boolean,
    ): Boolean = pipIncluded && exportReadableNonEmpty

    // ---------- Beständig status, märkning, strategier (v10.47) ----------

    /**
     * PiP-märkning per film i segmentindexet. [UNKNOWN] för filmer
     * från före v10.47 och enkelkamera; [INCLUDED] när fronten
     * verkligen ingår i EDITED-filmen; [MISSING] när dubbelinspelning
     * förväntades men fronten saknas i exporten – ärligt i listan,
     * aldrig tyst (Olegs v10.46-test: EDITED utan front, SELFIE kvar,
     * statusmeddelandet missades).
     */
    enum class PipMark(val storage: String) {
        UNKNOWN(""), INCLUDED("pip"), MISSING("nopip");

        companion object {
            fun fromStorage(value: String?): PipMark =
                entries.firstOrNull { it.storage == value } ?: UNKNOWN
        }
    }

    /** Slår ihop märkningar vid dubbel registrering: känd vinner. */
    fun mergeMark(a: PipMark, b: PipMark): PipMark = when {
        a == PipMark.INCLUDED || b == PipMark.INCLUDED -> PipMark.INCLUDED
        a == PipMark.MISSING || b == PipMark.MISSING -> PipMark.MISSING
        else -> PipMark.UNKNOWN
    }

    /** Märkning för en exportkopia utifrån förväntan och utfall. */
    fun markFor(pipExpected: Boolean, pipIncluded: Boolean): PipMark = when {
        pipIncluded -> PipMark.INCLUDED
        pipExpected -> PipMark.MISSING
        else -> PipMark.UNKNOWN
    }

    /**
     * Exportstrategier vid PiP, i försöksordning. Alla PiP-försök
     * tvingar H.264 (v10.47): H.265 var standardvalet och PiP-
     * komposition + H.265-kodare är en misstänkt felkälla på S23+.
     * - [FULL]: PiP + HUD på kompositionsnivå + stabilisering som inställt.
     * - [SIMPLE]: PiP + HUD, ingen stabilisering, HDR tonmappas till
     *   SDR via OpenGL (Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL
     *   i Media3 1.6.1) – tar bort stabiliserings-/HDR-variablerna.
     * - [TWO_PASS]: först enkel PiP-komposition utan HUD-overlay,
     *   sedan HUD i ett andra pass på den kombinerade filmen.
     * - [NO_PIP]: sista utväg utan front (originalen behålls).
     */
    enum class PipStrategy { FULL, SIMPLE, TWO_PASS, NO_PIP }

    /** Nästa strategi efter ett misslyckande, eller null om slut. */
    fun nextStrategy(current: PipStrategy, pipAttempted: Boolean, includeHud: Boolean): PipStrategy? {
        if (!pipAttempted) return null
        return when (current) {
            PipStrategy.FULL -> PipStrategy.SIMPLE
            // Utan HUD är tvåpass samma sak som SIMPLE – hoppa över.
            PipStrategy.SIMPLE -> if (includeHud) PipStrategy.TWO_PASS else PipStrategy.NO_PIP
            PipStrategy.TWO_PASS -> PipStrategy.NO_PIP
            PipStrategy.NO_PIP -> null
        }
    }

    /** Vad en strategi gör, så exportören och testerna delar sanningen. */
    data class StrategyPlan(
        val usePip: Boolean,
        val hudInComposition: Boolean,
        val hudSecondPass: Boolean,
        val stabilization: Boolean,
        val forceH264: Boolean,
        val toneMapHdrToSdr: Boolean,
    )

    fun strategyPlan(strategy: PipStrategy, includeHud: Boolean): StrategyPlan = when (strategy) {
        PipStrategy.FULL -> StrategyPlan(
            usePip = true, hudInComposition = includeHud, hudSecondPass = false,
            stabilization = true, forceH264 = true, toneMapHdrToSdr = false)
        PipStrategy.SIMPLE -> StrategyPlan(
            usePip = true, hudInComposition = includeHud, hudSecondPass = false,
            stabilization = false, forceH264 = true, toneMapHdrToSdr = true)
        PipStrategy.TWO_PASS -> StrategyPlan(
            usePip = true, hudInComposition = false, hudSecondPass = includeHud,
            stabilization = false, forceH264 = true, toneMapHdrToSdr = true)
        PipStrategy.NO_PIP -> StrategyPlan(
            usePip = false, hudInComposition = false, hudSecondPass = false,
            stabilization = true, forceH264 = false, toneMapHdrToSdr = false)
    }

    /** Inmatningsfilm faktiska mått/rotation, för statusraden. */
    data class InputInfo(
        val width: Int = 0,
        val height: Int = 0,
        val rotationDeg: Int = 0,
        val durationMs: Long = 0L,
        val mime: String = "",
    ) {
        /** T.ex. "1920×1080 rot 90° · 22 s · video/hevc"; "okänd" om tom. */
        fun describe(): String {
            if (width <= 0 || height <= 0) return "okänd"
            val parts = mutableListOf("${width}×${height} rot ${rotationDeg}°")
            if (durationMs > 0L) parts += "${(durationMs + 500L) / 1000L} s"
            if (mime.isNotBlank()) parts += mime
            return parts.joinToString(" · ")
        }

        internal fun encode(): String =
            listOf(width, height, rotationDeg, durationMs, clean(mime).replace(',', ';')).joinToString(",")

        companion object {
            internal fun decode(raw: String): InputInfo? {
                val p = raw.split(",")
                if (p.size != 5) return null
                return InputInfo(
                    width = p[0].toIntOrNull() ?: return null,
                    height = p[1].toIntOrNull() ?: return null,
                    rotationDeg = p[2].toIntOrNull() ?: return null,
                    durationMs = p[3].toLongOrNull() ?: return null,
                    mime = p[4],
                )
            }
        }
    }

    enum class PipOutcome { SUCCESS, FAILED, NOT_ATTEMPTED }

    /**
     * Senaste PiP-exportstatus, sparad beständigt i prefs och visad
     * överst i filmlistan (v10.47) så den kan läsas i efterhand och
     * skickas som skärmbild – en toast räcker inte.
     */
    data class ExportStatus(
        val outcome: PipOutcome,
        /** Exakt orsak inklusive felkod, t.ex. "kod 7001: …". */
        val reason: String = "",
        val errorCode: Int? = null,
        val timeMs: Long = 0L,
        val strategy: PipStrategy? = null,
        val back: InputInfo? = null,
        val front: InputInfo? = null,
    ) {
        val isFailure: Boolean get() = outcome != PipOutcome.SUCCESS

        /** Serialisering för SharedPreferences (pipe-separerad, rensad). */
        fun encode(): String = listOf(
            outcome.name,
            clean(reason),
            errorCode?.toString() ?: "",
            timeMs.toString(),
            strategy?.name ?: "",
            back?.encode() ?: "",
            front?.encode() ?: "",
        ).joinToString("|")

        companion object {
            fun decode(raw: String?): ExportStatus? {
                if (raw.isNullOrBlank()) return null
                val p = raw.split("|")
                if (p.size != 7) return null
                val outcome = PipOutcome.entries.firstOrNull { it.name == p[0] } ?: return null
                return ExportStatus(
                    outcome = outcome,
                    reason = p[1],
                    errorCode = p[2].toIntOrNull(),
                    timeMs = p[3].toLongOrNull() ?: 0L,
                    strategy = PipStrategy.entries.firstOrNull { it.name == p[4] },
                    back = p[5].takeIf { it.isNotEmpty() }?.let { InputInfo.decode(it) },
                    front = p[6].takeIf { it.isNotEmpty() }?.let { InputInfo.decode(it) },
                )
            }
        }
    }

    private fun clean(value: String): String =
        value.replace('|', '/')
            .replace(Regex("\\s+"), " ").trim().take(300)

    /** Ska felpopupen visas nu eller köas till onResume (v10.47)? */
    enum class PopupDecision { SHOW_NOW, QUEUE }

    fun popupDecision(activityResumed: Boolean, popupAlreadyShowing: Boolean): PopupDecision =
        if (activityResumed && !popupAlreadyShowing) PopupDecision.SHOW_NOW
        else PopupDecision.QUEUE
}

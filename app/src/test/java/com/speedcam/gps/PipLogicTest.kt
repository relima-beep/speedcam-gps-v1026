package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bild-i-bild v10.43/v10.44: layout, kompositörgeometri, parning, tid. */
class PipLogicTest {

    private fun timing(id: String, startMs: Long, durationMs: Long) =
        PipLogic.SegmentTiming(id, startMs, durationMs)

    // ---------- Layout ----------

    @Test
    fun `liggande 1080p - ruta nere hoger, 28 procent bredd, 16-9`() {
        val rect = PipLogic.layout(1920, 1080)!!
        assertEquals(538, rect.width)
        assertEquals(302, rect.height)
        assertEquals(27, rect.marginPx)
        assertEquals(1355, rect.left)
        assertEquals(751, rect.top)
        assertEquals(32, rect.cornerRadiusPx)
        // Marginal mot höger- och nederkant, jämna mått för kodaren.
        assertEquals(1920 - 27, rect.right)
        assertEquals(1080 - 27, rect.bottom)
        assertEquals(0, rect.width % 2)
        assertEquals(0, rect.height % 2)
    }

    @Test
    fun `uppe hoger - samma storlek, marginal mot ovankanten`() {
        val rect = PipLogic.layout(1920, 1080, corner = PipLogic.PipCorner.TOP_RIGHT)!!
        assertEquals(538, rect.width)
        assertEquals(302, rect.height)
        assertEquals(27, rect.top)
        assertEquals(1920 - 27, rect.right)
    }

    @Test
    fun `staende video - storre breddandel sa rutan syns`() {
        val rect = PipLogic.layout(1080, 1920)!!
        assertEquals(454, rect.width)
        assertEquals(254, rect.height)
        assertEquals(599, rect.left)
        assertEquals(1639, rect.top)
        assertTrue(rect.widthFractionOf(1080) > 0.40f)
    }

    @Test
    fun `kvadratisk video - mellanandel`() {
        val rect = PipLogic.layout(1080, 1080)!!
        assertEquals(366, rect.width)
        assertEquals(206, rect.height)
        assertEquals(1080 - 27, rect.right)
        assertEquals(1080 - 27, rect.bottom)
    }

    @Test
    fun `staende frontvideo - hojdtaket styr, aspekten bevaras`() {
        // Front 9:16 i liggande bakvideo: 28 % bredd skulle ge 956 px
        // höjd, taket är 45 % av 1080 = 486.
        val rect = PipLogic.layout(1920, 1080, frontAspectRatio = 9.0 / 16.0)!!
        assertEquals(486, rect.height)
        assertEquals(272, rect.width)
        assertEquals(1080 - 27, rect.bottom)
        assertEquals(1920 - 27, rect.right)
    }

    @Test
    fun `explicit breddandel anvands och klampas`() {
        val small = PipLogic.layout(1920, 1080, widthFraction = 0.20)!!
        assertEquals(384, small.width)
        assertEquals(216, small.height)
        // Orimligt stor andel klampas och höjdtaket håller ändå.
        val huge = PipLogic.layout(1920, 1080, widthFraction = 5.0)!!
        assertTrue(huge.height <= 486)
        assertTrue(huge.right <= 1920 - huge.marginPx)
        assertTrue(huge.left >= huge.marginPx)
    }

    @Test
    fun `ogiltig frontaspekt faller tillbaka till 16-9`() {
        val expected = PipLogic.layout(1920, 1080)
        assertEquals(expected, PipLogic.layout(1920, 1080, frontAspectRatio = 0.0))
        assertEquals(expected, PipLogic.layout(1920, 1080, frontAspectRatio = -2.0))
        assertEquals(expected, PipLogic.layout(1920, 1080, frontAspectRatio = Double.NaN))
    }

    @Test
    fun `liten video far proportionell ruta, ogiltiga matt ger null`() {
        val rect = PipLogic.layout(320, 180)!!
        assertEquals(90, rect.width)
        assertEquals(50, rect.height)
        assertEquals(320 - rect.marginPx, rect.right)
        assertEquals(180 - rect.marginPx, rect.bottom)
        assertNull(PipLogic.layout(0, 1080))
        assertNull(PipLogic.layout(1920, 0))
        assertNull(PipLogic.layout(-1920, 1080))
        assertNull(PipLogic.layout(4, 4))
    }

    @Test
    fun `ankare for Media3 - nere hoger ger positiv x och negativ y`() {
        val rect = PipLogic.layout(1920, 1080)!!
        assertTrue(rect.centerAnchorX(1920) in 0.6f..0.8f)
        assertTrue(rect.centerAnchorY(1080) in -0.8f..-0.6f)
        val top = PipLogic.layout(1920, 1080, corner = PipLogic.PipCorner.TOP_RIGHT)!!
        assertTrue(top.centerAnchorY(1080) > 0.6f)
        assertEquals(0f, rect.centerAnchorX(0), 0f)
    }

    @Test
    fun `hornradien over stiger aldrig halva korta sidan`() {
        val rect = PipLogic.layout(1920, 1080, frontAspectRatio = 2.5, widthFraction = 0.9)!!
        assertTrue(rect.cornerRadiusPx <= minOf(rect.width, rect.height) / 2)
        assertTrue(rect.cornerRadiusPx > 0)
    }

    // ---------- Kompositörgeometri (v10.44-pipfix) ----------

    @Test
    fun `sekvensordning - fronten overlay sekvens 0, baken bakgrund 1`() {
        // Media3 1.6.1: första sekvensen är primär och ritas ÖVERST.
        // v10.44-v10.48 hade baken först och den täckte fronten helt
        // (exporten lyckades, ingen front syntes). Fronten ska vara
        // overlay sekvens 0, baken bakgrund sekvens 1.
        assertEquals(0, PipLogic.FRONT_SEQUENCE_INDEX)
        assertEquals(1, PipLogic.BACK_SEQUENCE_INDEX)
    }

    @Test
    fun `olegs fall - bak 1920x1080 rot90 front rot270 ger staende utdata med front uppe hoger`() {
        val g = PipLogic.compositorGeometryFromEncoded(
            1920, 1080, 90, 1920, 1080, 270)!!
        // Utdata = bakens visningsmått stående.
        assertEquals(1080, g.outputWidth)
        assertEquals(1920, g.outputHeight)
        // Frontens hörn innanför bilden, uppe till höger, ~30 % bredd.
        assertEquals(324, g.rect.width)
        assertEquals(576, g.rect.height)
        assertEquals(g.rect.marginPx, g.rect.top)
        assertEquals(1080 - g.rect.marginPx, g.rect.right)
        assertTrue(g.rect.left > 1080 / 2)
        assertTrue(g.rect.bottom < 1920 / 2)
        assertEquals(0.30f, g.frontScaleX, 0.001f)
        assertEquals(0.30f, g.frontScaleY, 0.001f)
    }

    @Test
    fun `rotation 0 90 180 270 for bak och front`() {
        for (backRot in listOf(0, 90, 180, 270)) {
            for (frontRot in listOf(0, 90, 180, 270)) {
                val g = PipLogic.compositorGeometryFromEncoded(
                    1920, 1080, backRot, 1920, 1080, frontRot)!!
                val backPortrait = backRot % 180 == 90
                assertEquals(if (backPortrait) 1080 else 1920, g.outputWidth)
                assertEquals(if (backPortrait) 1920 else 1080, g.outputHeight)
                // Rutan alltid innanför utdata, uppe till höger.
                assertTrue(g.rect.left >= 0 && g.rect.right <= g.outputWidth)
                assertTrue(g.rect.top >= 0 && g.rect.bottom <= g.outputHeight)
                assertEquals(g.outputWidth - g.rect.marginPx, g.rect.right)
                assertEquals(g.rect.marginPx, g.rect.top)
                // Frontaspekt efter rotation bevaras i rutan.
                val frontPortrait = frontRot % 180 == 90
                val aspect = g.rect.width.toDouble() / g.rect.height
                assertEquals(if (frontPortrait) 9.0 / 16 else 16.0 / 9, aspect, 0.02)
            }
        }
    }

    @Test
    fun `frontgap fyller primaren till bakens langd`() {
        assertEquals(2_000L, PipLogic.frontGapAfterMs(27_000, 25_000))
        assertEquals(0L, PipLogic.frontGapAfterMs(25_000, 25_000))
        assertEquals(0L, PipLogic.frontGapAfterMs(25_000, 27_000))
        assertEquals(0L, PipLogic.frontGapAfterMs(0, 25_000))
    }

    @Test
    fun `kompositor - utdata ar bakfilmens storlek, front 30 procent uppe hoger`() {
        val g = PipLogic.compositorGeometry(1920, 1080, 1920, 1080)!!
        assertEquals(1920, g.outputWidth)
        assertEquals(1080, g.outputHeight)
        assertEquals(576, g.rect.width)
        assertEquals(324, g.rect.height)
        assertEquals(0.30f, g.frontScaleX, 0.001f)
        assertEquals(0.30f, g.frontScaleY, 0.001f)
        // Uppe till höger med marginal, aldrig full bild.
        assertEquals(g.rect.marginPx, g.rect.top)
        assertEquals(1920 - g.rect.marginPx, g.rect.right)
        assertTrue(g.rect.width < g.outputWidth / 2)
        assertTrue(g.frontAnchorX > 0.6f)
        assertTrue(g.frontAnchorY > 0.6f)
    }

    @Test
    fun `kompositor staende bakfilm - fronten liten ruta, baken styr utdata`() {
        // Olegs fall: stående inspelning, front och bak samma mått.
        val g = PipLogic.compositorGeometry(1080, 1920, 1080, 1920)!!
        assertEquals(1080, g.outputWidth)
        assertEquals(1920, g.outputHeight)
        assertEquals(324, g.rect.width)
        assertEquals(0.30f, g.frontScaleX, 0.001f)
        assertTrue(g.rect.height <= (1920 * PipLogic.MAX_HEIGHT_FRACTION).toInt())
        assertEquals(g.rect.marginPx, g.rect.top)
        assertEquals(1080 - g.rect.marginPx, g.rect.right)
        assertTrue(g.frontAnchorX > 0.5f)
        assertTrue(g.frontAnchorY > 0.5f)
    }

    @Test
    fun `kompositor - mindre frontfilm andrar inte utdata eller rutbredd`() {
        val g = PipLogic.compositorGeometry(1920, 1080, 1280, 720)!!
        assertEquals(1920, g.outputWidth)
        assertEquals(1080, g.outputHeight)
        assertEquals(576, g.rect.width)
        assertEquals(324, g.rect.height)
        // Aspekten bevaras: rutans bredd/höjd = frontens 16:9.
        assertEquals(16.0 / 9.0, g.rect.width.toDouble() / g.rect.height, 0.02)
        // Skalan räknas mot FRONTENS mått (Media3 multiplicerar
        // med front/bak-kvoten): 576/1280, inte 576/1920.
        assertEquals(576f / 1280f, g.frontScaleX, 0.001f)
        assertEquals(324f / 720f, g.frontScaleY, 0.001f)
    }

    @Test
    fun `kompositor - ogiltiga bakmatt ger null, ogiltig front ger 16-9`() {
        assertNull(PipLogic.compositorGeometry(0, 1080, 1920, 1080))
        assertNull(PipLogic.compositorGeometry(1920, 0, 1920, 1080))
        assertNull(PipLogic.compositorGeometry(-1920, 1080, 1920, 1080))
        val g = PipLogic.compositorGeometry(1920, 1080, 0, 0)!!
        assertEquals(576, g.rect.width)
        assertEquals(324, g.rect.height)
    }

    // ---------- Parning ----------

    private val back = timing("back", startMs = 1_000_000L, durationMs = 60_000L)

    @Test
    fun `front som startade strax fore baken hor till segmentet`() {
        // Vanliga fallet i appen: fronten startas först.
        val front = timing("front", startMs = 999_700L, durationMs = 60_000L)
        assertTrue(PipLogic.belongsTo(back, front))
        assertEquals(59_700L, PipLogic.overlapMs(back, front))
    }

    @Test
    fun `nasta segments frontfilm paras inte`() {
        val next = timing("next", startMs = 1_060_000L, durationMs = 60_000L)
        assertFalse(PipLogic.belongsTo(back, next))
        assertEquals(0L, PipLogic.overlapMs(back, next))
        // Börjar 55 s in i bakfilmen: bara 5 s överlapp av 60 s.
        val late = timing("late", startMs = 1_055_000L, durationMs = 60_000L)
        assertFalse(PipLogic.belongsTo(back, late))
    }

    @Test
    fun `kort avbruten frontfilm inom bakfilmen paras anda`() {
        val front = timing("front", startMs = 1_002_000L, durationMs = 5_000L)
        assertTrue(PipLogic.belongsTo(back, front))
    }

    @Test
    fun `for litet overlapp, okand langd och samma film paras aldrig`() {
        val tiny = timing("tiny", startMs = 1_010_000L, durationMs = 800L)
        assertFalse(PipLogic.belongsTo(back, tiny))
        val unknown = timing("unknown", startMs = 1_000_000L, durationMs = 0L)
        assertFalse(PipLogic.belongsTo(back, unknown))
        assertFalse(PipLogic.belongsTo(back, back))
        val unknownBack = timing("back2", startMs = 1_000_000L, durationMs = 0L)
        assertFalse(PipLogic.belongsTo(unknownBack, timing("f", 1_000_000L, 60_000L)))
    }

    @Test
    fun `basta front valjs pa storst overlapp`() {
        val correct = timing("correct", startMs = 999_700L, durationMs = 60_000L)
        val partial = timing("partial", startMs = 1_020_000L, durationMs = 60_000L)
        val next = timing("next", startMs = 1_060_000L, durationMs = 60_000L)
        val pairing = PipLogic.bestFrontFor(back, listOf(next, partial, correct))!!
        assertEquals("correct", pairing.front.id)
        assertEquals(59_700L, pairing.overlapMs)
        assertEquals(-300L, pairing.offsetMs)
        assertTrue(pairing.overlapFractionOfShorter > 0.99)
    }

    @Test
    fun `lika overlapp - minst forskjutning vinner oavsett ordning`() {
        val early = timing("early", startMs = 990_000L, durationMs = 70_000L)
        val exact = timing("exact", startMs = 1_000_000L, durationMs = 60_000L)
        assertEquals("exact", PipLogic.bestFrontFor(back, listOf(early, exact))!!.front.id)
        assertEquals("exact", PipLogic.bestFrontFor(back, listOf(exact, early))!!.front.id)
    }

    @Test
    fun `ingen kandidat hor till - null`() {
        assertNull(PipLogic.bestFrontFor(back, emptyList()))
        assertNull(
            PipLogic.bestFrontFor(
                back,
                listOf(timing("next", 1_060_000L, 60_000L), timing("prev", 940_000L, 60_000L)),
            )
        )
        // Bekvämlighetsvarianten med lösa start/längd.
        val pairing = PipLogic.bestFrontFor(
            1_000_000L, 60_000L, listOf(timing("f", 999_700L, 60_000L)))!!
        assertEquals("f", pairing.front.id)
    }

    @Test
    fun `overlapp - nuddar varandra ger noll`() {
        assertEquals(0L, PipLogic.overlapMs(0L, 10_000L, 10_000L, 10_000L))
        assertEquals(0L, PipLogic.overlapMs(0L, 0L, 0L, 10_000L))
        assertEquals(10_000L, PipLogic.overlapMs(0L, 20_000L, 5_000L, 10_000L))
    }

    // ---------- Tidsförskjutning ----------

    @Test
    fun `offset - front fore baken ar negativ, efter ar positiv`() {
        assertEquals(
            -300L,
            PipLogic.clampedFrontOffsetMs(back, timing("f", 999_700L, 60_000L)),
        )
        assertEquals(
            2_000L,
            PipLogic.clampedFrontOffsetMs(back, timing("f", 1_002_000L, 60_000L)),
        )
        assertEquals(
            0L,
            PipLogic.clampedFrontOffsetMs(back, timing("f", 1_000_000L, 60_000L)),
        )
    }

    @Test
    fun `offset klampas sa minst en millisekund overlapp aterstar`() {
        assertEquals(
            59_999L,
            PipLogic.clampedFrontOffsetMs(back, timing("f", 1_120_000L, 60_000L)),
        )
        assertEquals(
            -59_999L,
            PipLogic.clampedFrontOffsetMs(back, timing("f", 880_000L, 60_000L)),
        )
        // Okänd längd: ingen gissad förskjutning.
        assertEquals(
            0L,
            PipLogic.clampedFrontOffsetMs(back, timing("f", 1_120_000L, 0L)),
        )
    }

    @Test
    fun `tidsplan - front fore baken klipps, front efter far gap`() {
        val early = PipLogic.timingPlan(back, timing("f", 999_700L, 60_000L))
        assertEquals(-300L, early.offsetMs)
        assertEquals(0L, early.frontGapMs)
        assertEquals(300L, early.frontClipStartMs)
        assertEquals(59_700L, early.visibleDurationMs)

        val late = PipLogic.timingPlan(back, timing("f", 1_002_000L, 60_000L))
        assertEquals(2_000L, late.offsetMs)
        assertEquals(2_000L, late.frontGapMs)
        assertEquals(0L, late.frontClipStartMs)
        assertEquals(58_000L, late.visibleDurationMs)

        val exact = PipLogic.timingPlan(back, timing("f", 1_000_000L, 60_000L))
        assertEquals(0L, exact.frontGapMs)
        assertEquals(0L, exact.frontClipStartMs)
        assertEquals(60_000L, exact.visibleDurationMs)
    }

    // ---------- Exportkedja + en film (v10.45-pipfix2) ----------

    @Test
    fun `pip pa som standard - nyinstallation och profil Standard`() {
        assertTrue(PipLogic.DEFAULT_ENABLED)
    }

    @Test
    fun `manuell dubbel - bakexporten vantar pa frontfilen`() {
        // Olegs fall: manuell dubbelinspelning, fronten ej avslutad.
        assertTrue(PipLogic.shouldWaitForFront(
            isMain = true, pipEnabled = true,
            dualExpected = true, frontUriPresent = false))
        // Fronten redan klar: ingen väntan, pipUri sätts direkt.
        assertFalse(PipLogic.shouldWaitForFront(true, true, true, true))
        // Enkelkamera / PiP av / frontfilen själv: aldrig väntan.
        assertFalse(PipLogic.shouldWaitForFront(true, true, false, false))
        assertFalse(PipLogic.shouldWaitForFront(true, false, true, false))
        assertFalse(PipLogic.shouldWaitForFront(false, true, true, false))
    }

    @Test
    fun `pipUri satt bara nar pip pa och frontfil finns`() {
        assertEquals("content://front", PipLogic.pipUriOrNull(true, "content://front"))
        assertNull(PipLogic.pipUriOrNull(false, "content://front"))
        assertNull(PipLogic.pipUriOrNull(true, null))
        assertNull(PipLogic.pipUriOrNull(true, "  "))
    }

    @Test
    fun `en film - fronten exporteras inte separat vid pip`() {
        assertTrue(PipLogic.shouldSuppressFrontExport(
            pipEnabled = true, dualExpected = true, mainWillExport = true))
        // Bakfilmen exporteras inte (HUD+stabilisering av): fronten
        // behåller sin egen export, annars försvinner den helt.
        assertFalse(PipLogic.shouldSuppressFrontExport(true, true, false))
        assertFalse(PipLogic.shouldSuppressFrontExport(false, true, true))
        assertFalse(PipLogic.shouldSuppressFrontExport(true, false, true))
    }

    @Test
    fun `original raderas bara efter verifierad pip-export`() {
        assertTrue(PipLogic.shouldDeleteOriginalsAfterPip(
            pipIncluded = true, exportReadableNonEmpty = true))
        // Fallback utan PiP eller oläsbar export: originalen kvar.
        assertFalse(PipLogic.shouldDeleteOriginalsAfterPip(false, true))
        assertFalse(PipLogic.shouldDeleteOriginalsAfterPip(true, false))
        assertFalse(PipLogic.shouldDeleteOriginalsAfterPip(false, false))
    }

    @Test
    fun `pip-fallback rapporterar orsak, aldrig tyst`() {
        assertEquals("kod 2003: Muxer error",
            PipLogic.failureReason(2003, "Muxer  error", "java.io.IOException"))
        assertEquals("IllegalStateException",
            PipLogic.failureReason(null, null, "java.lang.IllegalStateException"))
        assertEquals("okänt fel", PipLogic.failureReason(null, " ", null))
        // Långa meddelanden klipps så toasten förblir läsbar.
        assertTrue(PipLogic.failureReason(1, "x".repeat(500), null).length <= 170)
    }

    @Test
    fun `felorsak bar underliggande orsakskedja`() {
        // Olegs v10.47-popup: "kod 1001: Asset loader error" sa
        // ingenting. Cause-kedjan ska synas i orsaken.
        val reason = PipLogic.failureReason(
            1001, "Asset loader error",
            "java.lang.IllegalStateException",
            "The asset loader has no audio or video track to output.")
        assertEquals(
            "kod 1001: Asset loader error: orsak: IllegalStateException: " +
                "The asset loader has no audio or video track to output.",
            reason)
        // Utan cause-meddelande: som förut.
        assertEquals("kod 1001: Asset loader error",
            PipLogic.failureReason(1001, "Asset loader error", null, null))
    }

    @Test
    fun `fronten klipps till bakens langd`() {
        // Olegs test: bak 27 s, front 28 s.
        assertEquals(27_000L, PipLogic.frontClipEndMs(27_000L, 28_000L))
        assertEquals(20_000L, PipLogic.frontClipEndMs(27_000L, 20_000L))
        assertEquals(null, PipLogic.frontClipEndMs(0L, 28_000L))
        assertEquals(null, PipLogic.frontClipEndMs(27_000L, 0L))
    }

    // ---------- v10.47: status, märkning, strategier, popup ----------

    @Test
    fun `exportstatus overlever prefs-serialisering med orsak kod och matt`() {
        val status = PipLogic.ExportStatus(
            outcome = PipLogic.PipOutcome.FAILED,
            reason = "kod 7001: Video frame processing failed, encoder",
            errorCode = 7001,
            timeMs = 1_700_000_000_000L,
            strategy = PipLogic.PipStrategy.TWO_PASS,
            back = PipLogic.InputInfo(1920, 1080, 90, 22_000L, "video/hevc"),
            front = PipLogic.InputInfo(1280, 720, 270, 22_400L, "video/avc"),
        )
        assertEquals(status, PipLogic.ExportStatus.decode(status.encode()))
        assertTrue(status.isFailure)
    }

    @Test
    fun `trasig eller tom status ger null i stallet for krasch`() {
        assertNull(PipLogic.ExportStatus.decode(null))
        assertNull(PipLogic.ExportStatus.decode(""))
        assertNull(PipLogic.ExportStatus.decode("skrap"))
        assertNull(PipLogic.ExportStatus.decode("OKAND|x||0|||"))
    }

    @Test
    fun `inmatningsinfo beskriver matt rotation langd och mime`() {
        assertEquals(
            "1920×1080 rot 90° · 22 s · video/hevc",
            PipLogic.InputInfo(1920, 1080, 90, 22_000L, "video/hevc").describe())
        assertEquals("okänd", PipLogic.InputInfo().describe())
    }

    @Test
    fun `strategikedjan gar full enkel tvapass utan pip`() {
        assertEquals(PipLogic.PipStrategy.SIMPLE,
            PipLogic.nextStrategy(PipLogic.PipStrategy.FULL, true, true))
        assertEquals(PipLogic.PipStrategy.TWO_PASS,
            PipLogic.nextStrategy(PipLogic.PipStrategy.SIMPLE, true, true))
        assertEquals(PipLogic.PipStrategy.NO_PIP,
            PipLogic.nextStrategy(PipLogic.PipStrategy.TWO_PASS, true, true))
        assertNull(PipLogic.nextStrategy(PipLogic.PipStrategy.NO_PIP, true, true))
        // Utan HUD är tvåpass meningslöst; utan PiP inga omförsök.
        assertEquals(PipLogic.PipStrategy.NO_PIP,
            PipLogic.nextStrategy(PipLogic.PipStrategy.SIMPLE, true, false))
        assertNull(PipLogic.nextStrategy(PipLogic.PipStrategy.FULL, false, true))
    }

    @Test
    fun `strategiplaner tvingar h264 for pip och tonmappar i enkelvagen`() {
        val full = PipLogic.strategyPlan(PipLogic.PipStrategy.FULL, includeHud = true)
        assertTrue(full.usePip && full.hudInComposition && full.stabilization)
        assertTrue(full.forceH264)
        val simple = PipLogic.strategyPlan(PipLogic.PipStrategy.SIMPLE, includeHud = true)
        assertTrue(simple.usePip && simple.hudInComposition)
        assertFalse(simple.stabilization)
        assertTrue(simple.forceH264 && simple.toneMapHdrToSdr)
        val twoPass = PipLogic.strategyPlan(PipLogic.PipStrategy.TWO_PASS, includeHud = true)
        assertTrue(twoPass.usePip && !twoPass.hudInComposition && twoPass.hudSecondPass)
        val noPip = PipLogic.strategyPlan(PipLogic.PipStrategy.NO_PIP, includeHud = true)
        assertFalse(noPip.usePip)
    }

    @Test
    fun `pip-markning ar arlig och overlever sammanslagning`() {
        assertEquals(PipLogic.PipMark.INCLUDED, PipLogic.markFor(true, true))
        assertEquals(PipLogic.PipMark.MISSING, PipLogic.markFor(true, false))
        assertEquals(PipLogic.PipMark.UNKNOWN, PipLogic.markFor(false, false))
        assertEquals(PipLogic.PipMark.INCLUDED,
            PipLogic.mergeMark(PipLogic.PipMark.UNKNOWN, PipLogic.PipMark.INCLUDED))
        assertEquals(PipLogic.PipMark.MISSING,
            PipLogic.mergeMark(PipLogic.PipMark.MISSING, PipLogic.PipMark.UNKNOWN))
        assertEquals(PipLogic.PipMark.INCLUDED,
            PipLogic.PipMark.fromStorage("pip"))
        assertEquals(PipLogic.PipMark.UNKNOWN, PipLogic.PipMark.fromStorage(null))
        // Dubbla indexposter tappar aldrig märkningen.
        val merged = DuplicateLogic.dedupeRecords(listOf(
            SegmentRecord("uri", 10L, 100L, locked = false),
            SegmentRecord("uri", 10L, 100L, locked = true,
                pipMark = PipLogic.PipMark.MISSING),
        ))
        assertEquals(1, merged.size)
        assertEquals(PipLogic.PipMark.MISSING, merged[0].pipMark)
        assertTrue(merged[0].locked)
    }

    @Test
    fun `filmlistan marker pip och utan pip`() {
        val withPip = VideoLabelLogic.badge(
            "SpeedCam_EDITED_MANUELL_HUD_1.mp4", locked = false,
            pipMark = PipLogic.PipMark.INCLUDED)!!
        assertTrue(withPip.contains("✓ PiP"))
        val without = VideoLabelLogic.badge(
            "SpeedCam_EDITED_MANUELL_HUD_1.mp4", locked = false,
            pipMark = PipLogic.PipMark.MISSING)!!
        assertTrue(without.contains("⚠ UTAN PiP"))
        val unknown = VideoLabelLogic.badge(
            "SpeedCam_EDITED_MANUELL_HUD_1.mp4", locked = false)!!
        assertFalse(unknown.contains("PiP"))
    }

    @Test
    fun `felpopup visas i forgrund och koas i bakgrund`() {
        assertEquals(PipLogic.PopupDecision.SHOW_NOW,
            PipLogic.popupDecision(activityResumed = true, popupAlreadyShowing = false))
        assertEquals(PipLogic.PopupDecision.QUEUE,
            PipLogic.popupDecision(activityResumed = false, popupAlreadyShowing = false))
        assertEquals(PipLogic.PopupDecision.QUEUE,
            PipLogic.popupDecision(activityResumed = true, popupAlreadyShowing = true))
    }
}

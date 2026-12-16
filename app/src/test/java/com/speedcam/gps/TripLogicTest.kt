package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Korninghistorik v10.43: GPX-export, sammanfattning och Overpass-backoff. */
class TripLogicTest {

    private fun point(
        lat: Double = 59.3293,
        lon: Double = 18.0686,
        timeMs: Long = 1_700_000_000_000L,
        speedKmh: Double? = null,
        altitudeM: Double? = null,
    ) = GpxPoint(lat, lon, timeMs, speedKmh, altitudeM)

    // ---------- GPX ----------

    @Test
    fun `gpx har 1-1-huvud spar och punkter med ele time och hastighet i m-s`() {
        val gpx = GpxLogic.build(
            "Morgonkorning",
            listOf(point(speedKmh = 50.0, altitudeM = 25.04)),
        )
        assertTrue(gpx.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"))
        assertTrue(gpx.contains("<gpx version=\"1.1\" creator=\"SpeedCam GPS\""))
        assertTrue(gpx.contains("xmlns=\"http://www.topografix.com/GPX/1/1\""))
        assertTrue(gpx.contains("<name>Morgonkorning</name>"))
        assertTrue(gpx.contains("<trkpt lat=\"59.3293000\" lon=\"18.0686000\">"))
        assertTrue(gpx.contains("<ele>25.0</ele>"))
        assertTrue(gpx.contains("<time>2023-11-14T22:13:20.000Z</time>"))
        // 50 km/h = 13.89 m/s i Garmin-extensionen.
        assertTrue(gpx.contains("<gpxtpx:speed>13.89</gpxtpx:speed>"))
        assertTrue(gpx.trimEnd().endsWith("</gpx>"))
    }

    @Test
    fun `gpx escaper namn och tar bort ogiltiga styrtecken`() {
        val gpx = GpxLogic.build("A & B <test> \"x\" 'y'\u0001", listOf(point()))
        assertTrue(gpx.contains("<name>A &amp; B &lt;test&gt; &quot;x&quot; &apos;y&apos;</name>"))
        assertFalse(gpx.contains("<test>"))
        assertFalse(gpx.contains("\u0001"))
        assertEquals("a&amp;b", GpxLogic.escapeXml("a&b"))
    }

    @Test
    fun `gpx hoppar over ogiltiga punkter inklusive noll noll och NaN`() {
        val gpx = GpxLogic.build(
            "Test",
            listOf(
                point(lat = 0.0, lon = 0.0),
                point(lat = Double.NaN),
                point(lat = 91.0),
                point(lon = -181.0),
                point(lat = Double.POSITIVE_INFINITY),
                point(),
            ),
        )
        assertEquals(1, gpx.split("<trkpt").size - 1)
    }

    @Test
    fun `gpx sorterar punkter pa tid och utelamnar okand tid hastighet och hojd`() {
        val gpx = GpxLogic.build(
            "Test",
            listOf(
                point(timeMs = 1_700_000_060_000L),
                point(timeMs = 0L, speedKmh = Double.NaN, altitudeM = Double.NaN),
                point(timeMs = 1_700_000_000_000L, speedKmh = -5.0),
            ),
        )
        val firstTime = gpx.indexOf("2023-11-14T22:13:20.000Z")
        val secondTime = gpx.indexOf("2023-11-14T22:14:20.000Z")
        assertTrue(firstTime in 0 until secondTime)
        assertFalse(gpx.contains("<ele>"))
        assertFalse(gpx.contains("gpxtpx:speed"))
        assertFalse(gpx.contains("NaN"))
    }

    @Test
    fun `gpx med tom indata ar giltigt dokument med tomt segment`() {
        val gpx = GpxLogic.build("Tom", emptyList())
        assertTrue(gpx.contains("<trkseg>"))
        assertFalse(gpx.contains("<trkpt"))
        assertFalse(gpx.contains("<time>"))
    }

    @Test
    fun `gpx fran telemetri anvander utcMs och speedKmh utan hojd`() {
        val telemetry = listOf(
            TelemetryPoint(
                elapsedMs = 1_000L,
                utcMs = 1_700_000_000_000L,
                latitude = 59.3293,
                longitude = 18.0686,
                speedKmh = 36.0,
                accuracyMeters = 5.0,
                gForce = 1.0,
            ),
        )
        val gpx = GpxLogic.buildFromTelemetry("Telemetri", telemetry)
        assertTrue(gpx.contains("<time>2023-11-14T22:13:20.000Z</time>"))
        assertTrue(gpx.contains("<gpxtpx:speed>10.00</gpxtpx:speed>"))
        assertFalse(gpx.contains("<ele>"))
    }

    // ---------- Sammanfattning ----------

    @Test
    fun `sammanfattning raknar stracka tid max och snitt som stracka genom tid`() {
        // 0.01 grad latitud = 1111.95 m pa 60 s ger snitt 66.72 km/h.
        val summary = TripLogic.summarize(
            listOf(
                point(lat = 59.33, timeMs = 1_700_000_060_000L, speedKmh = 80.0),
                point(lat = 59.32, timeMs = 1_700_000_000_000L, speedKmh = 40.0),
            ),
        )
        assertEquals(2, summary.pointCount)
        assertEquals(1_111.95, summary.distanceMeters, 0.5)
        assertEquals(60_000L, summary.durationMs)
        assertEquals(80.0, summary.maxSpeedKmh!!, 0.001)
        assertEquals(66.72, summary.averageSpeedKmh!!, 0.05)
        assertEquals(1_700_000_000_000L, summary.startTimeMs)
        assertEquals(1_700_000_060_000L, summary.endTimeMs)
    }

    @Test
    fun `sammanfattning hoppar over ogiltiga punkter och ogiltig hastighet`() {
        val summary = TripLogic.summarize(
            listOf(
                point(lat = 0.0, lon = 0.0, speedKmh = 200.0),
                point(lat = Double.NaN, speedKmh = 200.0),
                point(speedKmh = Double.NaN),
                point(timeMs = 1_700_000_010_000L, speedKmh = -1.0),
            ),
        )
        assertEquals(2, summary.pointCount)
        assertEquals(0.0, summary.distanceMeters, 0.001)
        assertNull(summary.maxSpeedKmh)
        // Stracka 0 pa 10 s ger snitt 0, inte null.
        assertEquals(0.0, summary.averageSpeedKmh!!, 0.001)
    }

    @Test
    fun `sammanfattning med tom eller en punkt ger nollor och null aldrig NaN`() {
        val empty = TripLogic.summarize(emptyList())
        assertEquals(0, empty.pointCount)
        assertEquals(0.0, empty.distanceMeters, 0.0)
        assertEquals(0L, empty.durationMs)
        assertNull(empty.maxSpeedKmh)
        assertNull(empty.averageSpeedKmh)
        assertNull(empty.startTimeMs)
        assertNull(empty.endTimeMs)

        val single = TripLogic.summarize(listOf(point(speedKmh = 30.0)))
        assertEquals(1, single.pointCount)
        assertEquals(0L, single.durationMs)
        assertEquals(30.0, single.maxSpeedKmh!!, 0.001)
        assertNull(single.averageSpeedKmh)
    }

    @Test
    fun `sammanfattning utan kand tid ger nolltid och nullsnitt`() {
        val summary = TripLogic.summarize(
            listOf(
                point(lat = 59.32, timeMs = 0L),
                point(lat = 59.33, timeMs = 0L),
            ),
        )
        assertEquals(2, summary.pointCount)
        assertTrue(summary.distanceMeters > 1_000.0)
        assertEquals(0L, summary.durationMs)
        assertNull(summary.averageSpeedKmh)
        assertNull(summary.startTimeMs)
    }

    @Test
    fun `haversine ar noll for samma punkt och ogiltig indata`() {
        assertEquals(0.0, TripLogic.haversineMeters(59.32, 18.06, 59.32, 18.06), 0.001)
        assertEquals(0.0, TripLogic.haversineMeters(Double.NaN, 18.06, 59.32, 18.06), 0.0)
        assertEquals(0.0, TripLogic.haversineMeters(0.0, 0.0, 59.32, 18.06), 0.0)
        // Antipodala punkter ska inte ge NaN.
        val antipodal = TripLogic.haversineMeters(10.0, 20.0, -10.0, -160.0)
        assertTrue(antipodal.isFinite() && antipodal > 19_000_000.0)
    }

    @Test
    fun `sammanfattning fran telemetri`() {
        val summary = TripLogic.summarizeTelemetry(
            listOf(
                TelemetryPoint(0L, 1_700_000_000_000L, 59.32, 18.0686, 40.0, null, null),
                TelemetryPoint(60_000L, 1_700_000_060_000L, 59.33, 18.0686, 80.0, null, null),
            ),
        )
        assertEquals(2, summary.pointCount)
        assertEquals(80.0, summary.maxSpeedKmh!!, 0.001)
        assertEquals(60_000L, summary.durationMs)
    }

    // ---------- RoadFetchRetryLogic ----------

    @Test
    fun `backoff ar noll utan misslyckanden och fordubblas till taket 120 s`() {
        assertEquals(0L, RoadFetchRetryLogic.backoffMs(0))
        assertEquals(0L, RoadFetchRetryLogic.backoffMs(-3))
        assertEquals(20_000L, RoadFetchRetryLogic.backoffMs(1))
        assertEquals(40_000L, RoadFetchRetryLogic.backoffMs(2))
        assertEquals(80_000L, RoadFetchRetryLogic.backoffMs(3))
        assertEquals(120_000L, RoadFetchRetryLogic.backoffMs(4))
        assertEquals(120_000L, RoadFetchRetryLogic.backoffMs(100))
    }

    @Test
    fun `backoff med egen bas for vagkartan`() {
        assertEquals(30_000L, RoadFetchRetryLogic.backoffMs(1, baseMs = 30_000L))
        assertEquals(60_000L, RoadFetchRetryLogic.backoffMs(2, baseMs = 30_000L))
        assertEquals(120_000L, RoadFetchRetryLogic.backoffMs(3, baseMs = 30_000L))
        // Ogiltig bas/tak faller tillbaka pa standard.
        assertEquals(20_000L, RoadFetchRetryLogic.backoffMs(1, baseMs = 0L))
        assertEquals(40_000L, RoadFetchRetryLogic.backoffMs(2, maxMs = -1L))
    }

    @Test
    fun `nytt forsok forst nar backoffen gatt ut`() {
        val lastAttempt = 1_000_000L
        assertFalse(RoadFetchRetryLogic.shouldRetryNow(1, lastAttempt, lastAttempt))
        assertFalse(RoadFetchRetryLogic.shouldRetryNow(1, lastAttempt, lastAttempt + 19_999L))
        assertTrue(RoadFetchRetryLogic.shouldRetryNow(1, lastAttempt, lastAttempt + 20_000L))
        assertTrue(RoadFetchRetryLogic.shouldRetryNow(3, lastAttempt, lastAttempt + 80_000L))
        assertFalse(RoadFetchRetryLogic.shouldRetryNow(3, lastAttempt, lastAttempt + 79_999L))
    }

    @Test
    fun `nytt forsok direkt utan misslyckanden eller tidigare forsok`() {
        assertTrue(RoadFetchRetryLogic.shouldRetryNow(0, 1_000_000L, 1_000_000L))
        assertTrue(RoadFetchRetryLogic.shouldRetryNow(5, 0L, 1_000_000L))
        // Klockan bakat (omstart/justering) ska inte lasa hamtningen.
        assertTrue(RoadFetchRetryLogic.shouldRetryNow(5, 2_000_000L, 1_000_000L))
    }

    @Test
    fun `kvarvarande vantetid raknas ner till noll`() {
        val lastAttempt = 1_000_000L
        assertEquals(20_000L, RoadFetchRetryLogic.remainingWaitMs(1, lastAttempt, lastAttempt))
        assertEquals(5_000L, RoadFetchRetryLogic.remainingWaitMs(1, lastAttempt, lastAttempt + 15_000L))
        assertEquals(0L, RoadFetchRetryLogic.remainingWaitMs(1, lastAttempt, lastAttempt + 25_000L))
        assertEquals(0L, RoadFetchRetryLogic.remainingWaitMs(0, lastAttempt, lastAttempt))
    }
}

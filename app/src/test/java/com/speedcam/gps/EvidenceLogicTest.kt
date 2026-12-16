package com.speedcam.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.TimeZone

/** Tester för bevisklipp: CSV-parsning, statistik, rapport, SHA-256 (v10.35). */
class EvidenceLogicTest {

    private val csv = """
        elapsed_ms,utc_ms,latitude,longitude,speed_kmh,accuracy_m,g_force
        0,1700000000000,59.3300,18.0600,0.00,5.0,1.00
        1000,1700000001000,59.3301,18.0601,36.00,4.0,1.20
        2000,1700000002000,59.3302,18.0602,72.00,4.0,3.50
        3000,1700000003000,59.3303,18.0603,,4.0,
    """.trimIndent()

    @Test
    fun parseCsv_readsPointsAndMissingValuesAsNull() {
        val points = EvidenceLogic.parseCsv(csv)
        assertEquals(4, points.size)
        assertEquals(36.0, points[1].speedKmh!!, 0.001)
        assertNull(points[3].speedKmh)
        assertNull(points[3].gForce)
        assertEquals(3.5, points[2].gForce!!, 0.001)
    }

    @Test
    fun parseCsv_oldFormatWithoutGForceStillParses() {
        val old = """
            elapsed_ms,utc_ms,latitude,longitude,speed_kmh,accuracy_m
            0,1700000000000,59.0,18.0,10.00,5.0
        """.trimIndent()
        val points = EvidenceLogic.parseCsv(old)
        assertEquals(1, points.size)
        assertNull(points[0].gForce)
        assertEquals(10.0, points[0].speedKmh!!, 0.001)
    }

    @Test
    fun parseCsv_skipsBrokenAndInvalidRows() {
        val broken = """
            elapsed_ms,utc_ms,latitude,longitude,speed_kmh,accuracy_m,g_force
            trasig rad
            0,1700000000000,999.0,18.0,10.0,5.0,1.0
            1000,1700000001000,59.0,18.0,-5.0,5.0,NaN
            2000,inte-ett-tal,59.0,18.0,10.0,5.0,1.0
        """.trimIndent()
        val points = EvidenceLogic.parseCsv(broken)
        assertEquals(1, points.size)
        assertNull(points[0].speedKmh)
        assertNull(points[0].gForce)
        assertTrue(EvidenceLogic.parseCsv("").isEmpty())
        assertTrue(EvidenceLogic.parseCsv("   ").isEmpty())
    }

    @Test
    fun stats_maxAverageSpeedGForceAndPositions() {
        val stats = EvidenceLogic.stats(EvidenceLogic.parseCsv(csv))!!
        assertEquals(4, stats.pointCount)
        assertEquals(1700000000000L, stats.startUtcMs)
        assertEquals(1700000003000L, stats.endUtcMs)
        assertEquals(59.33, stats.startLatitude, 0.0001)
        assertEquals(59.3303, stats.endLatitude, 0.0001)
        assertEquals(72.0, stats.maxSpeedKmh!!, 0.001)
        assertEquals(36.0, stats.averageSpeedKmh!!, 0.001)
        assertEquals(3.5, stats.maxGForce!!, 0.001)
        assertTrue(stats.distanceMeters > 0.0)
        assertNull(EvidenceLogic.stats(emptyList()))
    }

    @Test
    fun stats_missingSpeedAndGStayNullNeverZero() {
        val points = EvidenceLogic.parseCsv(
            "0,1700000000000,59.0,18.0,,5.0,\n1000,1700000001000,59.0,18.0,,5.0,"
        )
        val stats = EvidenceLogic.stats(points)!!
        assertNull(stats.maxSpeedKmh)
        assertNull(stats.averageSpeedKmh)
        assertNull(stats.maxGForce)
    }

    @Test
    fun sha256_knownValuesAndStreamMatchesBytes() {
        // Kända SHA-256-värden.
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            EvidenceLogic.sha256Hex(ByteArray(0)),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            EvidenceLogic.sha256Hex("abc".toByteArray()),
        )
        val data = ByteArray(200_000) { (it % 251).toByte() }
        assertEquals(
            EvidenceLogic.sha256Hex(data),
            EvidenceLogic.sha256Hex(ByteArrayInputStream(data)),
        )
    }

    @Test
    fun nearestCsvName_picksClosestWithinWindowOnly() {
        val names = listOf(
            "SpeedCam_GPS_1700000000000.csv",
            "SpeedCam_GPS_1700000600000.csv",
            "annat.csv",
        )
        assertEquals(
            "SpeedCam_GPS_1700000600000.csv",
            EvidenceLogic.nearestCsvName(names, 1700000605000L),
        )
        // För långt bort i tiden: hellre ingen telemetri än fel film.
        assertNull(EvidenceLogic.nearestCsvName(names, 1700003600000L))
        assertNull(EvidenceLogic.nearestCsvName(emptyList(), 1700000000000L))
        assertEquals(1700000000000L, EvidenceLogic.csvMillis("SpeedCam_GPS_1700000000000.csv"))
        assertNull(EvidenceLogic.csvMillis("SpeedCam_GPS_abc.csv"))
    }

    @Test
    fun folderName_isSortableTimestamp() {
        val utc = TimeZone.getTimeZone("UTC")
        assertEquals("2023-11-14_221320-000", EvidenceLogic.folderName(1700000000000L, utc))
    }

    @Test
    fun reportHtml_containsHashStatsAndEscapesFileName() {
        val points = EvidenceLogic.parseCsv(csv)
        val html = EvidenceLogic.reportHtml(
            videoFileName = "SpeedCam_<script>.mp4",
            videoSizeBytes = 12_400_000L,
            videoDurationMs = 65_000L,
            sha256 = "abc123",
            createdAtMs = 1700000100000L,
            stats = EvidenceLogic.stats(points),
            points = points,
            timeZone = TimeZone.getTimeZone("UTC"),
        )
        assertTrue(html.contains("abc123"))
        assertTrue(html.contains("SHA-256"))
        assertTrue(html.contains("72,0 km/h"))
        assertTrue(html.contains("3,50 g"))
        assertTrue(html.contains("1:05"))
        assertTrue(html.contains("<svg"))
        // Filnamnet escapas, ingen rå HTML-injektion.
        assertFalse(html.contains("<script>.mp4"))
        assertTrue(html.contains("&lt;script&gt;"))
        // Inget överdrivet juridiskt löfte.
        assertTrue(html.contains("garanterar inte"))
    }

    @Test
    fun reportHtml_missingTelemetrySaidHonestly() {
        val html = EvidenceLogic.reportHtml(
            videoFileName = "SpeedCam_MANUELL_1.mp4",
            videoSizeBytes = 1024L,
            videoDurationMs = 30_000L,
            sha256 = "deadbeef",
            createdAtMs = 1700000100000L,
            stats = null,
            points = emptyList(),
            timeZone = TimeZone.getTimeZone("UTC"),
        )
        assertTrue(html.contains("Saknas för det här klippet"))
        assertFalse(html.contains("<svg"))
    }

    @Test
    fun routeSvg_needsAtLeastTwoPoints() {
        assertEquals("", EvidenceLogic.routeSvg(emptyList()))
        assertEquals(
            "",
            EvidenceLogic.routeSvg(EvidenceLogic.parseCsv(csv).take(1)),
        )
        val svg = EvidenceLogic.routeSvg(EvidenceLogic.parseCsv(csv))
        assertTrue(svg.contains("polyline"))
    }

    @Test
    fun nearestCsvName_tightWindowRejectsNeighbourSegment() {
        // Buffertsegment är 60 s: saknas den egna CSV:n ska grannens
        // INTE plockas (v10.36) – hellre ärligt "saknas".
        val names = listOf("SpeedCam_GPS_1700000030000.csv")
        assertNull(EvidenceLogic.nearestCsvName(names, 1700000000000L))
        assertEquals(
            "SpeedCam_GPS_1700000030000.csv",
            EvidenceLogic.nearestCsvName(names, 1700000025000L),
        )
    }

    @Test
    fun telemetryMatchTime_prefersSegmentRecordOverMediaStoreDate() {
        // HUD-kopians MediaStore-datum = exportens sluttid; segmentets
        // egen tid ur registret är den rätta matchningen (v10.36).
        assertEquals(1000L, EvidenceLogic.telemetryMatchTimeMs(1000L, 999000L))
        assertEquals(999000L, EvidenceLogic.telemetryMatchTimeMs(0L, 999000L))
    }

    @Test
    fun hasBurnedHud_onlyEditedWithoutNohud() {
        assertTrue(EvidenceLogic.hasBurnedHud("SpeedCam_EDITED_BUFFERT_MANUELL_HUD_1.mp4"))
        assertTrue(EvidenceLogic.hasBurnedHud("SpeedCam_EDITED_MANUELL_1.mp4"))
        assertFalse(EvidenceLogic.hasBurnedHud("SpeedCam_EDITED_MANUELL_NOHUD_1.mp4"))
        assertFalse(EvidenceLogic.hasBurnedHud("SpeedCam_BUFFERT_MANUELL_1.mp4"))
    }

    @Test
    fun averageSpeed_timeWeightedNotSampleMean() {
        // Tät period i hög fart + långsam period: sampelmedel skulle
        // övervikta den täta perioden.
        val points = EvidenceLogic.parseCsv(
            "0,1700000000000,59.0,18.0,100.0,5.0,1.0\n" +
                "1000,1700000001000,59.0,18.0,100.0,5.0,1.0\n" +
                "11000,1700000011000,59.0,18.0,0.0,5.0,1.0"
        )
        // Intervall 1: 100 km/h i 1 s. Intervall 2: snitt 50 i 10 s
        // men >10 s? exakt 10 s räknas: (100*1 + 50*10)/11 = 54,5.
        assertEquals(54.545, EvidenceLogic.stats(points)!!.averageSpeedKmh!!, 0.01)
        // Gap över 10 s räknas inte alls.
        val gapped = EvidenceLogic.parseCsv(
            "0,1700000000000,59.0,18.0,60.0,5.0,1.0\n" +
                "60000,1700000060000,59.0,18.0,0.0,5.0,1.0"
        )
        assertNull(EvidenceLogic.stats(gapped)!!.averageSpeedKmh)
    }

    @Test
    fun formatting_bytesAndDuration() {
        assertEquals("512 B", EvidenceLogic.formatBytes(512L))
        assertEquals("1,0 kB", EvidenceLogic.formatBytes(1024L))
        assertEquals("okänd", EvidenceLogic.formatBytes(-1L))
        assertEquals("0:30", EvidenceLogic.formatDuration(30_000L))
        assertEquals("2:05", EvidenceLogic.formatDuration(125_000L))
        assertEquals("okänd", EvidenceLogic.formatDuration(0L))
    }
}

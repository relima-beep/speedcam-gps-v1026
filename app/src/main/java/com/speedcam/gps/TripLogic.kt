package com.speedcam.gps

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Ren, testbar logik för körningshistorik (v10.43): GPX 1.1-export av en
 * körning, sammanfattning (sträcka/tid/hastighet) ur telemetrisampel och
 * backoff för misslyckade Overpass-hämtningar. Inga Android-beroenden.
 *
 * Indata är i första hand befintliga [TelemetryPoint] (EvidenceLogic),
 * som redan är ren. [GpxPoint] finns för anropare som har höjddata eller
 * annan källa än telemetri-CSV:n (CSV:n saknar höjd, så ele utelämnas
 * vid export från telemetri – aldrig påhittad höjd).
 */

/**
 * En punkt i en körning. [timeMs] är epoch-millisekunder (UTC);
 * <= 0 betyder okänd tid och ger ingen <time> i GPX:en.
 * [speedKmh]/[altitudeM] = null betyder okänt värde, aldrig falsk 0.
 */
data class GpxPoint(
    val latitude: Double,
    val longitude: Double,
    val timeMs: Long,
    val speedKmh: Double? = null,
    val altitudeM: Double? = null,
) {
    companion object {
        /** Telemetripunkt till GPX-punkt; höjd saknas i CSV:n och blir null. */
        fun fromTelemetry(point: TelemetryPoint): GpxPoint = GpxPoint(
            latitude = point.latitude,
            longitude = point.longitude,
            timeMs = point.utcMs,
            speedKmh = point.speedKmh,
            altitudeM = null,
        )
    }
}

/**
 * Gemensam giltighetsregel för körningspunkter. Ogiltig är en punkt med
 * NaN/oändlig koordinat, latitud utanför ±90, longitud utanför ±180 –
 * eller exakt (0, 0). (0, 0) ligger i Atlanten utanför Afrika och är i
 * praktiken alltid GPS:ens "ingen fix än"-värde, aldrig en verklig
 * körningspunkt för den här appen; den hoppas därför över i både
 * export och sammanfattning i stället för att dra rutten dit.
 */
object TripPointLogic {
    fun isValid(latitude: Double, longitude: Double): Boolean {
        if (!latitude.isFinite() || !longitude.isFinite()) return false
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return false
        return !(latitude == 0.0 && longitude == 0.0)
    }

    fun isValid(point: GpxPoint): Boolean = isValid(point.latitude, point.longitude)

    /** Giltiga punkter sorterade på tid; ogiltiga hoppas över. */
    fun validSorted(points: List<GpxPoint>): List<GpxPoint> =
        points.filter { isValid(it) }.sortedBy { it.timeMs }
}

/** Bygger GPX 1.1 (http://www.topografix.com/GPX/1/1) som sträng. */
object GpxLogic {
    const val CREATOR = "SpeedCam GPS"

    /**
     * GPX-dokument med ett spår ([name] XML-escapas) och ett segment.
     * Punkterna sorteras på tid och ogiltiga hoppas över (se
     * [TripPointLogic]). Hastighet skrivs som Garmin TrackPointExtension
     * i m/s (GPX 1.1 har inget eget speed-element i trkpt); saknad/
     * ogiltig hastighet eller höjd utelämnas helt. Tom/ogiltig indata
     * ger ändå ett giltigt GPX-dokument med tomt segment.
     */
    fun build(name: String, points: List<GpxPoint>): String {
        val valid = TripPointLogic.validSorted(points)
        val out = StringBuilder()
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append(
            "<gpx version=\"1.1\" creator=\"$CREATOR\"" +
                " xmlns=\"http://www.topografix.com/GPX/1/1\"" +
                " xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"" +
                " xmlns:gpxtpx=\"http://www.garmin.com/xmlschemas/TrackPointExtension/v1\"" +
                " xsi:schemaLocation=\"http://www.topografix.com/GPX/1/1" +
                " http://www.topografix.com/GPX/1/1/gpx.xsd\">\n",
        )
        out.append("  <metadata>\n")
        out.append("    <name>").append(escapeXml(name)).append("</name>\n")
        valid.firstOrNull { it.timeMs > 0L }?.let {
            out.append("    <time>").append(iso8601Utc(it.timeMs)).append("</time>\n")
        }
        out.append("  </metadata>\n")
        out.append("  <trk>\n")
        out.append("    <name>").append(escapeXml(name)).append("</name>\n")
        out.append("    <trkseg>\n")
        for (point in valid) {
            out.append("      <trkpt lat=\"")
                .append(format(point.latitude, 7))
                .append("\" lon=\"")
                .append(format(point.longitude, 7))
                .append("\">\n")
            // Elementordningen ele, time, extensions följer GPX 1.1-schemat.
            point.altitudeM?.takeIf { it.isFinite() }?.let {
                out.append("        <ele>").append(format(it, 1)).append("</ele>\n")
            }
            if (point.timeMs > 0L) {
                out.append("        <time>").append(iso8601Utc(point.timeMs)).append("</time>\n")
            }
            point.speedKmh?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                out.append("        <extensions><gpxtpx:TrackPointExtension><gpxtpx:speed>")
                    .append(format(it / 3.6, 2))
                    .append("</gpxtpx:speed></gpxtpx:TrackPointExtension></extensions>\n")
            }
            out.append("      </trkpt>\n")
        }
        out.append("    </trkseg>\n")
        out.append("  </trk>\n")
        out.append("</gpx>\n")
        return out.toString()
    }

    /** GPX direkt ur telemetrisampel (t.ex. parsade med EvidenceLogic.parseCsv). */
    fun buildFromTelemetry(name: String, points: List<TelemetryPoint>): String =
        build(name, points.map { GpxPoint.fromTelemetry(it) })

    /**
     * XML-escapar text och tar bort styrtecken som är ogiltiga i XML 1.0
     * (allt under 0x20 utom tab/radbrytning), så ett fil-/körningsnamn
     * aldrig kan göra dokumentet oparsbar.
     */
    fun escapeXml(text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&apos;")
                '\t', '\n', '\r' -> out.append(ch)
                else -> if (ch >= ' ') out.append(ch)
            }
        }
        return out.toString()
    }

    /** Epoch-ms till ISO 8601 UTC, t.ex. "2023-11-14T22:13:20.000Z". */
    fun iso8601Utc(timeMs: Long): String {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date(timeMs))
    }

    private fun format(value: Double, decimals: Int): String =
        String.format(Locale.US, "%.${decimals}f", value)
}

/**
 * Sammanfattning av en körning. [pointCount] räknar bara giltiga punkter.
 * [maxSpeedKmh] är högsta hastighetssampel (null när inget giltigt
 * hastighetssampel finns – den härleds inte ur positioner, GPS-brus
 * skulle ge påhittade toppar). [averageSpeedKmh] är sträcka/tid
 * (null när tiden är 0 eller okänd). [startTimeMs]/[endTimeMs] är
 * första/sista giltiga tidpunkt, null när ingen punkt har känd tid.
 */
data class TripSummary(
    val pointCount: Int,
    val distanceMeters: Double,
    val durationMs: Long,
    val maxSpeedKmh: Double?,
    val averageSpeedKmh: Double?,
    val startTimeMs: Long?,
    val endTimeMs: Long?,
)

object TripLogic {
    // Samma jordradie som EvidenceLogic.haversineMeters, så sträckor
    // stämmer mellan bevisklipp och körningshistorik.
    private const val EARTH_RADIUS_METERS = 6_371_000.0

    /**
     * Räknar sammanfattningen ur sampel. Ogiltiga punkter hoppas över
     * (se [TripPointLogic]), resten sorteras på tid och sträckan är
     * summan av haversine-avstånden mellan på varandra följande
     * punkter. Ingen filtrering/utjämning görs: GPS-brus vid stillastående
     * kan blåsa upp sträckan något, så anroparen får förfiltrera om det
     * behövs. Tom/ogiltig indata ger nollor och null, aldrig NaN.
     */
    fun summarize(points: List<GpxPoint>): TripSummary {
        val valid = TripPointLogic.validSorted(points)
        if (valid.isEmpty()) {
            return TripSummary(
                pointCount = 0,
                distanceMeters = 0.0,
                durationMs = 0L,
                maxSpeedKmh = null,
                averageSpeedKmh = null,
                startTimeMs = null,
                endTimeMs = null,
            )
        }
        var distance = 0.0
        for (i in 1 until valid.size) {
            distance += haversineMeters(
                valid[i - 1].latitude, valid[i - 1].longitude,
                valid[i].latitude, valid[i].longitude,
            )
        }
        val knownTimes = valid.map { it.timeMs }.filter { it > 0L }
        val startTimeMs = knownTimes.minOrNull()
        val endTimeMs = knownTimes.maxOrNull()
        val durationMs =
            if (startTimeMs != null && endTimeMs != null) endTimeMs - startTimeMs else 0L
        val maxSpeedKmh = valid.mapNotNull { it.speedKmh }
            .filter { it.isFinite() && it >= 0.0 }
            .maxOrNull()
        val averageSpeedKmh = if (durationMs > 0L) {
            distance / (durationMs / 1_000.0) * 3.6
        } else {
            null
        }
        return TripSummary(
            pointCount = valid.size,
            distanceMeters = distance,
            durationMs = durationMs,
            maxSpeedKmh = maxSpeedKmh,
            averageSpeedKmh = averageSpeedKmh,
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
        )
    }

    /** Sammanfattning direkt ur telemetrisampel. */
    fun summarizeTelemetry(points: List<TelemetryPoint>): TripSummary =
        summarize(points.map { GpxPoint.fromTelemetry(it) })

    /** Storcirkelavstånd i meter; ogiltig indata ger 0, aldrig NaN. */
    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        if (!TripPointLogic.isValid(lat1, lon1) || !TripPointLogic.isValid(lat2, lon2)) {
            return 0.0
        }
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        // Klampas: vid (nästan) antipodala punkter kan flyttalsfel ge
        // a strax över 1 och sqrt(1 - a) blir då NaN.
        val clamped = a.coerceIn(0.0, 1.0)
        return 2 * EARTH_RADIUS_METERS * atan2(sqrt(clamped), sqrt(1 - clamped))
    }
}

/**
 * Backoff efter misslyckade Overpass-hämtningar (hastighetsgräns/vägar),
 * så ett nät-/serverfel inte leder till att appen hamrar Overpass i
 * hämtningstakten. Värdena passar befintliga intervall:
 * SpeedLimitFetcher hämtar tidigast var 20:e s (refresh 60 s) och
 * RoadMiniMapView försöker igen efter 15/30 s. Basen 20 s ligger alltså
 * aldrig under hastighetsgränsens minimiintervall, fördubblingen
 * (20/40/80 s) passerar refresh-intervallet, och taket 120 s håller
 * återhämtningen rimlig efter längre avbrott. Anropare med eget
 * minimiintervall kan skicka egen [baseMs] (t.ex. 30_000 för vägkartan).
 *
 * Ren beslutslogik: anroparen räknar misslyckanden i rad (nollställ vid
 * lyckad hämtning) och sparar senaste försökstid i samma klocka som
 * [nowMs] (elapsedRealtime för SpeedLimitFetcher, currentTimeMillis
 * för RoadMiniMapView – blanda aldrig klockor).
 */
object RoadFetchRetryLogic {
    const val BASE_BACKOFF_MS = 20_000L
    const val MAX_BACKOFF_MS = 120_000L

    /**
     * Väntetid efter [consecutiveFailures] misslyckanden i rad:
     * 0 eller färre ger 0 (ingen väntan), därefter exponentiell
     * fördubbling från [baseMs] med taket [maxMs].
     * Ogiltig bas/tak faller tillbaka på standardvärdena.
     */
    fun backoffMs(
        consecutiveFailures: Int,
        baseMs: Long = BASE_BACKOFF_MS,
        maxMs: Long = MAX_BACKOFF_MS,
    ): Long {
        if (consecutiveFailures <= 0) return 0L
        val base = if (baseMs > 0L) baseMs else BASE_BACKOFF_MS
        val cap = if (maxMs > 0L) maxMs else MAX_BACKOFF_MS
        var wait = base
        var doublings = consecutiveFailures - 1
        while (doublings > 0 && wait < cap) {
            wait = if (wait > cap / 2) cap else wait * 2
            doublings--
        }
        return minOf(wait, cap)
    }

    /**
     * Sant när ett nytt försök får göras nu. Inga misslyckanden eller
     * inget tidigare försök ([lastAttemptMs] <= 0) ger alltid sant.
     * Negativ ålder (klockan har gått bakåt, t.ex. sparad
     * elapsedRealtime efter omstart eller väggklockejustering) ger
     * också sant: ett extra försök är bättre än att hämtningen låser
     * sig tills klockan hunnit ikapp.
     */
    fun shouldRetryNow(
        consecutiveFailures: Int,
        lastAttemptMs: Long,
        nowMs: Long,
        baseMs: Long = BASE_BACKOFF_MS,
        maxMs: Long = MAX_BACKOFF_MS,
    ): Boolean = remainingWaitMs(consecutiveFailures, lastAttemptMs, nowMs, baseMs, maxMs) == 0L

    /** Millisekunder kvar att vänta innan nytt försök; 0 = försök nu. */
    fun remainingWaitMs(
        consecutiveFailures: Int,
        lastAttemptMs: Long,
        nowMs: Long,
        baseMs: Long = BASE_BACKOFF_MS,
        maxMs: Long = MAX_BACKOFF_MS,
    ): Long {
        val wait = backoffMs(consecutiveFailures, baseMs, maxMs)
        if (wait == 0L || lastAttemptMs <= 0L) return 0L
        val ageMs = nowMs - lastAttemptMs
        if (ageMs < 0L) return 0L
        return maxOf(0L, wait - ageMs)
    }
}

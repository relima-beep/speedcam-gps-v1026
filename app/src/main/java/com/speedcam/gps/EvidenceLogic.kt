package com.speedcam.gps

import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Ren, testbar logik för bevisklipp (v10.35, Pro): parsar sparad
 * GPS-telemetri (CSV), räknar statistik, bygger HTML-rapporten och
 * kontrollsumman (SHA-256) för videofilen.
 *
 * Ärlighet: rapporten påstår aldrig mer än data visar. Saknas GPS eller
 * G-kraft i telemetrin sägs det rakt ut, och kontrollsumman visar bara
 * att filen är oförändrad sedan paketet skapades – den är ingen garanti
 * för juridiskt bevisvärde.
 */

/** En rad ur telemetri-CSV:n. Null = värdet saknas/ogiltigt, aldrig falsk 0. */
data class TelemetryPoint(
    val elapsedMs: Long,
    val utcMs: Long,
    val latitude: Double,
    val longitude: Double,
    val speedKmh: Double?,
    val accuracyMeters: Double?,
    val gForce: Double?,
)

data class EvidenceStats(
    val pointCount: Int,
    val startUtcMs: Long,
    val endUtcMs: Long,
    val startLatitude: Double,
    val startLongitude: Double,
    val endLatitude: Double,
    val endLongitude: Double,
    val maxSpeedKmh: Double?,
    val averageSpeedKmh: Double?,
    val maxGForce: Double?,
    val distanceMeters: Double,
)

object EvidenceLogic {
    /**
     * Parsar telemetri-CSV (format från CsvLogic). Rubrikraden och trasiga
     * rader hoppas över. Äldre CSV utan g_force-kolumn ger gForce = null.
     * Ogiltiga koordinater/hastigheter (NaN, oändligt, negativ hastighet)
     * blir null eller raden kastas – aldrig påhittade värden.
     */
    fun parseCsv(text: String): List<TelemetryPoint> {
        if (text.isBlank()) return emptyList()
        val points = mutableListOf<TelemetryPoint>()
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("elapsed_ms")) continue
            val fields = trimmed.split(",")
            if (fields.size < 4) continue
            val elapsed = fields[0].trim().toLongOrNull() ?: continue
            val utc = fields[1].trim().toLongOrNull() ?: continue
            val lat = fields[2].trim().toDoubleOrNull() ?: continue
            val lon = fields[3].trim().toDoubleOrNull() ?: continue
            if (!lat.isFinite() || !lon.isFinite()) continue
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
            val speed = fields.getOrNull(4)?.trim()?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0.0 }
            val accuracy = fields.getOrNull(5)?.trim()?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0.0 }
            val gForce = fields.getOrNull(6)?.trim()?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0.0 }
            points += TelemetryPoint(elapsed, utc, lat, lon, speed, accuracy, gForce)
        }
        return points.sortedBy { it.utcMs }
    }

    /** Statistik ur telemetripunkter; null när inga punkter finns. */
    fun stats(points: List<TelemetryPoint>): EvidenceStats? {
        if (points.isEmpty()) return null
        val speeds = points.mapNotNull { it.speedKmh }
        val gForces = points.mapNotNull { it.gForce }
        var distance = 0.0
        for (i in 1 until points.size) {
            distance += haversineMeters(
                points[i - 1].latitude, points[i - 1].longitude,
                points[i].latitude, points[i].longitude,
            )
        }
        val first = points.first()
        val last = points.last()
        return EvidenceStats(
            pointCount = points.size,
            startUtcMs = first.utcMs,
            endUtcMs = last.utcMs,
            startLatitude = first.latitude,
            startLongitude = first.longitude,
            endLatitude = last.latitude,
            endLongitude = last.longitude,
            maxSpeedKmh = speeds.maxOrNull(),
            averageSpeedKmh = timeWeightedAverageSpeed(points),
            maxGForce = gForces.maxOrNull(),
            distanceMeters = distance,
        )
    }

    /**
     * Snitthastighet viktad efter tid mellan GPS-punkterna, inte ett
     * rakt medel av sampel: GPS-uppdateringar kommer ojämnt (tätare vid
     * rörelse, glesare/gap vid signalbortfall), så ett sampelmedel
     * överviktar täta perioder. Intervall längre än 10 s (signalbortfall)
     * räknas inte – hastigheten under gapet är okänd. En ensam punkt
     * ger dess hastighet; saknas hastighet helt blir det null.
     */
    fun timeWeightedAverageSpeed(points: List<TelemetryPoint>): Double? {
        var weightedSum = 0.0
        var totalMs = 0L
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val dt = b.utcMs - a.utcMs
            if (dt <= 0L || dt > 10_000L) continue
            val speedA = a.speedKmh ?: continue
            val speedB = b.speedKmh ?: continue
            weightedSum += (speedA + speedB) / 2.0 * dt
            totalMs += dt
        }
        if (totalMs > 0L) return weightedSum / totalMs
        // Flera punkter men inget giltigt intervall (bara gap): snittet
        // är okänt, inte sampelmedlet. En ensam punkt ger sin hastighet.
        if (points.size > 1) return null
        return points.firstOrNull()?.speedKmh
    }

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val earthRadius = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        return 2 * earthRadius * atan2(sqrt(a), sqrt(1 - a))
    }

    /** SHA-256 som hexsträng av en bytearray. */
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /**
     * SHA-256 som hexsträng av en ström, läst i bitar så stora videofiler
     * inte behöver ligga i minnet. Strömmen stängs inte här.
     */
    fun sha256Hex(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Mappnamn för ett bevipaket, t.ex. "2026-12-15_143005-123".
     * Millisekunderna gör namnet unikt även om två paket skapas inom
     * samma sekund – annars hamnar de i samma mapp och MediaStore
     * döper om filer till "rapport (1).html" osv.
     */
    fun folderName(epochMs: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val format = SimpleDateFormat("yyyy-MM-dd_HHmmss-SSS", Locale.US)
        format.timeZone = timeZone
        return format.format(Date(epochMs))
    }

    /**
     * Tiden telemetrin ska matchas mot: segmentets egen sluttid ur
     * segmentregistret (exportkopior ärver den, v10.32), INTE filmens
     * MediaStore-datum. För en HUD-kopia är MediaStore-datumet när
     * exporten blev klar, vilket kan ligga ett eller flera segment
     * senare – då matchades fel CSV (grannsegmentets) in i rapporten.
     * Saknas registertid används MediaStore-datumet som reserv.
     */
    fun telemetryMatchTimeMs(recordCreatedAtMs: Long, dateAddedMs: Long): Long =
        if (recordCreatedAtMs > 0L) recordCreatedAtMs else dateAddedMs

    /**
     * Sant om filnamnet visar en HUD-exportkopia (EDITED utan NOHUD,
     * samma regel som filmlistans märkning). Rapporten säger rakt ut
     * om paketets film är ett original utan inbränd HUD.
     */
    fun hasBurnedHud(videoFileName: String): Boolean {
        val name = videoFileName.uppercase(Locale.US)
        return "EDITED" in name && "NOHUD" !in name
    }

    /**
     * Hittar telemetri-CSV:n som hör till en film: filnamnet är
     * SpeedCam_GPS_<millis>.csv där millis är segmentets sluttid, så den
     * CSV vars tid ligger närmast filmens sluttid väljs – men bara inom
     * [maxDiffMs]. Fönstret är medvetet trångt (20 s): buffertsegment är
     * 60 s (v10.41), så ett vidare fönster kan plocka grannsegmentets CSV om den
     * egna saknas, och rapporten skulle redovisa fel körning. Hellre
     * ärligt "telemetri saknas" än fel data i ett bevisklipp.
     */
    fun nearestCsvName(
        names: List<String>,
        videoEndMs: Long,
        maxDiffMs: Long = 20_000L,
    ): String? {
        var best: String? = null
        var bestDiff = Long.MAX_VALUE
        for (name in names) {
            val millis = csvMillis(name) ?: continue
            val diff = kotlin.math.abs(millis - videoEndMs)
            if (diff < bestDiff) {
                bestDiff = diff
                best = name
            }
        }
        return if (best != null && bestDiff <= maxDiffMs) best else null
    }

    /** Millisekunder ur "SpeedCam_GPS_1700000000000.csv", annars null. */
    fun csvMillis(name: String): Long? {
        val match = Regex("""SpeedCam_GPS_(\d+)\.csv""").matchEntire(name.trim())
            ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    /** Mänsklig filstorlek, t.ex. "12,4 MB" (svensk decimalkomma). */
    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "okänd"
        if (bytes < 1024L) return "$bytes B"
        val units = listOf("kB", "MB", "GB")
        var value = bytes.toDouble()
        var unit = "B"
        for (candidate in units) {
            value /= 1024.0
            unit = candidate
            if (value < 1024.0) break
        }
        return String.format(Locale("sv", "SE"), "%.1f %s", value, unit)
    }

    /** Längd som "mm:ss", eller "okänd" för 0/negativt. */
    fun formatDuration(durationMs: Long): String {
        if (durationMs <= 0L) return "okänd"
        val totalSeconds = durationMs / 1000L
        return "%d:%02d".format(totalSeconds / 60L, totalSeconds % 60L)
    }

    /**
     * Enkel ruttbild som inline-SVG ur GPS-punkterna (ingen kartdata,
     * bara rutten). Tom sträng när färre än två punkter finns.
     * Grön punkt = start, röd = slut.
     */
    fun routeSvg(points: List<TelemetryPoint>, width: Int = 600, height: Int = 300): String {
        if (points.size < 2) return ""
        val minLat = points.minOf { it.latitude }
        val maxLat = points.maxOf { it.latitude }
        val minLon = points.minOf { it.longitude }
        val maxLon = points.maxOf { it.longitude }
        val latSpan = (maxLat - minLat).takeIf { it > 0.0 } ?: 0.0001
        val lonSpan = (maxLon - minLon).takeIf { it > 0.0 } ?: 0.0001
        val pad = 20.0
        fun x(lon: Double) = pad + (lon - minLon) / lonSpan * (width - 2 * pad)
        fun y(lat: Double) = height - pad - (lat - minLat) / latSpan * (height - 2 * pad)
        val polyline = points.joinToString(" ") {
            String.format(Locale.US, "%.1f,%.1f", x(it.longitude), y(it.latitude))
        }
        val first = points.first()
        val last = points.last()
        return """
            <svg width="$width" height="$height" viewBox="0 0 $width $height" xmlns="http://www.w3.org/2000/svg" role="img" aria-label="Rutt">
            <rect width="$width" height="$height" fill="#101418"/>
            <polyline points="$polyline" fill="none" stroke="#4da3ff" stroke-width="3" stroke-linejoin="round"/>
            <circle cx="${String.format(Locale.US, "%.1f", x(first.longitude))}" cy="${String.format(Locale.US, "%.1f", y(first.latitude))}" r="7" fill="#35d07f"/>
            <circle cx="${String.format(Locale.US, "%.1f", x(last.longitude))}" cy="${String.format(Locale.US, "%.1f", y(last.latitude))}" r="7" fill="#ff5252"/>
            </svg>
        """.trimIndent()
    }

    /**
     * HTML-rapport för bevipaketet. All användar-/filtext escapas.
     * [stats] = null betyder att telemetri saknas och det sägs rakt ut.
     */
    fun reportHtml(
        videoFileName: String,
        videoSizeBytes: Long,
        videoDurationMs: Long,
        sha256: String,
        createdAtMs: Long,
        stats: EvidenceStats?,
        points: List<TelemetryPoint>,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale("sv", "SE"))
        dateFormat.timeZone = timeZone
        fun date(ms: Long) = dateFormat.format(Date(ms))
        fun number(value: Double?, unit: String, decimals: Int = 1): String =
            if (value == null) "saknas" else
                String.format(Locale("sv", "SE"), "%.${decimals}f %s", value, unit)
        fun coord(lat: Double, lon: Double) =
            String.format(Locale.US, "%.6f, %.6f", lat, lon)

        val telemetryRows = if (stats == null) {
            """
            <tr><td>GPS-telemetri</td><td>Saknas för det här klippet (ingen matchande CSV hittades). Hastighet, position och G-kraft kan därför inte redovisas här – de kan ändå synas inbrända i filmen.</td></tr>
            """.trimIndent()
        } else {
            """
            <tr><td>Telemetriperiod</td><td>${date(stats.startUtcMs)} – ${date(stats.endUtcMs)} (${stats.pointCount} GPS-punkter)</td></tr>
            <tr><td>Startposition</td><td>${coord(stats.startLatitude, stats.startLongitude)}</td></tr>
            <tr><td>Slutposition</td><td>${coord(stats.endLatitude, stats.endLongitude)}</td></tr>
            <tr><td>Maxhastighet</td><td>${number(stats.maxSpeedKmh, "km/h")}</td></tr>
            <tr><td>Snitthastighet</td><td>${number(stats.averageSpeedKmh, "km/h")}</td></tr>
            <tr><td>Högsta G-kraft</td><td>${number(stats.maxGForce, "g", 2)}</td></tr>
            <tr><td>Sträcka (GPS, ungefärlig)</td><td>${number(stats.distanceMeters, "m", 0)}</td></tr>
            """.trimIndent()
        }
        val svg = routeSvg(points)
        val routeSection = if (svg.isEmpty()) "" else
            "<h2>Rutt</h2><p>Grön punkt: start. Röd punkt: slut. Bilden visar rutten ur GPS-punkterna, utan kartbakgrund.</p>$svg"

        return """
            <!DOCTYPE html>
            <html lang="sv">
            <head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>Bevisklipp – ${escapeHtml(videoFileName)}</title>
            <style>
            body{font-family:sans-serif;margin:24px;color:#14181d;background:#fff}
            table{border-collapse:collapse;margin:16px 0}
            td{border:1px solid #c9ced6;padding:8px 12px;vertical-align:top}
            td:first-child{font-weight:bold;background:#f2f4f7;white-space:nowrap}
            code{word-break:break-all}
            .note{color:#444;max-width:640px}
            </style></head>
            <body>
            <h1>Bevisklipp – SpeedCam GPS</h1>
            <p>Paketet skapades ${date(createdAtMs)}.</p>
            <table>
            <tr><td>Videofil</td><td>${escapeHtml(videoFileName)}</td></tr>
            <tr><td>Inbränd HUD</td><td>${if (hasBurnedHud(videoFileName)) "Ja – hastighet, GPS, rutt, G-kraft och tidsstämpel är inbrända i filmen." else "Nej – det här är originalfilmen utan inbränd HUD. Välj EDITED-kopian i filmlistan om du vill ha HUD inbränt i bevisklippet."}</td></tr>
            <tr><td>Längd</td><td>${formatDuration(videoDurationMs)}</td></tr>
            <tr><td>Filistorlek</td><td>${formatBytes(videoSizeBytes)}</td></tr>
            <tr><td>SHA-256</td><td><code>${escapeHtml(sha256)}</code></td></tr>
            $telemetryRows
            </table>
            $routeSection
            <p class="note">Kontrollsumman (SHA-256) är beräknad på videofilen i det här paketet när paketet skapades. Räknar man om den och får samma värde är filen oförändrad sedan dess; ett annat värde betyder att filen ändrats. Kontrollsumman garanterar inte i sig något juridiskt bevisvärde, och GPS-/hastighetsdata har den noggrannhet telefonens sensorer gav vid inspelningen. Hastighet och G-kraft samplas ungefär en gång per sekund, så korta toppar mellan samplen kan saknas, och sträckan ur GPS-punkterna är ungefärlig (GPS-brus vid stillastående kan lägga till meter).</p>
            </body>
            </html>
        """.trimIndent()
    }
}

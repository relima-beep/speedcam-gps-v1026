package com.speedcam.gps

import kotlin.math.cos
import kotlin.math.max

/** En fil som appen själv spelat in och registrerat för loop-hantering. */
data class SegmentRecord(
    val uri: String,
    val sizeBytes: Long,
    val createdAtMs: Long,
    val locked: Boolean,
    /** Sant för dashcam-buffertens egna segment (får raderas efter 2 min). */
    val bufferOwned: Boolean = false,
    /**
     * Buffertfönstret sessionen som skapade segmentet startade med
     * (v10.38), 0 = okänt (äldre poster). Städningen får aldrig
     * använda ett kortare fönster än segmentets eget: byter användaren
     * profil eller stänger av Pro efter en 5-minuterssession ska
     * segmenten inte raderas i efterhand med 2-minutersfönster.
     */
    val bufferWindowMs: Long = 0L,
    /** PiP-märkning för exportkopior (v10.47), se PipLogic.PipMark. */
    val pipMark: PipLogic.PipMark = PipLogic.PipMark.UNKNOWN,
)

object LoopLogic {
    /**
     * Väljer äldsta olåsta segment att radera tills totalen ryms inom [limitBytes].
     * Låsta och skyddade (t.ex. pågående/nyss avslutade) filer väljs aldrig.
     */
    fun selectForDeletion(
        records: List<SegmentRecord>,
        limitBytes: Long,
        protectedUris: Set<String> = emptySet(),
    ): List<SegmentRecord> {
        if (limitBytes <= 0L) return emptyList()
        var total = 0L
        for (record in records) {
            val size = record.sizeBytes.coerceAtLeast(0L)
            total = if (Long.MAX_VALUE - total < size) Long.MAX_VALUE else total + size
        }
        if (total <= limitBytes) return emptyList()
        val result = mutableListOf<SegmentRecord>()
        for (record in records.sortedBy { it.createdAtMs }) {
            if (total <= limitBytes) break
            if (record.locked || record.uri in protectedUris) continue
            // Nollstorlek frigör inget; välj den inte för radering.
            if (record.sizeBytes <= 0L) continue
            result += record
            total -= record.sizeBytes.coerceAtLeast(0L)
        }
        return result
    }
}

object SegmentLogic {
    /** Sant när segmentet pågått minst [segmentMinutes] (0 eller negativt = av). */
    fun isSegmentDue(segmentStartElapsedMs: Long, nowElapsedMs: Long, segmentMinutes: Int): Boolean {
        if (segmentMinutes <= 0) return false
        return nowElapsedMs - segmentStartElapsedMs >= segmentMinutes.toLong() * 60_000L
    }
}

/** Projicerar GPS-sampel till punkter i en ruta, med bevarad proportion. */
object RouteProjection {
    data class Point(val x: Float, val y: Float)

    data class Route(
        /** Hela rutten projicerad i rutan. */
        val points: List<Point>,
        /** Index för aktuell position (sista samplet vid eller före tiden), -1 om tom. */
        val currentIndex: Int,
    )

    private const val MIN_SPAN_METERS = 80.0

    fun project(
        samples: List<SpeedCamHudSample>,
        timeMs: Long,
        width: Float,
        height: Float,
        padding: Float,
    ): Route {
        val valid = samples.filter {
            it.latitude.isFinite() && it.longitude.isFinite() &&
                it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0
        }
        if (valid.isEmpty() || !width.isFinite() || !height.isFinite() || !padding.isFinite() ||
            width <= 0f || height <= 0f || padding < 0f) return Route(emptyList(), -1)
        val refLat = valid.first().latitude
        val refLon = valid.first().longitude
        val cosLat = cos(Math.toRadians(refLat)).coerceAtLeast(0.01)
        // Meter relativt första punkten.
        val meters = valid.map { sample ->
            val x = (sample.longitude - refLon) * 111_320.0 * cosLat
            val y = (sample.latitude - refLat) * 111_320.0
            x to y
        }
        var minX = meters.minOf { it.first }
        var maxX = meters.maxOf { it.first }
        var minY = meters.minOf { it.second }
        var maxY = meters.maxOf { it.second }
        // Stillastående/jitter ska inte zooma in absurd; kräv en minimiyta.
        if (maxX - minX < MIN_SPAN_METERS) {
            val mid = (minX + maxX) / 2.0
            minX = mid - MIN_SPAN_METERS / 2.0
            maxX = mid + MIN_SPAN_METERS / 2.0
        }
        if (maxY - minY < MIN_SPAN_METERS) {
            val mid = (minY + maxY) / 2.0
            minY = mid - MIN_SPAN_METERS / 2.0
            maxY = mid + MIN_SPAN_METERS / 2.0
        }
        val innerW = max(1f, width - padding * 2f)
        val innerH = max(1f, height - padding * 2f)
        val scale = minOf(innerW / (maxX - minX), innerH / (maxY - minY))
        val drawnW = (maxX - minX) * scale
        val drawnH = (maxY - minY) * scale
        val offsetX = (width - drawnW) / 2.0
        val offsetY = (height - drawnH) / 2.0
        val points = meters.map { (x, y) ->
            Point(
                x = (offsetX + (x - minX) * scale).toFloat(),
                // Norr uppåt: latitud ökar uppåt på skärmen.
                y = (offsetY + drawnH - (y - minY) * scale).toFloat(),
            )
        }
        var current = 0
        for ((index, sample) in valid.withIndex()) {
            if (sample.elapsedMs <= timeMs) current = index else break
        }
        return Route(points, current)
    }
}

object SpeedLimitLogic {
    const val WARNING_MARGIN_KMH = 5.0
    const val WARNING_COOLDOWN_MS = 15_000L
    const val LIMIT_MAX_AGE_MS = 180_000L

    /**
     * Parsar OSM maxspeed defensivt. Returnerar km/h eller null för okänt.
     * Kända svenska standardvärden hanteras; övriga koder ger null.
     */
    fun parseMaxspeed(raw: String?): Int? {
        val value = raw?.trim()?.lowercase() ?: return null
        if (value.isEmpty()) return null
        when (value) {
            "se:urban" -> return 50
            "se:rural" -> return 70
            "se:motorway" -> return 110
            "none", "walk", "signals", "variable", "no", "default" -> return null
        }
        if (value.contains(':')) return null
        // Negativa värden, intervall ("50-70") och listor ("50;70") är tvetydiga: okänt.
        if (value.startsWith("-") || value.contains(';')) return null
        if (Regex("""\d\s*-\s*\d""").containsMatchIn(value)) return null
        val number = Regex("""\d+(?:[.,]\d+)?""").find(value)?.value
            ?.replace(',', '.')?.toDoubleOrNull() ?: return null
        val kmh = if (value.contains("mph")) number * 1.609344 else number
        val rounded = Math.round(kmh).toInt()
        return rounded.takeIf { it in 5..130 }
    }

    /** Välj gräns bland kandidater: vanligast, vid lika den lägsta (försiktigast). */
    fun chooseLimit(candidates: List<Int>): Int? {
        if (candidates.isEmpty()) return null
        return candidates.groupingBy { it }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })
            .first().key
    }

    fun isOverLimit(speedKmh: Double?, limitKmh: Int?): Boolean {
        if (speedKmh == null || limitKmh == null || !speedKmh.isFinite() || speedKmh < 0.0) return false
        return speedKmh > limitKmh + WARNING_MARGIN_KMH
    }

    fun shouldWarn(
        speedKmh: Double?,
        limitKmh: Int?,
        enabled: Boolean,
        lastWarningElapsedMs: Long,
        nowElapsedMs: Long,
    ): Boolean {
        if (!enabled || !isOverLimit(speedKmh, limitKmh)) return false
        return lastWarningElapsedMs <= 0L || nowElapsedMs - lastWarningElapsedMs >= WARNING_COOLDOWN_MS
    }

    /** En gräns är aktuell bara om den hämtats nyligen och GPS är färsk. */
    fun isLimitFresh(fetchedElapsedMs: Long, nowElapsedMs: Long, gpsFresh: Boolean): Boolean {
        if (!gpsFresh || fetchedElapsedMs <= 0L) return false
        return nowElapsedMs - fetchedElapsedMs in 0..LIMIT_MAX_AGE_MS
    }
}

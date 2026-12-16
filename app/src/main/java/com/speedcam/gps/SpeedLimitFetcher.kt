package com.speedcam.gps

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Hämtar vägens maxspeed från OpenStreetMap/Overpass med cache och
 * återhållsam hämtning: ny hämtning först vid förflyttning eller efter
 * längre tid, aldrig oftare än var 20:e sekund.
 */
class SpeedLimitFetcher(private val onLimit: (limitKmh: Int?, fetchedElapsedMs: Long) -> Unit) {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var lastFetchElapsedMs = 0L
    private var lastFetchLat = 0.0
    private var lastFetchLon = 0.0
    private var hasFetched = false
    @Volatile private var requestGeneration = 0
    @Volatile private var shutdown = false
    // Backoff vid Overpass-fel (v10.43): 20→40→80→120 s i stället
    // för att hamra var 20:e sekund när tjänsten ligger nere.
    @Volatile private var consecutiveFailures = 0
    @Volatile private var lastFailureElapsedMs = 0L

    fun update(latitude: Double, longitude: Double) {
        if (shutdown || !latitude.isFinite() || !longitude.isFinite()) return
        val now = SystemClock.elapsedRealtime()
        val moved = if (hasFetched) distanceMeters(lastFetchLat, lastFetchLon, latitude, longitude) else Double.MAX_VALUE
        val age = if (hasFetched) now - lastFetchElapsedMs else Long.MAX_VALUE
        val shouldFetch = FetchGateLogic.shouldFetch(
            hasFetched = hasFetched,
            ageMs = age,
            movedMeters = moved,
            minIntervalMs = MIN_INTERVAL_MS,
            moveThresholdMeters = MOVE_THRESHOLD_METERS,
            refreshAfterMs = REFRESH_AFTER_MS,
            refreshMoveMeters = 40.0,
        )
        if (!shouldFetch) return
        if (!RoadFetchRetryLogic.shouldRetryNow(
                consecutiveFailures, lastFailureElapsedMs, now)) return
        hasFetched = true
        lastFetchElapsedMs = now
        lastFetchLat = latitude
        lastFetchLon = longitude
        val generation = ++requestGeneration
        worker.execute { fetch(latitude, longitude, generation) }
    }

    private fun fetch(latitude: Double, longitude: Double, generation: Int) {
        val query = "[out:json][timeout:10];way[highway][maxspeed](around:60,$latitude,$longitude);out tags;"
        val endpoints = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
            "https://overpass.private.coffee/api/interpreter",
        )
        var limit: Int? = null
        var answered = false
        for (endpoint in endpoints) {
            if (shutdown || generation != requestGeneration) return
            val attempt = runCatching {
                val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5000
                    readTimeout = 9000
                    doOutput = true
                    setRequestProperty("User-Agent", "SpeedCam-GPS/10.27 (Android speed limit)")
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                }
                try {
                    val body = "data=" + URLEncoder.encode(query, "UTF-8")
                    connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    if (connection.responseCode !in 200..299) error("Overpass HTTP ${connection.responseCode}")
                    val json = connection.inputStream.bufferedReader().use { it.readText() }
                    val elements = JSONObject(json).optJSONArray("elements")
                    val candidates = buildList {
                        if (elements != null) for (i in 0 until elements.length()) {
                            val tags = elements.optJSONObject(i)?.optJSONObject("tags") ?: continue
                            SpeedLimitLogic.parseMaxspeed(tags.optString("maxspeed"))?.let { add(it) }
                            // maxspeed:forward/backward används när riktning saknas i appen:
                            // ta med dem som kandidater, vanligast/lägst vinner.
                            SpeedLimitLogic.parseMaxspeed(tags.optString("maxspeed:forward"))?.let { add(it) }
                            SpeedLimitLogic.parseMaxspeed(tags.optString("maxspeed:backward"))?.let { add(it) }
                        }
                    }
                    SpeedLimitLogic.chooseLimit(candidates)
                } finally {
                    connection.disconnect()
                }
            }
            if (attempt.isSuccess) {
                answered = true
                limit = attempt.getOrNull()
                break
            }
        }
        if (shutdown || generation != requestGeneration) return
        // Vid nätverksfel behålls förra gränsen tills den blir för gammal
        // (ålderskontrollen i UI:t markerar den då som okänd).
        if (answered) {
            consecutiveFailures = 0
            val fetchedAt = SystemClock.elapsedRealtime()
            main.post { if (!shutdown && generation == requestGeneration) onLimit(limit, fetchedAt) }
        } else {
            consecutiveFailures++
            lastFailureElapsedMs = SystemClock.elapsedRealtime()
        }
    }

    fun shutdown() {
        shutdown = true
        requestGeneration++
        worker.shutdownNow()
    }

    private fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dx = (lon2 - lon1) * 111_320.0 * cos(Math.toRadians(lat1))
        val dy = (lat2 - lat1) * 111_320.0
        return sqrt(dx * dx + dy * dy)
    }

    private companion object {
        const val MIN_INTERVAL_MS = 20_000L
        const val MOVE_THRESHOLD_METERS = 150.0
        const val REFRESH_AFTER_MS = 60_000L
    }
}

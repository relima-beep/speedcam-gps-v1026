package com.speedcam.gps

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Hämtar fartkameror från OpenStreetMap/Overpass runt aktuell position,
 * med cache och återhållsam hämtning likt SpeedLimitFetcher: ny hämtning
 * först vid större förflyttning eller efter längre tid, aldrig oftare
 * än var 30:e sekund. Positionen skickas till Overpass vid hämtning.
 */
class SpeedCameraFetcher(
    private val onCameras: (cameras: List<SpeedCamera>, fetchedElapsedMs: Long) -> Unit,
) {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var lastFetchElapsedMs = 0L
    private var lastFetchLat = 0.0
    private var lastFetchLon = 0.0
    private var hasFetched = false
    @Volatile private var requestGeneration = 0
    @Volatile private var shutdown = false

    fun update(latitude: Double, longitude: Double) {
        if (shutdown || !latitude.isFinite() || !longitude.isFinite()) return
        val now = SystemClock.elapsedRealtime()
        val moved = if (hasFetched) {
            SpeedCameraLogic.distanceMeters(lastFetchLat, lastFetchLon, latitude, longitude)
        } else {
            Double.MAX_VALUE
        }
        val age = if (hasFetched) now - lastFetchElapsedMs else Long.MAX_VALUE
        val shouldFetch = FetchGateLogic.shouldFetch(
            hasFetched = hasFetched,
            ageMs = age,
            movedMeters = moved,
            minIntervalMs = MIN_INTERVAL_MS,
            moveThresholdMeters = MOVE_THRESHOLD_METERS,
            refreshAfterMs = REFRESH_AFTER_MS,
            refreshMoveMeters = 100.0,
        )
        if (!shouldFetch) return
        hasFetched = true
        lastFetchElapsedMs = now
        lastFetchLat = latitude
        lastFetchLon = longitude
        val generation = ++requestGeneration
        worker.execute { fetch(latitude, longitude, generation) }
    }

    private fun fetch(latitude: Double, longitude: Double, generation: Int) {
        val query = "[out:json][timeout:15];(" +
            "node[\"highway\"=\"speed_camera\"](around:$RADIUS_METERS,$latitude,$longitude);" +
            "node[\"enforcement\"=\"maxspeed\"](around:$RADIUS_METERS,$latitude,$longitude);" +
            ");out body;"
        val endpoints = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter",
            "https://overpass.private.coffee/api/interpreter",
        )
        var cameras: List<SpeedCamera>? = null
        for (endpoint in endpoints) {
            if (shutdown || generation != requestGeneration) return
            val attempt = runCatching {
                val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 5000
                    readTimeout = 12000
                    doOutput = true
                    setRequestProperty("User-Agent", "SpeedCam-GPS/10.28 (Android speed cameras)")
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                }
                try {
                    val body = "data=" + URLEncoder.encode(query, "UTF-8")
                    connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    if (connection.responseCode !in 200..299) error("Overpass HTTP ${connection.responseCode}")
                    val json = connection.inputStream.bufferedReader().use { it.readText() }
                    val elements = JSONObject(json).optJSONArray("elements")
                    buildList {
                        if (elements != null) for (i in 0 until elements.length()) {
                            val element = elements.optJSONObject(i) ?: continue
                            val tagsJson = element.optJSONObject("tags")
                            val tags = buildMap {
                                if (tagsJson != null) {
                                    val keys = tagsJson.keys()
                                    while (keys.hasNext()) {
                                        val key = keys.next()
                                        put(key, tagsJson.optString(key))
                                    }
                                }
                            }
                            val lat = if (element.has("lat")) element.optDouble("lat") else null
                            val lon = if (element.has("lon")) element.optDouble("lon") else null
                            SpeedCameraLogic.cameraFromTags(
                                element.optLong("id"), lat, lon, tags,
                            )?.let { add(it) }
                        }
                    }.distinctBy { it.id }
                } finally {
                    connection.disconnect()
                }
            }
            if (attempt.isSuccess) {
                cameras = attempt.getOrNull()
                break
            }
        }
        if (shutdown || generation != requestGeneration) return
        // Vid nätverksfel behålls förra listan tills den blir för gammal;
        // ålderskontrollen i UI:t slutar då varna.
        val result = cameras ?: return
        val fetchedAt = SystemClock.elapsedRealtime()
        main.post { if (!shutdown && generation == requestGeneration) onCameras(result, fetchedAt) }
    }

    fun shutdown() {
        shutdown = true
        requestGeneration++
        worker.shutdownNow()
    }

    private companion object {
        const val RADIUS_METERS = 2000
        const val MIN_INTERVAL_MS = 30_000L
        const val MOVE_THRESHOLD_METERS = 800.0
        const val REFRESH_AFTER_MS = 300_000L
    }
}

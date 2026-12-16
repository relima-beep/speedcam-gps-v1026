package com.speedcam.gps

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.View
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Transparent road-only GPS map. Road geometry is fetched from OpenStreetMap's Overpass API. */
class RoadMiniMapView(context: Context) : View(context) {
    private data class Point(val lat: Double, val lon: Double)
    private data class Road(val points: List<Point>, val major: Boolean)

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val roadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAFFFFFFF.toInt()
        textSize = 9f * resources.displayMetrics.density
    }
    @Volatile private var center: Point? = null
    @Volatile private var roads: List<Road> = emptyList()
    private var fetchedFor: Point? = null
    private var lastAttemptAt = 0L
    // Backoff vid Overpass-fel (v10.43), se RoadFetchRetryLogic.
    private var consecutiveFailures = 0
    private var lastFailureAt = 0L
    @Volatile private var requestGeneration = 0
    private var bearingDegrees = 0f
    @Volatile private var mapStatus = LanguageStore.tr(context, "Hämtar vägar…")

    init {
        contentDescription = LanguageStore.tr(context, "GPS-markör och vägar")
        setWillNotDraw(false)
    }

    fun update(latitude: Double, longitude: Double, bearing: Float? = null) {
        val next = Point(latitude, longitude)
        if (bearing != null && bearing.isFinite()) bearingDegrees = (bearing % 360f + 360f) % 360f
        center = next
        val old = fetchedFor
        val now = System.currentTimeMillis()
        val distanceFromFetched = old?.let { distanceMeters(it, next) } ?: Double.MAX_VALUE
        // Do not poll Overpass while stationary. Fetch again after real movement,
        // with a minimum interval so fast driving cannot queue stale requests.
        val shouldFetch = when {
            old == null -> lastAttemptAt == 0L || now - lastAttemptAt >= 30_000L
            distanceFromFetched > 700.0 -> true
            distanceFromFetched > 350.0 && now - lastAttemptAt >= 15_000L -> true
            else -> false
        }
        if (shouldFetch && RoadFetchRetryLogic.shouldRetryNow(
                consecutiveFailures, lastFailureAt, now, baseMs = 30_000L)) {
            lastAttemptAt = now
            val generation = ++requestGeneration
            loadRoads(next, generation)
        }
        postInvalidateOnAnimation()
    }

    private fun loadRoads(point: Point, generation: Int) {
        worker.execute {
            if (generation != requestGeneration) return@execute
            val result = runCatching {
                val spanLat = 0.0045
                val spanLon = spanLat / max(0.2, cos(Math.toRadians(point.lat)))
                val query = "[out:json][timeout:10];way[highway](${point.lat - spanLat},${point.lon - spanLon},${point.lat + spanLat},${point.lon + spanLon});out geom;"
                val endpoints = listOf(
                    "https://overpass-api.de/api/interpreter",
                    "https://overpass.kumi.systems/api/interpreter",
                    "https://overpass.private.coffee/api/interpreter"
                )
                var parsed: List<Road>? = null
                for (endpoint in endpoints) {
                    if (generation != requestGeneration) break
                    val attempt = runCatching {
                        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                            requestMethod = "POST"
                            connectTimeout = 5000
                            readTimeout = 9000
                            doOutput = true
                            setRequestProperty("User-Agent", "SpeedCam-GPS/10.25 (Android road map)")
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
                                    val item = elements.optJSONObject(i) ?: continue
                                    val geometry = item.optJSONArray("geometry") ?: continue
                                    val points = buildList {
                                        for (j in 0 until geometry.length()) {
                                            val node = geometry.optJSONObject(j) ?: continue
                                            add(Point(node.optDouble("lat"), node.optDouble("lon")))
                                        }
                                    }
                                    if (points.size >= 2) {
                                        val type = item.optJSONObject("tags")?.optString("highway").orEmpty()
                                        add(Road(points, type in setOf("motorway", "trunk", "primary", "secondary", "tertiary")))
                                    }
                                }
                            }
                        } finally { connection.disconnect() }
                    }.getOrNull()
                    if (attempt != null) {
                        parsed = attempt
                        if (attempt.isNotEmpty()) break
                    }
                }
                parsed
            }.getOrNull()
            main.post {
                if (generation != requestGeneration) return@post
                if (result != null && result.isNotEmpty()) {
                    consecutiveFailures = 0
                    roads = result
                    fetchedFor = point
                    mapStatus = "© OpenStreetMap"
                } else {
                    if (result == null) {
                        consecutiveFailures++
                        lastFailureAt = System.currentTimeMillis()
                    }
                    if (roads.isEmpty()) {
                        mapStatus = if (result == null)
                            LanguageStore.tr(context, "Vägar kunde inte hämtas – försöker igen")
                        else LanguageStore.tr(context, "Inga vägar hittades")
                    }
                }
                // On failure with existing roads, keep showing the last good map.
                invalidate()
            }
        }
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val focus = center ?: return
        val density = resources.displayMetrics.density
        // Density-independent zoom: about 420 metres across the shorter side.
        val scale = min(width, height) / 420.0
        val cosLat = cos(Math.toRadians(focus.lat))
        val cx = width / 2f
        val cy = height / 2f
        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())

        for (road in roads) {
            val path = Path()
            road.points.forEachIndexed { index, p ->
                val x = cx + ((p.lon - focus.lon) * 111_320.0 * cosLat * scale).toFloat()
                val y = cy - ((p.lat - focus.lat) * 111_320.0 * scale).toFloat()
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            roadPaint.color = 0x77303845
            roadPaint.strokeWidth = if (road.major) 5.2f * density else 3.5f * density
            canvas.drawPath(path, roadPaint)
            roadPaint.color = if (road.major) 0xFFE7EBF1.toInt() else 0xFFB6BEC9.toInt()
            roadPaint.strokeWidth = if (road.major) 2.7f * density else 1.5f * density
            canvas.drawPath(path, roadPaint)
        }

        // Direction marker: a small clean arrow at the current GPS position.
        val arrow = Path().apply {
            moveTo(cx, cy - 11f * density)
            lineTo(cx - 7f * density, cy + 7f * density)
            lineTo(cx, cy + 3f * density)
            lineTo(cx + 7f * density, cy + 7f * density)
            close()
        }
        markerPaint.color = 0xCC11151B.toInt()
        canvas.drawCircle(cx, cy, 8f * density, markerPaint)
        markerPaint.color = 0xFFFFFFFF.toInt()
        canvas.save()
        canvas.rotate(bearingDegrees, cx, cy)
        canvas.drawPath(arrow, markerPaint)
        canvas.restore()
        canvas.drawText(mapStatus, 4f * density, height - 3f * density, labelPaint)
        canvas.restore()
    }

    fun shutdown() {
        requestGeneration++
        worker.shutdownNow()
    }

    private fun distanceMeters(a: Point, b: Point): Double {
        val dx = (b.lon - a.lon) * 111_320.0 * cos(Math.toRadians(a.lat))
        val dy = (b.lat - a.lat) * 111_320.0
        return sqrt(dx * dx + dy * dy)
    }
}

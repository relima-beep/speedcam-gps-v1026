package com.speedcam.gps

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.media3.effect.CanvasOverlay
import androidx.media3.common.OverlaySettings
import androidx.media3.effect.StaticOverlaySettings
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** HUD burned into the export, positioned and scaled using the video frame itself. */
@androidx.media3.common.util.UnstableApi
class RecordedHudOverlay(
    private val samples: List<SpeedCamHudSample>,
    private val roadMap: Bitmap?,
    private val triggerLabel: String = RecordingTrigger.MANUAL.label,
    private val startedWallMs: Long = 0L,
    private val language: AppLanguage = AppLanguage.SWEDISH,
) : CanvasOverlay(true) {
    private val settings = StaticOverlaySettings.Builder()
        .setBackgroundFrameAnchor(0f, 0f)
        .setOverlayFrameAnchor(0f, 0f)
        .setScale(1f, 1f)
        .build()
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC111318.toInt() }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
    }
    private val secondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE3E5E9.toInt()
        typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
    }
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE3E5E9.toInt()
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
    }
    private val mapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val routePanelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A1E26.toInt() }
    private val fullRoutePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val traveledRoutePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4FC3F7.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val positionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF5252.toInt() }
    private val positionRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = settings

    override fun onDraw(canvas: Canvas, presentationTimeUs: Long) {
        val frameWidth = canvas.width.toFloat()
        val frameHeight = canvas.height.toFloat()
        if (frameWidth <= 0f || frameHeight <= 0f) return
        val shortSide = min(frameWidth, frameHeight)
        val margin = max(8f, shortSide * 0.025f)
        val panelWidth = min(frameWidth - margin * 2f, max(frameWidth * 0.72f, shortSide * 1.75f))
        val panelHeight = min(frameHeight * 0.23f, shortSide * 0.52f)
        if (panelWidth <= 0f || panelHeight <= 0f) return

        val left = margin
        val top = frameHeight - margin - panelHeight
        val right = left + panelWidth
        val bottom = top + panelHeight
        val inset = max(5f, shortSide * 0.025f)
        canvas.drawRoundRect(RectF(left, top, right, bottom), panelHeight * 0.12f, panelHeight * 0.12f, backgroundPaint)

        val mapSize = min(panelHeight - inset * 2f, panelWidth * 0.25f)
        val mapRect = RectF(left + inset, top + inset, left + inset + mapSize, top + inset + mapSize)
        drawRoute(canvas, mapRect, presentationTimeUs / 1000L, shortSide)

        val textLeft = mapRect.right + inset * 0.65f
        val availableWidth = right - textLeft - inset
        val sample = HudSampleLookup.sampleAt(samples, presentationTimeUs / 1000L)
        val speed = sample?.takeUnless { it.speedKmh.isNaN() }
            ?.let { String.format(Locale.US, "%.0f km/h", it.speedKmh) } ?: "-- km/h"
        // Ärlig GPS-status även när position saknas helt (t.ex. parkering
        // inomhus): HUD:n bränns alltid in, med GPS SÖKER i stället för tomt.
        val coordinates = sample?.let {
            String.format(Locale.US, "GPS %.4f, %.4f", it.latitude, it.longitude)
        } ?: L10n.translate(language, "GPS SÖKER")
        val gForce = sample?.let { String.format(Locale.US, "G  %.2f", it.gForce) } ?: "G  --"
        val stamp = if (startedWallMs > 0L) {
            val time = java.text.SimpleDateFormat("d MMM HH:mm:ss", Locale.getDefault())
                .format(java.util.Date(startedWallMs + presentationTimeUs / 1000L))
            "$time · ${L10n.translate(language, triggerLabel)}"
        } else {
            triggerLabel
        }

        textPaint.textSize = max(16f, min(80f, shortSide * 0.078f))
        fitText(textPaint, speed, availableWidth, max(14f, shortSide * 0.052f))
        secondaryPaint.textSize = max(10f, min(34f, shortSide * 0.030f))
        fitText(secondaryPaint, coordinates, availableWidth, max(9f, shortSide * 0.023f))
        fitText(secondaryPaint, gForce, availableWidth, max(9f, shortSide * 0.023f))
        fitText(secondaryPaint, stamp, availableWidth, max(9f, shortSide * 0.023f))
        canvas.drawText(speed, textLeft, top + panelHeight * 0.36f, textPaint)
        canvas.drawText(coordinates, textLeft, top + panelHeight * 0.58f, secondaryPaint)
        canvas.drawText(gForce, textLeft, top + panelHeight * 0.76f, secondaryPaint)
        canvas.drawText(stamp, textLeft, top + panelHeight * 0.93f, secondaryPaint)
    }

    /**
     * Ritar rutten från GPS-samplena: hela rutten svagt, den körda delen fram
     * till bildrutans tid starkt, med aktuell position markerad. Ersätter den
     * gamla stillbilden av minikartan så kartan följer körningen.
     */
    private fun drawRoute(canvas: Canvas, rect: RectF, timeMs: Long, shortSide: Float) {
        val radius = rect.height() * 0.10f
        canvas.drawRoundRect(rect, radius, radius, routePanelPaint)
        val padding = max(4f, rect.width() * 0.10f)
        val route = RouteProjection.project(samples, timeMs, rect.width(), rect.height(), padding)
        if (route.points.isEmpty()) {
            fallbackPaint.textSize = max(10f, shortSide * 0.035f)
            canvas.drawText("GPS", rect.centerX(), rect.centerY() + fallbackPaint.textSize * 0.35f, fallbackPaint)
            return
        }
        canvas.save()
        canvas.clipRect(rect)
        canvas.translate(rect.left, rect.top)
        val lineWidth = max(2f, rect.width() * 0.035f)
        if (route.points.size >= 2) {
            fullRoutePaint.strokeWidth = lineWidth
            val fullPath = android.graphics.Path()
            route.points.forEachIndexed { index, point ->
                if (index == 0) fullPath.moveTo(point.x, point.y) else fullPath.lineTo(point.x, point.y)
            }
            canvas.drawPath(fullPath, fullRoutePaint)
            if (route.currentIndex >= 1) {
                traveledRoutePaint.strokeWidth = lineWidth * 1.25f
                val traveledPath = android.graphics.Path()
                for (index in 0..route.currentIndex) {
                    val point = route.points[index]
                    if (index == 0) traveledPath.moveTo(point.x, point.y) else traveledPath.lineTo(point.x, point.y)
                }
                canvas.drawPath(traveledPath, traveledRoutePaint)
            }
        }
        val current = route.points[route.currentIndex.coerceIn(0, route.points.lastIndex)]
        val dotRadius = max(3f, rect.width() * 0.045f)
        canvas.drawCircle(current.x, current.y, dotRadius * 1.5f, positionRingPaint)
        canvas.drawCircle(current.x, current.y, dotRadius, positionPaint)
        canvas.restore()
    }

    private fun fitText(paint: Paint, text: String, maxWidth: Float, minimumSize: Float) {
        if (maxWidth <= 0f) return
        while (paint.measureText(text) > maxWidth && paint.textSize > minimumSize) {
            paint.textSize = max(minimumSize, paint.textSize * 0.92f)
        }
    }

    override fun release() {
        roadMap?.takeUnless { it.isRecycled }?.recycle()
        super.release()
    }
}

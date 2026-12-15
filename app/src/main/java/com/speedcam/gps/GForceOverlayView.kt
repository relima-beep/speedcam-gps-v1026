package com.speedcam.gps

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.View
import kotlin.math.sqrt

/** Compact transparent G-force readout: moving dot plus numeric magnitude. */
class GForceOverlayView(context: Context) : View(context), SensorEventListener {
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor = sensors.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        textSize = 12f * resources.displayMetrics.density
        setShadowLayer(3f * resources.displayMetrics.density, 0f, 1f * resources.displayMetrics.density, 0xCC000000.toInt())
    }
    private var lateralG = 0f
    private var forwardG = 0f
    private var magnitudeG = 0f
    val currentMagnitudeG: Float get() = magnitudeG

    /** Sant om telefonen har linjär accelerationssensor alls. */
    val hasSensor: Boolean get() = sensor != null

    // Toppen mellan GPS-sampel, så ryck inte missas i telemetrin (v10.36).
    private val peakTracker = PeakTracker()

    /** Högsta G sedan förra avläsningen; börjar om från aktuellt värde. */
    fun consumePeakG(): Float = peakTracker.consumePeak()

    init {
        contentDescription = "G-kraft"
        setWillNotDraw(false)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        sensor?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    override fun onDetachedFromWindow() {
        sensors.unregisterListener(this)
        super.onDetachedFromWindow()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_LINEAR_ACCELERATION || event.values.size < 2) return
        val factor = 1f / SensorManager.GRAVITY_EARTH
        lateralG = event.values[0] * factor
        forwardG = event.values[1] * factor
        magnitudeG = sqrt(lateralG * lateralG + forwardG * forwardG)
        peakTracker.offer(magnitudeG)
        postInvalidateOnAnimation()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val centerX = width / 2f
        val centerY = height * 0.39f
        val travel = 17f * density
        val offsetX = (lateralG / 0.75f).coerceIn(-1f, 1f) * travel
        val offsetY = (-forwardG / 0.75f).coerceIn(-1f, 1f) * travel
        canvas.drawCircle(centerX + offsetX, centerY + offsetY, 4.5f * density, dotPaint)
        canvas.drawText(String.format(java.util.Locale.US, "%.2f G", magnitudeG), centerX, height - 3f * density, textPaint)
    }
}

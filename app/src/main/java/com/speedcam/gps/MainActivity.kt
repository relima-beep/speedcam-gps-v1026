package com.speedcam.gps

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.app.AlertDialog
import android.widget.EditText
import android.widget.Toast
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.core.ConcurrentCamera
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import android.util.Rational
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Recorder
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.camera.core.Preview
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import java.util.Locale

/** MVP: rear-camera video + microphone + live GPS HUD. Does not request audio focus. */
class MainActivity : ComponentActivity(), SensorEventListener {
    private data class CameraLens(
        val cameraId: String,
        val logicalCameraId: String,
        val facing: Int,
        val physical: Boolean,
        val label: String,
        val focalEquivalentMm: Float,
    )

    private lateinit var previewView: PreviewView
    private lateinit var selfiePreview: PreviewView
    private lateinit var pipFrame: FrameLayout
    private lateinit var miniMap: RoadMiniMapView
    private lateinit var gForceView: GForceOverlayView
    private lateinit var cameraModeButton: Button
    private lateinit var lensButton: Button
    private var cameraLenses: List<CameraLens> = emptyList()
    private var selectedCameraId: String? = null
    private var selectedLensFacing = CameraSelector.LENS_FACING_BACK
    private var selectedLensPhysical = false
    private var frontCapture: VideoCapture<Recorder>? = null
    private var frontRecording: Recording? = null
    private var dualEnabled = true
    private var concurrentSupported = false
    private lateinit var speedText: TextView
    private lateinit var speedSubtitle: TextView
    private lateinit var effectTint: View
    private lateinit var frameText: TextView
    private lateinit var stickerText: TextView
    private var currentKmh: Double? = null
    private var lastLocationElapsedMs = 0L
    private val gpsStatusHandler = Handler(Looper.getMainLooper())
    private val gpsStatusTicker = object : Runnable {
        override fun run() {
            updateHud()
            gpsStatusHandler.postDelayed(this, 1_000L)
        }
    }
    private lateinit var statusText: TextView
    private lateinit var blackScreenOverlay: View
    private var blackScreenEnabled = false
    private var savedScreenBrightness = -1f
    private var savedSystemUiVisibility = 0
    private val incidentHandler = Handler(Looper.getMainLooper())
    private val sensorManager by lazy { getSystemService(SENSOR_SERVICE) as SensorManager }
    private var lastAccelerationMagnitude = 9.8f
    private var freeFallTimestamp = 0L
    private var lastIncidentTimestamp = 0L
    private var incidentCandidateTimestamp = 0L
    private var incidentStopAt = 0L
    private var incidentCountdown: Runnable? = null
    // Dashcam-session: segment, loop och incidentlås (v10.27).
    private val segmentStore by lazy { SegmentStore(applicationContext) }
    private val segmentHandler = Handler(Looper.getMainLooper())
    private var segmentTimer: Runnable? = null
    private var sessionActive = false
    private var segmentIndex = 0
    private var sessionSegmentMinutes = 3
    private var sessionLoopLimitBytes = 10L * 1024 * 1024 * 1024
    private var restartAfterFinalize = false
    private var currentSegmentLocked = false
    private var previousSegmentUri: android.net.Uri? = null
    // Hastighetsgräns med varning (v10.27).
    private lateinit var speedLimitText: TextView
    private var currentSpeedLimitKmh: Int? = null
    private var speedLimitFetchedElapsedMs = 0L
    private var lastSpeedWarningElapsedMs = 0L
    private var toneGenerator: ToneGenerator? = null
    private val speedLimitFetcher by lazy {
        SpeedLimitFetcher { limit, fetchedAt ->
            currentSpeedLimitKmh = limit
            speedLimitFetchedElapsedMs = fetchedAt
            updateHud()
        }
    }
    private lateinit var recordButton: Button
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private val locationClient by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private val locationSamples = mutableListOf<String>()
    private val hudSamples = mutableListOf<SpeedCamHudSample>()
    private var lastVideoUri: android.net.Uri? = null
    private var startElapsed = 0L
    private val stabilizer by lazy { StabilizedVideoExporter(applicationContext) }
     private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            val kmh = if (loc.hasSpeed()) (loc.speed * 3.6).coerceAtLeast(0.0) else null
            currentKmh = kmh
            lastLocationElapsedMs = SystemClock.elapsedRealtime()
            speedLimitFetcher.update(loc.latitude, loc.longitude)
            maybeWarnSpeed(kmh)
            updateHud()
            if (::miniMap.isInitialized) miniMap.update(loc.latitude, loc.longitude, if (loc.hasBearing()) loc.bearing else null)
            if (recording != null) {
                 val elapsed = SystemClock.elapsedRealtime() - startElapsed
                val speedField = kmh?.let { String.format(Locale.US, "%.2f", it) } ?: ""
                locationSamples.add("$elapsed,${loc.time},${loc.latitude},${loc.longitude},$speedField,${loc.accuracy}")
                val g = if (::gForceView.isInitialized) gForceView.currentMagnitudeG else 0f
                hudSamples.add(SpeedCamHudSample(elapsed, loc.latitude, loc.longitude, kmh ?: Double.NaN, g))
            }
        }
    }
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.CAMERA] == true) bindCamera()
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true || granted[Manifest.permission.ACCESS_COARSE_LOCATION] == true) startLocation()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.rgb(12, 13, 17)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        selfiePreview = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            clipToOutline = true
            background = rounded(Color.TRANSPARENT, dp(16).toFloat())
        }
        speedText = TextView(this).apply {
            text = "--"
            textSize = 34f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            letterSpacing = -0.04f
        }
        statusText = TextView(this).apply {
            text = "Kamera startar…"
            textSize = 10f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = dp(148)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(Color.parseColor("#CC17191F"), dp(24).toFloat())
        }
        recordButton = Button(this).apply {
            text = "STARTA INSPELNING"
            textSize = 14f
            letterSpacing = 0.06f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(18), 0, dp(18), 0)
            stateListAnimator = null
            background = rounded(Color.parseColor("#D8323F"), dp(18).toFloat())
            elevation = dp(3).toFloat()
            setOnClickListener { if (sessionActive || recording != null) stopRecording() else startRecording() }
        }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))

        effectTint = View(this).apply { isClickable = false }
        root.addView(effectTint, FrameLayout.LayoutParams(-1, -1))

        // Soft edge shading keeps the camera readable without covering the live picture.
        val shade = View(this).apply {
            isClickable = false
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x99090A0E.toInt(), 0x00090A0E, 0x00090A0E, 0xE6090A0E.toInt())
            )
        }
        root.addView(shade, FrameLayout.LayoutParams(-1, -1))

        frameText = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f; setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.08f; setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        root.addView(frameText, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(18); topMargin = dp(62)
        })
        stickerText = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 22f; setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        root.addView(stickerText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END))

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(TextView(this).apply {
            text = "SPEEDCAM"
            textSize = 19f
            letterSpacing = 0.12f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        })
        brand.addView(TextView(this).apply {
            text = "GPS CAMERA"
            textSize = 9f
            letterSpacing = 0.22f
            setTextColor(Color.parseColor("#B9BBC2"))
        })
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(statusText)
        root.addView(header, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = dp(31) })

        val speedCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(7), dp(16), dp(8))
            background = rounded(Color.parseColor("#B313151B"), dp(22).toFloat(), Color.parseColor("#55FFFFFF"), dp(1))
            elevation = dp(4).toFloat()
        }
        speedCard.addView(speedText)
        speedSubtitle = TextView(this).apply {
            text = "KM/H  ·  GPS SÖKER"
            textSize = 10f
            letterSpacing = 0.17f
            setTextColor(Color.parseColor("#D2D3D8"))
            gravity = Gravity.CENTER
        }
        speedCard.addView(speedSubtitle)
        root.addView(speedCard, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(100)
        })

        // Hastighetsgräns som rund skylt uppe till vänster; "--" när okänd/gammal.
        speedLimitText = TextView(this).apply {
            text = "--"
            textSize = 19f
            setTextColor(Color.BLACK)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke(dp(5), Color.parseColor("#D8323F"))
            }
            contentDescription = "Hastighetsgräns"
        }
        root.addView(speedLimitText, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.TOP or Gravity.START).apply {
            topMargin = dp(100); leftMargin = dp(16)
        })

        pipFrame = FrameLayout(this).apply {
            background = rounded(Color.TRANSPARENT, dp(16).toFloat())
            clipToOutline = true
        }
        pipFrame.addView(selfiePreview, FrameLayout.LayoutParams(-1, -1))
        pipFrame.visibility = View.GONE
        root.addView(pipFrame, FrameLayout.LayoutParams(dp(104), dp(142), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(103); rightMargin = dp(16)
        })

        cameraModeButton = Button(this).apply {
            text = if (dualEnabled) "DUBBEL PÅ" else "DUBBEL AV"
            isAllCaps = false
            setOnClickListener { if (recording == null) { dualEnabled = !dualEnabled; bindCamera() } }
        }
        lensButton = Button(this).apply {
            text = "LINS"
            isAllCaps = false
            setOnClickListener { showCameraLensPicker() }
        }
        styleUtilityButton(cameraModeButton)
        styleUtilityButton(lensButton)
        val recentVideosButton = Button(this).apply {
            text = "FILMER"
            isAllCaps = false
            setOnClickListener { showRecentVideos() }
        }
        styleUtilityButton(recentVideosButton)
        val settingsButton = Button(this).apply {
            text = "⚙  INSTÄLLNINGAR"
            isAllCaps = false
            setOnClickListener { showSettingsMenu() }
        }
        styleUtilityButton(settingsButton)

        val quickControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        quickControls.addView(lensButton, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) })
        quickControls.addView(cameraModeButton, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) })
        quickControls.addView(recentVideosButton, LinearLayout.LayoutParams(0, dp(42), 1f))

        val bottomPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(15), dp(16), dp(14))
            background = rounded(Color.parseColor("#F0111319"), dp(24).toFloat(), Color.parseColor("#33FFFFFF"), dp(1))
            elevation = dp(8).toFloat()
        }
        bottomPanel.addView(quickControls, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        bottomPanel.addView(settingsButton, LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(10) })
        bottomPanel.addView(recordButton, LinearLayout.LayoutParams(-1, dp(54)))
        root.addView(bottomPanel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(18)
        })

        miniMap = RoadMiniMapView(this)
        gForceView = GForceOverlayView(this)
        root.addView(miniMap, FrameLayout.LayoutParams(dp(118), dp(118), Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = dp(14); bottomMargin = dp(205)
        })
        root.addView(gForceView, FrameLayout.LayoutParams(dp(80), dp(80), Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = dp(18); bottomMargin = dp(224)
        })

        blackScreenOverlay = View(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isClickable = true
            contentDescription = "Tryck för att visa SpeedCam igen"
            setOnClickListener { restoreCameraScreen() }
        }
        root.addView(blackScreenOverlay, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        updateHud()
        gpsStatusHandler.removeCallbacks(gpsStatusTicker)
        gpsStatusHandler.postDelayed(gpsStatusTicker, 1_000L)
        permissionLauncher.launch(arrayOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ))
    }

    private fun setRecordingUi(active: Boolean) {
        recordButton.text = if (active) "STOPPA INSPELNING" else "STARTA INSPELNING"
        recordButton.background = rounded(
            Color.parseColor(if (active) "#8D2431" else "#D8323F"),
            dp(18).toFloat()
        )
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Float, strokeColor: Int = Color.TRANSPARENT, strokeWidth: Int = 0): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius
            if (strokeWidth > 0) setStroke(strokeWidth, strokeColor)
        }

    private fun styleUtilityButton(button: Button) {
        button.textSize = 10f
        button.letterSpacing = 0.02f
        button.setTextColor(Color.WHITE)
        button.setTypeface(button.typeface, Typeface.BOLD)
        button.setPadding(dp(6), 0, dp(6), 0)
        button.stateListAnimator = null
        button.background = rounded(Color.parseColor("#D91C1F27"), dp(13).toFloat(), Color.parseColor("#303F424B"), dp(1))
    }

    private fun showSettingsMenu() {
        val options = arrayOf(
            "Videokvalitet och filstorlek",
            "Digital stabilisering för inspelning",
            "Originalvideo och HUD-export",
            "Dashcam: segment, loop och hastighetsvarning",
            "Välj kamera och lins",
            "Senaste filmerna",
            "Dela senaste video",
            "Livestream-inställningar",
            "Svart skärm under inspelning"
        )
        AlertDialog.Builder(this).setTitle("Inställningar")
            .setItems(options) { _, index -> when (index) {
                0 -> showVideoQualitySettings()
                1 -> RecordingStabilizer.showSettings(this)
                2 -> showExportSettings()
                3 -> showDashcamSettings()
                4 -> showCameraLensPicker()
                5 -> showRecentVideos()
                6 -> shareLatestVideo()
                7 -> showLiveSettings()
                8 -> toggleBlackScreen()
            } }.setNegativeButton("Stäng", null).show()
    }

    private fun showExportSettings() {
        val prefs = videoPrefs()
        val keepOriginal = android.widget.CheckBox(this).apply {
            text = "Behåll originalvideo efter export"
            isChecked = prefs.getBoolean("keep_original", true)
            textSize = 16f
        }
        val burnHud = android.widget.CheckBox(this).apply {
            text = "Bränn in GPS-HUD i exporterad video"
            isChecked = prefs.getBoolean("burn_hud", true)
            textSize = 16f
        }
        val note = TextView(this).apply {
            text = "Originalet tas bara bort om du stänger av det första valet och exporten har lyckats och verifierats. " +
                "Om både HUD och stabilisering är av kodas videon inte om alls."
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(12), 0, 0)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
            addView(keepOriginal)
            addView(burnHud)
            addView(note)
        }
        AlertDialog.Builder(this)
            .setTitle("Originalvideo och HUD-export")
            .setView(layout)
            .setNegativeButton("Avbryt", null)
            .setPositiveButton("Spara") { _, _ ->
                prefs.edit()
                    .putBoolean("keep_original", keepOriginal.isChecked)
                    .putBoolean("burn_hud", burnHud.isChecked)
                    .apply()
                Toast.makeText(this, "Exportinställningar sparade", Toast.LENGTH_SHORT).show()
            }
            .show()
    }


    private fun showDashcamSettings() {
        val prefs = videoPrefs()
        val segmentChoices = listOf(0, 1, 3, 5)
        val segmentLabels = arrayOf("Av (en lång film)", "1 minut", "3 minuter", "5 minuter")
        val loopChoices = listOf(2, 5, 10, 20)
        val loopLabels = arrayOf("2 GB", "5 GB", "10 GB", "20 GB")
        val segmentSpinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, segmentLabels)
            setSelection(segmentChoices.indexOf(prefs.getInt("segment_minutes", 3)).coerceAtLeast(0))
        }
        val loopSpinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, loopLabels)
            setSelection(loopChoices.indexOf(prefs.getInt("loop_limit_gb", 10)).coerceAtLeast(0))
        }
        val warningCheck = android.widget.CheckBox(this).apply {
            text = "Varna vid hastighetsöverträdelse (ljud + färg)"
            isChecked = prefs.getBoolean("speed_warning", true)
            textSize = 16f
        }
        val note = TextView(this).apply {
            text = "Segment spelas in i följd utan avbrott i sessionen. När loop-gränsen nås " +
                "raderas äldsta olåsta segment som appen själv spelat in. Segment vid ett " +
                "kraftigt ryck låses och raderas aldrig automatiskt. Hastighetsgränsen " +
                "hämtas från OpenStreetMap och kan saknas eller vara fel på vissa vägar."
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(12), 0, 0)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
            addView(TextView(this@MainActivity).apply { text = "Segmentlängd" })
            addView(segmentSpinner)
            addView(TextView(this@MainActivity).apply { text = "Loop-gräns för inspelningar" })
            addView(loopSpinner)
            addView(warningCheck)
            addView(note)
        }
        AlertDialog.Builder(this)
            .setTitle("Dashcam: segment, loop och hastighetsvarning")
            .setView(layout)
            .setNegativeButton("Avbryt", null)
            .setPositiveButton("Spara") { _, _ ->
                prefs.edit()
                    .putInt("segment_minutes", segmentChoices[segmentSpinner.selectedItemPosition])
                    .putInt("loop_limit_gb", loopChoices[loopSpinner.selectedItemPosition])
                    .putBoolean("speed_warning", warningCheck.isChecked)
                    .apply()
                Toast.makeText(this, "Dashcam-inställningar sparade", Toast.LENGTH_SHORT).show()
                updateHud()
            }
            .show()
    }

    /** Diskret ljudsignal vid överfart, med cooldown så det inte piper konstant. */
    private fun maybeWarnSpeed(kmh: Double?) {
        val now = SystemClock.elapsedRealtime()
        val gpsFresh = GpsStatusLogic.state(lastLocationElapsedMs, now, kmh != null) == GpsStatusLogic.State.LIVE
        val limit = currentSpeedLimitKmh.takeIf {
            SpeedLimitLogic.isLimitFresh(speedLimitFetchedElapsedMs, now, gpsFresh)
        }
        val enabled = videoPrefs().getBoolean("speed_warning", true)
        if (SpeedLimitLogic.shouldWarn(kmh, limit, enabled, lastSpeedWarningElapsedMs, now)) {
            lastSpeedWarningElapsedMs = now
            runCatching {
                val tone = toneGenerator ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 60)
                    .also { toneGenerator = it }
                tone.startTone(ToneGenerator.TONE_PROP_BEEP, 250)
            }
        }
    }

    /** Live camera HUD without decorative filters, stickers, or frame overlays. */
    private fun updateHud() {
        if (!::speedText.isInitialized || !::effectTint.isInitialized || !::speedSubtitle.isInitialized) return
        effectTint.setBackgroundColor(Color.TRANSPARENT)
        frameText.visibility = View.GONE
        stickerText.visibility = View.GONE
        speedText.visibility = View.VISIBLE
        val gpsState = GpsStatusLogic.state(
            lastLocationElapsedMs,
            SystemClock.elapsedRealtime(),
            currentKmh != null
        )
        speedText.text = if (gpsState == GpsStatusLogic.State.LIVE && currentKmh != null) {
            String.format(Locale.getDefault(), "%.0f km/h", currentKmh)
        } else {
            "-- km/h"
        }
        speedSubtitle.text = when (gpsState) {
            GpsStatusLogic.State.SEARCHING -> "KM/H  ·  GPS SÖKER"
            GpsStatusLogic.State.STALE -> "KM/H  ·  GPS GAMMAL"
            GpsStatusLogic.State.NO_SPEED -> "KM/H  ·  GPS UTAN HASTIGHET"
            GpsStatusLogic.State.LIVE -> "KM/H  ·  LIVE GPS"
        }
        speedText.setTypeface(null, Typeface.BOLD)
        val now = SystemClock.elapsedRealtime()
        val limitFresh = SpeedLimitLogic.isLimitFresh(
            speedLimitFetchedElapsedMs, now, gpsState == GpsStatusLogic.State.LIVE
        )
        val limit = currentSpeedLimitKmh.takeIf { limitFresh }
        if (::speedLimitText.isInitialized) {
            speedLimitText.text = limit?.toString() ?: "--"
        }
        val overLimit = videoPrefs().getBoolean("speed_warning", true) &&
            SpeedLimitLogic.isOverLimit(currentKmh, limit)
        speedText.setTextColor(if (overLimit) Color.parseColor("#FF5252") else Color.WHITE)
    }
    private fun makeVideoCapture(cameraInfo: androidx.camera.core.CameraInfo): Pair<Preview, VideoCapture<Recorder>> {
        val camera2Info = Camera2CameraInfo.from(cameraInfo)
        val videoModes = camera2Info.getCameraCharacteristic(
            CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES
        ) ?: intArrayOf()
        val opticalModes = camera2Info.getCameraCharacteristic(
            CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION
        ) ?: intArrayOf()
        val previewBuilder = Preview.Builder()
        val selectedQuality = if (videoPrefs().getString("recording_quality", "fhd") == "hd") Quality.HD else Quality.FHD
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(selectedQuality, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
            .build()
        val videoBuilder = VideoCapture.Builder(recorder)
        val previewInterop = Camera2Interop.Extender(previewBuilder)
        val videoInterop = Camera2Interop.Extender(videoBuilder)
        if (videoModes.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)) {
            previewInterop.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
            videoInterop.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        }
        if (opticalModes.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)) {
            previewInterop.setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
            videoInterop.setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        }
        return previewBuilder.build() to videoBuilder.build()
    }

    private fun discoverCameraLenses(): List<CameraLens> {
        val manager = getSystemService(CAMERA_SERVICE) as CameraManager
        val candidates = mutableListOf<CameraLens>()
        val seen = mutableSetOf<Pair<Int, String>>()

        for (id in manager.cameraIdList) {
            val characteristics = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val facing = when (characteristics.get(CameraCharacteristics.LENS_FACING)) {
                CameraCharacteristics.LENS_FACING_BACK -> CameraSelector.LENS_FACING_BACK
                CameraCharacteristics.LENS_FACING_FRONT -> CameraSelector.LENS_FACING_FRONT
                else -> continue
            }
            val physicalIds = characteristics.physicalCameraIds
            if (physicalIds.isNotEmpty()) {
                physicalIds.forEach { physicalId ->
                    if (!seen.add(facing to physicalId)) return@forEach
                    val physical = runCatching { manager.getCameraCharacteristics(physicalId) }.getOrNull()
                    val focal = physical?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.maxOrNull() ?: 0f
                    val sensorWidth = physical?.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: 0f
                    val equivalent = if (sensorWidth > 0f) focal * 36f / sensorWidth else focal
                    candidates += CameraLens(physicalId, id, facing, true, "", equivalent)
                }
            } else if (seen.add(facing to id)) {
                val focal = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.maxOrNull() ?: 0f
                val sensorWidth = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: 0f
                val equivalent = if (sensorWidth > 0f) focal * 36f / sensorWidth else focal
                candidates += CameraLens(id, id, facing, false, "", equivalent)
            }
        }

        return candidates.groupBy { it.facing }.flatMap { (facing, group) ->
            val sorted = group.sortedWith(compareBy<CameraLens> { it.focalEquivalentMm }.thenBy { it.cameraId })
            sorted.mapIndexed { index, lens ->
                val label = if (facing == CameraSelector.LENS_FACING_FRONT) {
                    if (sorted.size > 1) "Framkamera ${index + 1}" else "Framkamera"
                } else {
                    when {
                        lens.focalEquivalentMm > 0f && lens.focalEquivalentMm < 22f -> "Ultravidvinkel"
                        lens.focalEquivalentMm >= 45f -> "Tele"
                        sorted.size > 1 -> "Huvudkamera"
                        else -> "Bakre kamera"
                    }.let { name ->
                        if (lens.focalEquivalentMm > 0f) "$name · ${lens.focalEquivalentMm.toInt()} mm ekv." else name
                    }
                }
                lens.copy(label = label)
            }
        }
    }

    private fun selectorFor(lens: CameraLens): CameraSelector {
        val builder = CameraSelector.Builder().requireLensFacing(lens.facing)
        if (lens.physical) {
            builder.addCameraFilter { infos ->
                infos.filter { Camera2CameraInfo.from(it).cameraId == lens.logicalCameraId }
            }.setPhysicalCameraId(lens.cameraId)
        } else {
            builder.addCameraFilter { infos ->
                infos.filter { Camera2CameraInfo.from(it).cameraId == lens.cameraId }
            }
        }
        return builder.build()
    }

    private fun showCameraLensPicker() {
        if (recording != null) {
            Toast.makeText(this, "Stoppa inspelningen innan du byter kamera", Toast.LENGTH_SHORT).show()
            return
        }
        if (cameraLenses.isEmpty()) {
            Toast.makeText(this, "Telefonens kameror har inte lästs in ännu", Toast.LENGTH_SHORT).show()
            return
        }
        val selected = cameraLenses.indexOfFirst {
            it.cameraId == selectedCameraId && it.facing == selectedLensFacing && it.physical == selectedLensPhysical
        }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Välj kamera eller lins")
            .setSingleChoiceItems(cameraLenses.map { it.label }.toTypedArray(), selected) { dialog, index ->
                val lens = cameraLenses[index]
                selectedCameraId = lens.cameraId
                selectedLensFacing = lens.facing
                selectedLensPhysical = lens.physical
                getSharedPreferences("speedcam_camera", MODE_PRIVATE).edit()
                    .putString("camera_id", lens.cameraId)
                    .putInt("lens_facing", lens.facing)
                    .putBoolean("is_physical", lens.physical)
                    .apply()
                lensButton.text = "LINS"
                dialog.dismiss()
                bindCamera()
            }
            .setNegativeButton("Stäng", null)
            .show()
    }

    private fun videoPrefs() = getSharedPreferences("video_settings", MODE_PRIVATE)

    private fun showVideoQualitySettings() {
        val isHd = videoPrefs().getString("recording_quality", "fhd") == "hd"
        val useHevc = videoPrefs().getBoolean("use_hevc", true)
        val choices = arrayOf(
            "720p + H.265 – minsta fil",
            "1080p + H.265 – mindre fil",
            "1080p + H.264 – bredare kompatibilitet"
        )
        val dialogNote = TextView(this).apply {
            text = "H.265 kodar om videon efter inspelning. Originalet behålls som standard; ändra under Originalvideo och HUD-export om du vill ersätta det."
            setPadding(dp(24), dp(4), dp(24), dp(8))
            setTextColor(Color.DKGRAY)
            textSize = 12f
        }
        val selected = when {
            isHd -> 0
            useHevc -> 1
            else -> 2
        }
        AlertDialog.Builder(this)
            .setTitle("Videokvalitet och encoder")
            .setView(dialogNote)
            .setSingleChoiceItems(choices, selected) { dialog, choice ->
                videoPrefs().edit()
                    .putString("recording_quality", if (choice == 0) "hd" else "fhd")
                    .putBoolean("use_hevc", choice != 2)
                    .apply()
                dialog.dismiss()
                if (recording == null) bindCamera()
                Toast.makeText(this, choices[choice], Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Stäng", null)
            .show()
    }

    private fun bindCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                if (recording != null) return@addListener
                provider.unbindAll()
                cameraLenses = discoverCameraLenses()
                if (cameraLenses.isEmpty()) throw IllegalStateException("Telefonen visar inga tillgängliga kameror")
                val prefs = getSharedPreferences("speedcam_camera", MODE_PRIVATE)
                val savedId = prefs.getString("camera_id", null)
                val savedFacing = prefs.getInt("lens_facing", CameraSelector.LENS_FACING_BACK)
                val savedPhysical = prefs.getBoolean("is_physical", false)
                val selected = cameraLenses.firstOrNull {
                    it.cameraId == savedId && it.facing == savedFacing && it.physical == savedPhysical
                } ?: cameraLenses.firstOrNull {
                    it.facing == CameraSelector.LENS_FACING_BACK && it.label.startsWith("Huvudkamera")
                } ?: cameraLenses.firstOrNull { it.facing == CameraSelector.LENS_FACING_BACK } ?: cameraLenses.first()
                selectedCameraId = selected.cameraId
                selectedLensFacing = selected.facing
                selectedLensPhysical = selected.physical
                lensButton.text = "Kamera: ${selected.label}"
                val selectedSelector = selectorFor(selected)
                val selectedInfo = provider.availableCameraInfos.firstOrNull {
                    selectedSelector.filter(listOf(it)).isNotEmpty()
                } ?: throw IllegalStateException("${selected.label} saknas i CameraX")
                val (mainPreview, mainVideo) = makeVideoCapture(selectedInfo)
                mainPreview.surfaceProvider = previewView.surfaceProvider
                videoCapture = mainVideo
                frontCapture = null
                selfiePreview.visibility = android.view.View.GONE
                pipFrame.visibility = View.GONE
                val selectedIsBack = selected.facing == CameraSelector.LENS_FACING_BACK
                concurrentSupported = selectedIsBack && provider.availableConcurrentCameraInfos.any { cameraList ->
                    cameraList.any { selectedSelector.filter(listOf(it)).isNotEmpty() } &&
                        cameraList.any { CameraSelector.DEFAULT_FRONT_CAMERA.filter(listOf(it)).isNotEmpty() }
                }
                if (selectedIsBack && dualEnabled && concurrentSupported) {
                    try {
                        val frontInfo = provider.availableCameraInfos.first {
                            CameraSelector.DEFAULT_FRONT_CAMERA.filter(listOf(it)).isNotEmpty()
                        }
                        val (frontPreview, frontVideo) = makeVideoCapture(frontInfo)
                        frontPreview.surfaceProvider = selfiePreview.surfaceProvider
                        val rearConfig = ConcurrentCamera.SingleCameraConfig(
                            selectedSelector,
                            UseCaseGroup.Builder().addUseCase(mainPreview).addUseCase(mainVideo).build(),
                            this
                        )
                        val frontConfig = ConcurrentCamera.SingleCameraConfig(
                            CameraSelector.DEFAULT_FRONT_CAMERA,
                            UseCaseGroup.Builder().addUseCase(frontPreview).addUseCase(frontVideo).build(),
                            this
                        )
                        provider.bindToLifecycle(listOf(rearConfig, frontConfig))
                        frontCapture = frontVideo
                        selfiePreview.visibility = android.view.View.VISIBLE
                        pipFrame.visibility = View.VISIBLE
                        statusText.text = "DUBBEL PÅ · GPS KLAR"
                    } catch (dualError: Exception) {
                        provider.unbindAll()
                        provider.bindToLifecycle(this, selectedSelector, mainPreview, mainVideo)
                        statusText.text = "ENKELKAMERA · GPS KLAR"
                    }
                } else {
                    provider.bindToLifecycle(this, selectedSelector, mainPreview, mainVideo)
                    statusText.text = if (selectedIsBack && dualEnabled) {
                        "DUBBEL EJ STÖDD"
                    } else {
                        "KAMERA KLAR"
                    }
                }
                cameraModeButton.text = if (frontCapture != null) "DUBBEL PÅ" else "DUBBEL AV"
            } catch (e: Exception) { statusText.text = "Kamerafel: ${e.message}" }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStart() {
        super.onStart()
        gpsStatusHandler.removeCallbacks(gpsStatusTicker)
        gpsStatusHandler.postDelayed(gpsStatusTicker, 1_000L)
        startLocation()
    }

    override fun onStop() {
        gpsStatusHandler.removeCallbacks(gpsStatusTicker)
        // Do not keep GPS running in the background unless a recording is active.
        if (recording == null) locationClient.removeLocationUpdates(callback)
        super.onStop()
    }

    private fun startLocation() {
        if (recording == null &&
            !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val intervalMs = if (recording != null) 1_000L else 2_000L
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
            .setMinUpdateIntervalMillis(intervalMs / 2)
            .build()
        locationClient.removeLocationUpdates(callback)
        locationClient.requestLocationUpdates(request, callback, mainLooper)
    }

    private fun isReadableNonEmpty(uri: android.net.Uri): Boolean = runCatching {
        contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length > 0L } == true
    }.getOrDefault(false)

    private fun startRecording() {
        if (sessionActive || recording != null) return
        sessionSegmentMinutes = videoPrefs().getInt("segment_minutes", 3)
        sessionLoopLimitBytes = videoPrefs().getInt("loop_limit_gb", 10).toLong() * 1024L * 1024L * 1024L
        sessionActive = true
        segmentIndex = 0
        previousSegmentUri = null
        restartAfterFinalize = false
        startSegment()
    }

    /** Startar ett segment (bak + eventuell front). Anropas även automatiskt vid segmentbyte. */
    private fun startSegment() {
        val capture = videoCapture ?: run { sessionActive = false; return }
        val stabilization = RecordingStabilizer.get(this)
        val burnHud = videoPrefs().getBoolean("burn_hud", true)
        val keepOriginal = videoPrefs().getBoolean("keep_original", true)
        segmentIndex++
        currentSegmentLocked = false
        val values = ContentValues().apply { put(MediaStore.Video.Media.DISPLAY_NAME, "SpeedCam_${System.currentTimeMillis()}.mp4"); put(MediaStore.Video.Media.MIME_TYPE, "video/mp4"); put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SpeedCamGPS") }
        val options = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(values).build()
        var pending = capture.output.prepareRecording(this, options)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) pending = pending.withAudioEnabled()
        locationSamples.clear()
        hudSamples.clear()
        locationSamples.add("elapsed_ms,utc_ms,latitude,longitude,speed_kmh,accuracy_m")
        startElapsed = SystemClock.elapsedRealtime()
        startFrontSegment(stabilization)
        recording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    setRecordingUi(true)
                    startLocation()
                    statusText.text = if (sessionSegmentMinutes > 0) "● REC · SEGMENT $segmentIndex" else "● REC"
                    sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                        sensorManager.registerListener(this@MainActivity, it, SensorManager.SENSOR_DELAY_GAME)
                    }
                    scheduleSegmentRoll()
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    cancelSegmentTimer()
                    val restart = restartAfterFinalize && sessionActive && !event.hasError()
                    restartAfterFinalize = false
                    if (!restart) {
                        sessionActive = false
                        cancelIncidentCountdown()
                        sensorManager.unregisterListener(this@MainActivity)
                        restoreCameraScreen()
                        setRecordingUi(false)
                    }
                    if (!event.hasError()) lastVideoUri = event.outputResults.outputUri
                    statusText.text = when {
                        event.hasError() -> "Inspelningsfel: ${event.error}"
                        restart -> "● REC · SEGMENT ${segmentIndex + 1}"
                        else -> "Video sparad i Movies/SpeedCamGPS"
                    }
                    startLocation()
                    if (!event.hasError()) {
                        saveTelemetry()
                        val sourceUri = event.outputResults.outputUri
                        val locked = currentSegmentLocked
                        segmentStore.register(sourceUri, locked = locked)
                        if (!locked) previousSegmentUri = sourceUri
                        segmentStore.enforceLoop(sessionLoopLimitBytes, protectedUris = setOf(sourceUri.toString()))
                        if (!burnHud && stabilization == RecordingStabilizer.Strength.OFF) {
                            if (!restart) statusText.text = "Video sparad utan omkodning"
                        } else {
                            val samples = hudSamples.toList()
                            val useHevc = videoPrefs().getBoolean("use_hevc", true)
                            // Rutt ritas från samplena i exporten; ingen kart-stillbild behövs.
                            stabilizer.enqueue(sourceUri, stabilization, samples, null, useHevc, includeHud = burnHud) { uri, message ->
                                if (!isDestroyed) {
                                    if (uri != null && isReadableNonEmpty(uri)) {
                                        segmentStore.register(uri, locked = locked)
                                        if (lastVideoUri == sourceUri) lastVideoUri = uri
                                        if (!keepOriginal) {
                                            contentResolver.delete(sourceUri, null, null)
                                            segmentStore.remove(sourceUri)
                                        }
                                        segmentStore.enforceLoop(sessionLoopLimitBytes, protectedUris = setOf(uri.toString()))
                                    }
                                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                    if (restart) startSegment()
                }
            }
        }
    }

    /**
     * Frontkameran segmenteras i samma takt som bakkameran. Om frontfilen
     * fortfarande avslutas vid segmentbyte startar den igen så snart den är klar.
     */
    private fun startFrontSegment(stabilization: RecordingStabilizer.Strength) {
        val front = frontCapture ?: return
        if (frontRecording != null) return
        val frontValues = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "SpeedCam_SELFIE_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SpeedCamGPS")
        }
        val frontOptions = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(frontValues).build()
        try {
            frontRecording = front.output.prepareRecording(this, frontOptions)
                .start(ContextCompat.getMainExecutor(this)) { frontEvent ->
                    if (frontEvent is VideoRecordEvent.Finalize) {
                        frontRecording = null
                        if (frontEvent.hasError()) {
                            if (sessionActive) statusText.text = "Selfievideo misslyckades: ${frontEvent.error}"
                        } else {
                            val frontUri = frontEvent.outputResults.outputUri
                            val locked = currentSegmentLocked
                            segmentStore.register(frontUri, locked = locked)
                            segmentStore.enforceLoop(sessionLoopLimitBytes, protectedUris = setOf(frontUri.toString()))
                            stabilizer.enqueue(frontUri, stabilization) { uri, message ->
                                if (uri != null && isReadableNonEmpty(uri)) {
                                    segmentStore.register(uri, locked = locked)
                                    segmentStore.enforceLoop(sessionLoopLimitBytes, protectedUris = setOf(uri.toString()))
                                }
                                if (!isDestroyed) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                            }
                        }
                        // Segmentbyte hann före frontfilens avslut: starta nästa frontsegment nu.
                        if (sessionActive && recording != null) startFrontSegment(RecordingStabilizer.get(this))
                    }
                }
        } catch (e: Exception) { statusText.text = "Selfie kunde inte startas: ${e.message}" }
    }

    private fun scheduleSegmentRoll() {
        cancelSegmentTimer()
        if (sessionSegmentMinutes <= 0) return
        val timer = Runnable {
            if (sessionActive && recording != null && incidentCountdown == null &&
                SegmentLogic.isSegmentDue(startElapsed, SystemClock.elapsedRealtime(), sessionSegmentMinutes)
            ) {
                // Avsluta segmentet snyggt; Finalize startar nästa automatiskt.
                restartAfterFinalize = true
                recording?.stop()
                frontRecording?.stop()
            }
        }
        segmentTimer = timer
        segmentHandler.postDelayed(timer, sessionSegmentMinutes * 60_000L)
    }

    private fun cancelSegmentTimer() {
        segmentTimer?.let(segmentHandler::removeCallbacks)
        segmentTimer = null
    }

    private data class RecentVideo(
        val uri: android.net.Uri,
        val name: String,
        val dateAddedSeconds: Long,
        val durationMs: Long
    )

    /** Refreshes recordings from the app's movie folder whenever the gallery opens. */
    private fun showRecentVideos() {
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.RELATIVE_PATH
        )
        val videos = mutableListOf<RecentVideo>()
        runCatching {
            contentResolver.query(
                collection,
                projection,
                "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
                arrayOf("Movies/SpeedCamGPS%"),
                "${MediaStore.Video.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val pathCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.RELATIVE_PATH)
                while (cursor.moveToNext() && videos.size < 100) {
                    val path = cursor.getString(pathCol) ?: continue
                    if (!path.startsWith("Movies/SpeedCamGPS")) continue
                    val uri = android.content.ContentUris.withAppendedId(collection, cursor.getLong(idCol))
                    videos.add(
                        RecentVideo(
                            uri,
                            cursor.getString(nameCol) ?: "SpeedCam-video.mp4",
                            cursor.getLong(dateCol),
                            cursor.getLong(durationCol)
                        )
                    )
                }
            }
        }.onFailure {
            Toast.makeText(this, "Kunde inte läsa filmerna", Toast.LENGTH_LONG).show()
        }

        if (videos.isEmpty()) {
            AlertDialog.Builder(this).setTitle("Senaste filmerna")
                .setMessage("Inga filmer sparade ännu. Dina inspelningar visas här.")
                .setPositiveButton("Stäng", null).show()
            return
        }

        val labels = videos.map { video ->
            val minutes = (video.durationMs / 60000L).toString().padStart(2, '0')
            val seconds = ((video.durationMs / 1000L) % 60L).toString().padStart(2, '0')
            val date = java.text.SimpleDateFormat("d MMM, HH:mm", Locale.getDefault())
                .format(java.util.Date(video.dateAddedSeconds * 1000L))
            "${video.name}  •  $date  •  $minutes:$seconds"
        }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Senaste filmerna")
            .setItems(labels) { _, index -> playVideoInsideApp(videos[index]) }
            .setPositiveButton("Stäng", null).show()
    }

    private fun playVideoInsideApp(video: RecentVideo) {
        val videoView = android.widget.VideoView(this)
        val controller = android.widget.MediaController(this).apply { setAnchorView(videoView) }
        videoView.setMediaController(controller)
        videoView.setVideoURI(video.uri)
        val frame = FrameLayout(this).apply { addView(videoView, FrameLayout.LayoutParams(-1, dp(330))) }
        val dialog = AlertDialog.Builder(this).setTitle(video.name).setView(frame)
            .setPositiveButton("Stäng", null).create()
        dialog.setOnDismissListener { videoView.stopPlayback() }
        dialog.show()
        videoView.start()
    }

    /** Uses Android Sharesheet: the receiving social app controls whether it accepts/uploads the file. */
    private fun shareLatestVideo() {
        val uri = lastVideoUri
        if (uri == null) {
            Toast.makeText(this, "Spela in och spara en video först", Toast.LENGTH_LONG).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Dela video till…"))
    }

    /** Stores destination configuration only. RTMP encoding and transport are NOT implemented yet. */
    private fun showLiveSettings() {
        val prefs = getSharedPreferences("live_settings", MODE_PRIVATE)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(36, 12, 36, 8) }
        val platform = android.widget.Spinner(this)
        val platforms = arrayOf("Facebook", "TikTok", "Instagram", "Annan RTMPS")
        platform.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, platforms)
        platform.setSelection(platforms.indexOf(prefs.getString("platform", "Facebook")).coerceAtLeast(0))
        val url = EditText(this).apply { hint = "RTMPS-serveradress"; setSingleLine(true); setText(prefs.getString("url", "")) }
        val key = EditText(this).apply {
            hint = "Streamnyckel (anges vid sändning)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        layout.addView(TextView(this).apply { text = "Plattform (kräver egen åtkomst till live-streamnyckel)" })
        layout.addView(platform)
        layout.addView(url)
        layout.addView(key)
        layout.addView(TextView(this).apply { text = "OBS: Här sparas bara serveradressen och plattformen. Live-sändning är inte implementerad. Streamnyckeln sparas inte." })
        AlertDialog.Builder(this).setTitle("Livestreaming – förberedelser")
            .setView(layout)
            .setNegativeButton("Avbryt", null)
            .setPositiveButton("Spara inställningar") { _, _ ->
                prefs.edit().putString("platform", platforms[platform.selectedItemPosition])
                    .putString("url", url.text.toString().trim()).apply()
                key.text.clear()
                Toast.makeText(this, "Inställningar sparade. Livesändning kommer i senare version.", Toast.LENGTH_LONG).show()
            }.show()
    }

    private fun stopRecording() {
        // Användarstopp avslutar hela sessionen, även mellan segment.
        sessionActive = false
        restartAfterFinalize = false
        cancelSegmentTimer()
        cancelIncidentCountdown()
        sensorManager.unregisterListener(this)
        recording?.stop()
        frontRecording?.stop()
    }

    private fun toggleBlackScreen() {
        if (recording == null) {
            Toast.makeText(this, "Starta inspelningen först", Toast.LENGTH_SHORT).show()
            return
        }
        if (blackScreenEnabled) { restoreCameraScreen(); return }
        savedScreenBrightness = window.attributes.screenBrightness
        savedSystemUiVisibility = window.decorView.systemUiVisibility
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 0.01f }
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        blackScreenEnabled = true
        blackScreenOverlay.visibility = View.VISIBLE
    }

    private fun restoreCameraScreen() {
        if (!blackScreenEnabled) return
        blackScreenOverlay.visibility = View.GONE
        window.attributes = window.attributes.apply { screenBrightness = savedScreenBrightness }
        window.decorView.systemUiVisibility = savedSystemUiVisibility
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        blackScreenEnabled = false
    }

    private fun cancelIncidentCountdown() {
        incidentCountdown?.let(incidentHandler::removeCallbacks)
        incidentCountdown = null
        incidentStopAt = 0L
    }

    private fun startIncidentCountdown() {
        if (recording == null || incidentCountdown != null) return
        // Lås föregående och aktuellt segment så loopen aldrig raderar dem.
        currentSegmentLocked = true
        segmentStore.lock(previousSegmentUri)
        incidentStopAt = SystemClock.elapsedRealtime() + 10_000L
        Toast.makeText(this, "Kraftigt ryck – segment låst 🔒 Videon avslutas om 10 sekunder", Toast.LENGTH_LONG).show()
        val tick = object : Runnable {
            override fun run() {
                if (recording == null) { cancelIncidentCountdown(); return }
                val remaining = ((incidentStopAt - SystemClock.elapsedRealtime() + 999L) / 1000L).toInt()
                if (remaining <= 0) {
                    incidentCountdown = null
                    incidentStopAt = 0L
                    stopRecording()
                } else {
                    statusText.text = "● REC 🔒 STOPP OM ${remaining}s"
                    incidentHandler.postDelayed(this, 1000L)
                }
            }
        }
        incidentCountdown = tick
        incidentHandler.post(tick)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER || recording == null) return
        val now = SystemClock.elapsedRealtime()
        val magnitude = kotlin.math.sqrt(event.values[0] * event.values[0] + event.values[1] * event.values[1] + event.values[2] * event.values[2])
        if (magnitude < 3.0f) freeFallTimestamp = now
        val change = kotlin.math.abs(magnitude - lastAccelerationMagnitude)
        lastAccelerationMagnitude = magnitude
        // Ett ordentligt ryck krävs: cirka 3,5 g med snabb förändring, bekräftat av
        // ännu ett högt värde inom 250 ms så att en enstaka stöt mot telefonen inte
        // räcker. En mycket kraftig smäll (cirka 4,6 g) utlöser direkt.
        val severeImpact = magnitude >= 45f && change >= 30f
        val strongJerk = magnitude >= 34f && change >= 24f
        val impactAfterFall = freeFallTimestamp > 0L && now - freeFallTimestamp in 0L..1800L && magnitude >= 38f
        val candidateAge = now - incidentCandidateTimestamp
        val confirmed = incidentCandidateTimestamp > 0L && candidateAge in 1L..250L && magnitude >= 28f
        if (strongJerk || impactAfterFall) {
            if (incidentCandidateTimestamp == 0L || candidateAge > 250L) incidentCandidateTimestamp = now
        } else if (candidateAge > 250L) {
            incidentCandidateTimestamp = 0L
        }
        if ((severeImpact || confirmed) && now - lastIncidentTimestamp > 20_000L) {
            lastIncidentTimestamp = now
            incidentCandidateTimestamp = 0L
            startIncidentCountdown()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun saveTelemetry() {
        // GPS sidecar CSV; not burned into video in this MVP.
        try {
            val values = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, "SpeedCam_GPS_${System.currentTimeMillis()}.csv"); put(MediaStore.Downloads.MIME_TYPE, "text/csv"); put(MediaStore.Downloads.RELATIVE_PATH, "Download/SpeedCamGPS") }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(locationSamples.joinToString("\n")) }
        } catch (e: Exception) { statusText.text = "Video sparad; GPS-logg kunde inte sparas" }
    }
    override fun onDestroy() {
        gpsStatusHandler.removeCallbacks(gpsStatusTicker)
        cancelSegmentTimer()
        cancelIncidentCountdown()
        speedLimitFetcher.shutdown()
        toneGenerator?.release()
        toneGenerator = null
        sensorManager.unregisterListener(this)
        restoreCameraScreen()
        recording?.stop()
        frontRecording?.stop()
        locationClient.removeLocationUpdates(callback)
        if (::miniMap.isInitialized) miniMap.shutdown()
        super.onDestroy()
    }
}

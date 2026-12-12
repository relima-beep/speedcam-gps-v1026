package com.speedcam.gps

import android.Manifest
import android.content.ContentValues
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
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
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import android.widget.ScrollView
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
    // Startorsak och sampel per segment, så exporten (även frontkamerans och
    // efter segmentbyte) alltid får rätt HUD-data och märkning.
    private class SegmentState(
        var trigger: RecordingTrigger,
        val startedWallMs: Long,
    ) {
        val hudSamples = mutableListOf<SpeedCamHudSample>()
        val locationSamples = mutableListOf<String>()
        var locked = false
    }
    private var sessionTrigger = RecordingTrigger.MANUAL
    private var currentSegmentState: SegmentState? = null
    // Pågående exporter håller foreground service vid liv i bakgrunden.
    private var pendingExports = 0
    private val thumbnailCache = LruCache<String, Bitmap>(64)
    private val thumbnailExecutor = java.util.concurrent.Executors.newFixedThreadPool(3) { runnable ->
        Thread(runnable, "speedcam-thumbnails").apply { isDaemon = true }
    }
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
    // Vakt: autostart, parkeringsläge och fartkameror (v10.28).
    private val incidentDetector = IncidentDetector()
    private var sessionAutoStarted = false
    private var sessionParkingEvent = false
    private var drivingSinceElapsedMs = 0L
    private var stillSinceElapsedMs = 0L
    private var parkingGuardActive = false
    private var parkingStopTimer: Runnable? = null
    private var lastParkingEventText = ""
    private lateinit var parkingButton: Button
    private lateinit var cameraBanner: TextView
    private var speedCameras: List<SpeedCamera> = emptyList()
    private var camerasFetchedElapsedMs = 0L
    private val cameraWarnedStages = mutableMapOf<Long, Int>()
    private val speedCameraFetcher by lazy {
        SpeedCameraFetcher { cameras, fetchedAt ->
            speedCameras = cameras
            camerasFetchedElapsedMs = fetchedAt
        }
    }
    private val chargingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_POWER_CONNECTED &&
                videoPrefs().getBoolean(SettingsLogic.KEY_AUTOSTART_CHARGE, SettingsLogic.DEFAULT_AUTOSTART_CHARGE) &&
                !sessionActive && recording == null && !parkingGuardActive
            ) {
                statusText.text = "Laddning ansluten – autostartar"
                startRecording(autoStarted = true)
            }
        }
    }
    private lateinit var recordButton: Button
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private val locationClient by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private var locationSamples = mutableListOf<String>()
    private var hudSamples = mutableListOf<SpeedCamHudSample>()
    private var lastVideoUri: android.net.Uri? = null
    private var startElapsed = 0L
    private val stabilizer by lazy { StabilizedVideoExporter(applicationContext) }
     private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            val kmh = CsvLogic.speedKmh(if (loc.hasSpeed()) loc.speed else null)
            currentKmh = kmh
            lastLocationElapsedMs = SystemClock.elapsedRealtime()
            speedLimitFetcher.update(loc.latitude, loc.longitude)
            if (videoPrefs().getBoolean(SettingsLogic.KEY_CAMERA_WARNING, SettingsLogic.DEFAULT_CAMERA_WARNING)) {
                speedCameraFetcher.update(loc.latitude, loc.longitude)
            }
            maybeWarnSpeed(kmh)
            evaluateGuard(loc, kmh)
            evaluateSpeedCamera(loc, kmh)
            updateHud()
            if (::miniMap.isInitialized) miniMap.update(loc.latitude, loc.longitude, if (loc.hasBearing()) loc.bearing else null)
            if (recording != null) {
                 val elapsed = SystemClock.elapsedRealtime() - startElapsed
locationSamples.add(CsvLogic.formatRow(elapsed, loc.time, loc.latitude, loc.longitude, kmh, loc.accuracy))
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

        // Fartkamerabanner under hastighetsskylten, visas bara vid varning.
        cameraBanner = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = rounded(Color.parseColor("#E6B71C1C"), dp(16).toFloat())
            visibility = View.GONE
        }
        root.addView(cameraBanner, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(172)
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
        parkingButton = Button(this).apply {
            text = "🅿 PARKERINGSVAKT AV"
            isAllCaps = false
            setOnClickListener { toggleParkingGuard() }
        }
        styleUtilityButton(parkingButton)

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
        val secondRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        secondRow.addView(settingsButton, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(6) })
        secondRow.addView(parkingButton, LinearLayout.LayoutParams(0, dp(42), 1f))
        bottomPanel.addView(secondRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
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
        registerReceiver(chargingReceiver, IntentFilter(Intent.ACTION_POWER_CONNECTED))
        val permissions = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        // Notisbehörighet för foreground service-notisen; appen fungerar utan den.
        if (Build.VERSION.SDK_INT >= 33) permissions += Manifest.permission.POST_NOTIFICATIONS
        permissionLauncher.launch(permissions.toTypedArray())
        refreshGuardService()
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
            "Vakt: autostart, parkering och fartkameror",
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
                4 -> showGuardSettings()
                5 -> showCameraLensPicker()
                6 -> showRecentVideos()
                7 -> shareLatestVideo()
                8 -> showLiveSettings()
                9 -> toggleBlackScreen()
            } }.setNegativeButton("Stäng", null).show()
    }

    private fun showExportSettings() {
        val prefs = videoPrefs()
        val keepOriginal = android.widget.CheckBox(this).apply {
            text = "Behåll originalvideo efter export"
            isChecked = prefs.getBoolean(SettingsLogic.KEY_KEEP_ORIGINAL, SettingsLogic.DEFAULT_KEEP_ORIGINAL)
            textSize = 16f
        }
        val burnHud = android.widget.CheckBox(this).apply {
            text = "Bränn in GPS-HUD i exporterad video"
            isChecked = prefs.getBoolean(SettingsLogic.KEY_BURN_HUD, SettingsLogic.DEFAULT_BURN_HUD)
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
                    .putBoolean(SettingsLogic.KEY_KEEP_ORIGINAL, keepOriginal.isChecked)
                    .putBoolean(SettingsLogic.KEY_BURN_HUD, burnHud.isChecked)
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
            setSelection(segmentChoices.indexOf(SettingsLogic.segmentMinutes(prefs.getInt(SettingsLogic.KEY_SEGMENT_MINUTES, SettingsLogic.DEFAULT_SEGMENT_MINUTES))).coerceAtLeast(0))
        }
        val loopSpinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, loopLabels)
            setSelection(loopChoices.indexOf(prefs.getInt(SettingsLogic.KEY_LOOP_LIMIT_GB, SettingsLogic.DEFAULT_LOOP_LIMIT_GB).takeIf { it in loopChoices } ?: SettingsLogic.DEFAULT_LOOP_LIMIT_GB).coerceAtLeast(0))
        }
        val warningCheck = android.widget.CheckBox(this).apply {
            text = "Varna vid hastighetsöverträdelse (ljud + färg)"
            isChecked = prefs.getBoolean(SettingsLogic.KEY_SPEED_WARNING, SettingsLogic.DEFAULT_SPEED_WARNING)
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
                    .putInt(SettingsLogic.KEY_SEGMENT_MINUTES, segmentChoices[segmentSpinner.selectedItemPosition])
                    .putInt(SettingsLogic.KEY_LOOP_LIMIT_GB, loopChoices[loopSpinner.selectedItemPosition])
                    .putBoolean(SettingsLogic.KEY_SPEED_WARNING, warningCheck.isChecked)
                    .apply()
                Toast.makeText(this, "Dashcam-inställningar sparade", Toast.LENGTH_SHORT).show()
                updateHud()
            }
            .show()
    }


    private fun showGuardSettings() {
        val prefs = videoPrefs()
        fun check(label: String, key: String, default: Boolean) = android.widget.CheckBox(this).apply {
            text = label
            isChecked = prefs.getBoolean(key, default)
            textSize = 16f
        }
        val autostartDrive = check("Autostarta vid körning (över 15 km/h)", "autostart_drive", false)
        val autostartCharge = check("Autostarta när laddning ansluts", "autostart_charge", false)
        val parking = check("Parkeringsläge (vakt vid stillastående)", "parking_mode", false)
        val cameraWarning = check("Varna för fartkameror (OpenStreetMap)", "camera_warning", true)
        val note = TextView(this).apply {
            text = "Autostartad inspelning stoppas automatiskt efter 3 minuters stillastående; " +
                "manuellt startad inspelning stoppas aldrig automatiskt. Parkeringsvakten " +
                "spelar bara in vid ett ordentligt ryck och låser segmentet. Vakt och " +
                "bakgrundsinspelning kräver att appen är igång och visar en notis. " +
                "Fartkameradata kommer från OpenStreetMap och kan saknas eller vara fel." +
                if (lastParkingEventText.isNotEmpty()) "\n\nSenaste parkeringsevent: $lastParkingEventText" else ""
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(12), 0, 0)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
            addView(autostartDrive)
            addView(autostartCharge)
            addView(parking)
            addView(cameraWarning)
            addView(note)
        }
        AlertDialog.Builder(this)
            .setTitle("Vakt: autostart, parkering och fartkameror")
            .setView(layout)
            .setNegativeButton("Avbryt", null)
            .setPositiveButton("Spara") { _, _ ->
                prefs.edit()
                    .putBoolean(SettingsLogic.KEY_AUTOSTART_DRIVE, autostartDrive.isChecked)
                    .putBoolean(SettingsLogic.KEY_AUTOSTART_CHARGE, autostartCharge.isChecked)
                    .putBoolean(SettingsLogic.KEY_PARKING_MODE, parking.isChecked)
                    .putBoolean(SettingsLogic.KEY_CAMERA_WARNING, cameraWarning.isChecked)
                    .apply()
                if (!parking.isChecked && parkingGuardActive && recording == null) stopParkingGuard()
                refreshGuardService()
                startLocation()
                Toast.makeText(this, "Vaktinställningar sparade", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun guardFeaturesEnabled(): Boolean {
        val prefs = videoPrefs()
        return prefs.getBoolean(SettingsLogic.KEY_AUTOSTART_DRIVE, SettingsLogic.DEFAULT_AUTOSTART_DRIVE) ||
            prefs.getBoolean(SettingsLogic.KEY_AUTOSTART_CHARGE, SettingsLogic.DEFAULT_AUTOSTART_CHARGE) ||
            prefs.getBoolean(SettingsLogic.KEY_PARKING_MODE, SettingsLogic.DEFAULT_PARKING_MODE)
    }

    /** Håller foreground service igång så länge inspelning eller vakt pågår. */
    private fun refreshGuardService() {
        when {
            recording != null || sessionActive ->
                RecordingService.start(this, if (sessionParkingEvent) "Parkeringsevent spelas in 🔒" else "● Spelar in")
            parkingGuardActive ->
                RecordingService.start(this, "🅿 Parkeringsvakt aktiv")
            pendingExports > 0 ->
                RecordingService.start(this, "Exporterar video med inbränd HUD…")
            guardFeaturesEnabled() ->
                RecordingService.start(this, "SpeedCam vaktar (autostart/parkering på)")
            else -> RecordingService.stop(this)
        }
        if (::parkingButton.isInitialized) {
            parkingButton.text = if (parkingGuardActive) "🅿 VAKT PÅ" else "🅿 PARKERINGSVAKT AV"
        }
    }

    /** Autostart/autostopp och automatisk parkeringsvakt utifrån GPS. */
    private fun evaluateGuard(loc: android.location.Location, kmh: Double?) {
        val now = SystemClock.elapsedRealtime()
        val prefs = videoPrefs()
        val (action, drivingSince, stillSince) = AutoStartLogic.evaluate(
            speedKmh = kmh,
            nowElapsedMs = now,
            recording = sessionActive || recording != null,
            autoStarted = sessionAutoStarted,
            autostartDriveEnabled = prefs.getBoolean(SettingsLogic.KEY_AUTOSTART_DRIVE, SettingsLogic.DEFAULT_AUTOSTART_DRIVE),
            drivingSinceElapsedMs = drivingSinceElapsedMs,
            stillSinceElapsedMs = stillSinceElapsedMs,
        )
        drivingSinceElapsedMs = drivingSince
        stillSinceElapsedMs = stillSince
        when (action) {
            AutoStartLogic.Action.START -> if (!parkingGuardActive) {
                statusText.text = "Körning upptäckt – autostartar"
                startRecording(autoStarted = true)
            }
            AutoStartLogic.Action.STOP -> {
                statusText.text = "Stillastående – autostoppar"
                stopRecording()
            }
            AutoStartLogic.Action.NONE -> Unit
        }
        if (parkingGuardActive && recording == null && ParkingLogic.shouldLeaveGuard(kmh)) {
            stopParkingGuard()
            statusText.text = "Körning igen – vakten av"
        } else if (ParkingLogic.shouldAutoGuard(
                parkingEnabled = prefs.getBoolean(SettingsLogic.KEY_PARKING_MODE, SettingsLogic.DEFAULT_PARKING_MODE),
                recording = sessionActive || recording != null,
                guardActive = parkingGuardActive,
                stillSinceElapsedMs = stillSinceElapsedMs,
                nowElapsedMs = now,
            )
        ) {
            startParkingGuard()
        }
    }

    private fun toggleParkingGuard() {
        if (parkingGuardActive) {
            stopParkingGuard()
            statusText.text = "Parkeringsvakt av"
        } else if (sessionActive || recording != null) {
            Toast.makeText(this, "Stoppa inspelningen innan vakten startas", Toast.LENGTH_SHORT).show()
        } else {
            startParkingGuard()
        }
    }

    private fun startParkingGuard() {
        if (parkingGuardActive || sessionActive || recording != null) return
        parkingGuardActive = true
        incidentDetector.reset()
        // UI-takt på sensorn: fångar ryck men drar mindre batteri än GAME.
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        startLocation()
        refreshGuardService()
        statusText.text = "🅿 PARKERINGSVAKT PÅ"
        Toast.makeText(this, "Parkeringsvakt på – spelar in vid ordentligt ryck", Toast.LENGTH_LONG).show()
    }

    private fun stopParkingGuard() {
        if (!parkingGuardActive) return
        parkingGuardActive = false
        if (recording == null) sensorManager.unregisterListener(this)
        refreshGuardService()
    }

    /** Fartkameravarning: banner + ljud vid 500 m och igen vid 200 m. */
    private fun evaluateSpeedCamera(loc: android.location.Location, kmh: Double?) {
        if (!::cameraBanner.isInitialized) return
        val now = SystemClock.elapsedRealtime()
        val gpsFresh = GpsStatusLogic.state(lastLocationElapsedMs, now, kmh != null) == GpsStatusLogic.State.LIVE
        val enabled = videoPrefs().getBoolean(SettingsLogic.KEY_CAMERA_WARNING, SettingsLogic.DEFAULT_CAMERA_WARNING)
        if (!enabled || !SpeedCameraLogic.isDataFresh(camerasFetchedElapsedMs, now, gpsFresh)) {
            cameraBanner.visibility = View.GONE
            return
        }
        val course = if (loc.hasBearing() && (kmh ?: 0.0) >= 5.0) loc.bearing.toDouble() else null
        val nearest = SpeedCameraLogic.nearestAhead(loc.latitude, loc.longitude, course, speedCameras)
        if (nearest == null) {
            cameraBanner.visibility = View.GONE
            return
        }
        val distance = nearest.distanceMeters
        val limit = nearest.camera.maxspeedKmh ?: currentSpeedLimitKmh
        val speedPart = if (kmh != null && limit != null) {
            " · ${kmh.toInt()}/$limit km/h"
        } else if (limit != null) {
            " · gräns $limit km/h"
        } else {
            ""
        }
        cameraBanner.text = "📷 Fartkamera ${distance.toInt()} m$speedPart"
        cameraBanner.visibility = View.VISIBLE
        val alreadyWarned = cameraWarnedStages[nearest.camera.id] ?: 0
        if (SpeedCameraLogic.shouldWarn(distance, alreadyWarned, enabled = true)) {
            cameraWarnedStages[nearest.camera.id] = SpeedCameraLogic.warningStage(distance)
            runCatching {
                val tone = toneGenerator ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
                    .also { toneGenerator = it }
                tone.startTone(ToneGenerator.TONE_PROP_ACK, 300)
            }
        }
        // Rensa varningsminne för kameror långt borta så de kan varna nästa passage.
        if (cameraWarnedStages.size > 50) cameraWarnedStages.clear()
    }

    /** Diskret ljudsignal vid överfart, med cooldown så det inte piper konstant. */
    private fun maybeWarnSpeed(kmh: Double?) {
        val now = SystemClock.elapsedRealtime()
        val gpsFresh = GpsStatusLogic.state(lastLocationElapsedMs, now, kmh != null) == GpsStatusLogic.State.LIVE
        val limit = currentSpeedLimitKmh.takeIf {
            SpeedLimitLogic.isLimitFresh(speedLimitFetchedElapsedMs, now, gpsFresh)
        }
        val enabled = videoPrefs().getBoolean(SettingsLogic.KEY_SPEED_WARNING, SettingsLogic.DEFAULT_SPEED_WARNING)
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
        if (::cameraBanner.isInitialized && gpsState != GpsStatusLogic.State.LIVE) {
            cameraBanner.visibility = View.GONE
        }
        val overLimit = videoPrefs().getBoolean(SettingsLogic.KEY_SPEED_WARNING, SettingsLogic.DEFAULT_SPEED_WARNING) &&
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

    private fun videoPrefs() = getSharedPreferences(SettingsLogic.PREFS_NAME, MODE_PRIVATE)

    private fun showVideoQualitySettings() {
        val isHd = videoPrefs().getString("recording_quality", "fhd") == "hd"
        val useHevc = videoPrefs().getBoolean(SettingsLogic.KEY_USE_HEVC, SettingsLogic.DEFAULT_USE_HEVC)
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
                    .putBoolean(SettingsLogic.KEY_USE_HEVC, choice != 2)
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
        // GPS i bakgrunden bara vid inspelning eller aktiv vakt/autostart.
        if (recording == null && !parkingGuardActive && !guardFeaturesEnabled()) {
            locationClient.removeLocationUpdates(callback)
        }
        super.onStop()
    }

    private fun startLocation() {
        if (recording == null && !parkingGuardActive && !guardFeaturesEnabled() &&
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

    private fun startRecording(autoStarted: Boolean = false, parkingEvent: Boolean = false) {
        if (sessionActive || recording != null) return
        sessionAutoStarted = autoStarted
        sessionParkingEvent = parkingEvent
        sessionTrigger = TriggerLogic.fromFlags(autoStarted, parkingEvent)
        sessionSegmentMinutes = SettingsLogic.segmentMinutes(
            videoPrefs().getInt(SettingsLogic.KEY_SEGMENT_MINUTES, SettingsLogic.DEFAULT_SEGMENT_MINUTES))
        sessionLoopLimitBytes = SettingsLogic.loopLimitBytes(
            videoPrefs().getInt(SettingsLogic.KEY_LOOP_LIMIT_GB, SettingsLogic.DEFAULT_LOOP_LIMIT_GB))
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
        val burnHud = videoPrefs().getBoolean(SettingsLogic.KEY_BURN_HUD, SettingsLogic.DEFAULT_BURN_HUD)
        val keepOriginal = videoPrefs().getBoolean(SettingsLogic.KEY_KEEP_ORIGINAL, SettingsLogic.DEFAULT_KEEP_ORIGINAL)
        segmentIndex++
        currentSegmentLocked = false
        val state = SegmentState(sessionTrigger, System.currentTimeMillis())
        currentSegmentState = state
        hudSamples = state.hudSamples
        locationSamples = state.locationSamples
        val values = ContentValues().apply { put(MediaStore.Video.Media.DISPLAY_NAME, "SpeedCam_${state.trigger.fileTag}_${System.currentTimeMillis()}.mp4"); put(MediaStore.Video.Media.MIME_TYPE, "video/mp4"); put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SpeedCamGPS") }
        val options = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(values).build()
        var pending = capture.output.prepareRecording(this, options)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) pending = pending.withAudioEnabled()
        locationSamples.add(CsvLogic.HEADER)
        startElapsed = SystemClock.elapsedRealtime()
        startFrontSegment(stabilization, state)
        recording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    setRecordingUi(true)
                    refreshGuardService()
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
                        cancelParkingStopTimer()
                        sensorManager.unregisterListener(this@MainActivity)
                        restoreCameraScreen()
                        setRecordingUi(false)
                        val wasParkingEvent = sessionParkingEvent
                        sessionParkingEvent = false
                        sessionAutoStarted = false
                        if (wasParkingEvent && parkingGuardActive) {
                            // Återgå till vakt efter parkeringseventet.
                            sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                                sensorManager.registerListener(this@MainActivity, it, SensorManager.SENSOR_DELAY_UI)
                            }
                            statusText.text = "🅿 PARKERINGSVAKT PÅ"
                        }
                        refreshGuardService()
                    }
                    if (!event.hasError()) lastVideoUri = event.outputResults.outputUri
                    statusText.text = when {
                        event.hasError() -> "Inspelningsfel: ${event.error}"
                        restart -> "● REC · SEGMENT ${segmentIndex + 1}"
                        else -> "Video sparad i Movies/SpeedCamGPS"
                    }
                    startLocation()
                    if (!event.hasError()) {
                        saveTelemetry(state.locationSamples)
                        val sourceUri = event.outputResults.outputUri
                        val locked = state.locked || currentSegmentLocked
                        segmentStore.register(sourceUri, locked = locked)
                        if (!locked) previousSegmentUri = sourceUri
                        segmentStore.enforceLoop(sessionLoopLimitBytes, protectedUris = setOf(sourceUri.toString()))
                        // Samma export oavsett startorsak: manuell, autostart,
                        // parkering och incident får alla inbränd HUD enligt
                        // inställningarna – även utan GPS-sampel (GPS SÖKER).
                        val exported = enqueueExport(sourceUri, stabilization, burnHud, keepOriginal, state, locked)
                        if (!exported && !restart) statusText.text = "Video sparad utan omkodning"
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
    private fun startFrontSegment(stabilization: RecordingStabilizer.Strength, state: SegmentState) {
        val front = frontCapture ?: return
        if (frontRecording != null) return
        val burnHud = videoPrefs().getBoolean(SettingsLogic.KEY_BURN_HUD, SettingsLogic.DEFAULT_BURN_HUD)
        val keepOriginal = videoPrefs().getBoolean(SettingsLogic.KEY_KEEP_ORIGINAL, SettingsLogic.DEFAULT_KEEP_ORIGINAL)
        val frontValues = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "SpeedCam_SELFIE_${state.trigger.fileTag}_${System.currentTimeMillis()}.mp4")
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
                            val locked = state.locked
                            segmentStore.register(frontUri, locked = locked)
                            segmentStore.enforceLoop(sessionLoopLimitBytes, protectedUris = setOf(frontUri.toString()))
                            // Frontvideon får samma inbrända HUD som bakvideon,
                            // med segmentets egna sampel och startorsak.
                            enqueueExport(frontUri, stabilization, burnHud, keepOriginal, state, locked)
                        }
                        // Segmentbyte hann före frontfilens avslut: starta nästa frontsegment nu.
                        val nextState = currentSegmentState
                        if (sessionActive && recording != null && nextState != null) {
                            startFrontSegment(RecordingStabilizer.get(this), nextState)
                        }
                    }
                }
        } catch (e: Exception) { statusText.text = "Selfie kunde inte startas: ${e.message}" }
    }

    /**
     * Export med inbränd HUD enligt inställningarna – identiskt för manuell,
     * autostartad, parkerings- och incidentinspelning, bak- som frontkamera.
     * Returnerar false bara när inställningarna säger att ingen omkodning
     * behövs (HUD av + stabilisering av). Exporten håller foreground service
     * vid liv tills den är klar, även om appen lagts i bakgrunden efter
     * autostopp/sensorstopp, och registrering/låsning sker även om
     * aktiviteten hunnit förstöras.
     */
    private fun enqueueExport(
        sourceUri: android.net.Uri,
        stabilization: RecordingStabilizer.Strength,
        burnHud: Boolean,
        keepOriginal: Boolean,
        state: SegmentState,
        locked: Boolean,
    ): Boolean {
        if (!ExportLogic.shouldExport(burnHud, stabilization == RecordingStabilizer.Strength.OFF, state.trigger)) {
            return false
        }
        val useHevc = videoPrefs().getBoolean(SettingsLogic.KEY_USE_HEVC, SettingsLogic.DEFAULT_USE_HEVC)
        pendingExports++
        refreshGuardService()
        stabilizer.enqueue(
            sourceUri, stabilization, state.hudSamples.toList(), null, useHevc,
            includeHud = burnHud,
            triggerLabel = state.trigger.label,
            startedWallMs = state.startedWallMs,
            outputTag = state.trigger.fileTag,
        ) { uri, message ->
            pendingExports = (pendingExports - 1).coerceAtLeast(0)
            if (uri != null && isReadableNonEmpty(uri)) {
                // Incident kan ha låst originalet medan exporten pågick:
                // exportkopian ska då också vara låst.
                val lockedNow = locked || state.locked || segmentStore.isLocked(sourceUri)
                segmentStore.register(uri, locked = lockedNow)
                if (lastVideoUri == sourceUri) lastVideoUri = uri
                if (ExportLogic.shouldDeleteOriginal(keepOriginal, true, true)) {
                    runCatching { contentResolver.delete(sourceUri, null, null) }
                    segmentStore.remove(sourceUri)
                }
                segmentStore.enforceLoop(sessionLoopLimitBytes, protectedUris = setOf(uri.toString()))
            }
            if (!isDestroyed) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            refreshGuardService()
        }
        return true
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

        // Miniatyrbild bredvid varje film: original, exporter, segment,
        // låsta incidentsegment, frontvideo och automatiska inspelningar.
        val lockedUris = segmentStore.records().filter { it.locked }.map { it.uri }.toSet()
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        var dialog: AlertDialog? = null
        videos.forEach { video ->
            val minutes = (video.durationMs / 60000L).toString().padStart(2, '0')
            val seconds = ((video.durationMs / 1000L) % 60L).toString().padStart(2, '0')
            val date = java.text.SimpleDateFormat("d MMM, HH:mm", Locale.getDefault())
                .format(java.util.Date(video.dateAddedSeconds * 1000L))
            val badge = VideoLabelLogic.badge(video.name, video.uri.toString() in lockedUris)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(6), dp(6), dp(6))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dialog?.dismiss()
                    playVideoInsideApp(video)
                }
            }
            val thumbnail = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(96), dp(54)).apply { marginEnd = dp(12) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(0xFF23262D.toInt())
                contentDescription = "Miniatyr för ${video.name}"
            }
            loadThumbnailAsync(thumbnail, video)
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(TextView(this).apply {
                text = video.name
                setTextColor(Color.WHITE)
                textSize = 14f
                maxLines = 2
            })
            texts.addView(TextView(this).apply {
                text = listOfNotNull("$date  •  $minutes:$seconds", badge).joinToString("  •  ")
                setTextColor(0xFFB8BDC7.toInt())
                textSize = 12f
            })
            row.addView(thumbnail)
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            list.addView(row)
        }
        val scroll = ScrollView(this).apply { addView(list) }
        dialog = AlertDialog.Builder(this).setTitle("Senaste filmerna")
            .setView(scroll)
            .setPositiveButton("Stäng", null)
            .create()
        dialog.show()
    }

    /**
     * Laddar miniatyrbilden asynkront med cache så filmlistan inte hackar.
     * Platshållaren (mörk ruta) visas medan bilden laddas och vid fel, t.ex.
     * om filen raderats eller inte kan läsas – listan kraschar aldrig.
     */
    private fun loadThumbnailAsync(imageView: ImageView, video: RecentVideo) {
        val widthPx = dp(192)
        val heightPx = dp(108)
        val key = ThumbnailLogic.cacheKey(video.uri.toString(), widthPx, heightPx)
        imageView.tag = key
        thumbnailCache.get(key)?.let { cached ->
            imageView.setImageBitmap(cached)
            return
        }
        imageView.setImageDrawable(null)
        runCatching {
            thumbnailExecutor.execute {
                val bitmap = runCatching {
                    contentResolver.loadThumbnail(video.uri, Size(widthPx, heightPx), null)
                }.getOrNull() ?: runCatching {
                    val retriever = android.media.MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(this, video.uri)
                        retriever.getFrameAtTime(
                            ThumbnailLogic.frameTimeUs(video.durationMs),
                            android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        )?.let { frame ->
                            if (frame.width > widthPx) {
                                Bitmap.createScaledBitmap(frame, widthPx, heightPx, true)
                                    .also { if (it !== frame) frame.recycle() }
                            } else {
                                frame
                            }
                        }
                    } finally {
                        runCatching { retriever.release() }
                    }
                }.getOrNull()
                if (bitmap != null) {
                    thumbnailCache.put(key, bitmap)
                    imageView.post {
                        if (imageView.tag == key) imageView.setImageBitmap(bitmap)
                    }
                }
            }
        }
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
        cancelParkingStopTimer()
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
        currentSegmentState?.let { state ->
            state.locked = true
            state.trigger = TriggerLogic.upgradedForIncident(state.trigger)
        }
        segmentStore.lock(previousSegmentUri)
        incidentStopAt = SystemClock.elapsedRealtime() + 10_000L
        Toast.makeText(this, "Kraftigt ryck – segment låst 🔒 Videon avslutas om 10 sekunder", Toast.LENGTH_LONG).show()
        RecordingService.start(this, "🔒 Incident – segment låst, stoppar om 10 s")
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
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        if (recording == null && !parkingGuardActive) return
        val now = SystemClock.elapsedRealtime()
        val magnitude = kotlin.math.sqrt(event.values[0] * event.values[0] + event.values[1] * event.values[1] + event.values[2] * event.values[2])
        // Samma tröskel i inspelning och parkeringsvakt: ordentligt ryck krävs.
        if (!incidentDetector.onMagnitude(magnitude, now)) return
        if (recording != null) {
            if (sessionParkingEvent) {
                // Nytt ryck under parkeringsevent: förläng inspelningen.
                scheduleParkingStop()
                statusText.text = "🅿 Nytt ryck – förlänger inspelningen"
            } else {
                startIncidentCountdown()
            }
        } else if (parkingGuardActive) {
            startParkingEventRecording()
        }
    }

    /** Parkeringsevent: starta inspelning, lås segmentet, stoppa efter 30 s utan nytt ryck. */
    private fun startParkingEventRecording() {
        val time = java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date())
        lastParkingEventText = "Ryck registrerat kl. $time – segment låst 🔒"
        Toast.makeText(this, "🅿 Kraftigt ryck – spelar in och låser segmentet", Toast.LENGTH_LONG).show()
        currentSegmentLocked = true
        startRecording(autoStarted = false, parkingEvent = true)
        // startSegment nollställer låset för nya segment; sätt det igen för detta.
        currentSegmentLocked = true
        currentSegmentState?.locked = true
        scheduleParkingStop()
        refreshGuardService()
    }

    private fun scheduleParkingStop() {
        cancelParkingStopTimer()
        val timer = Runnable {
            parkingStopTimer = null
            if (sessionParkingEvent && (sessionActive || recording != null)) stopRecording()
        }
        parkingStopTimer = timer
        incidentHandler.postDelayed(timer, ParkingLogic.EVENT_RECORD_MS)
    }

    private fun cancelParkingStopTimer() {
        parkingStopTimer?.let(incidentHandler::removeCallbacks)
        parkingStopTimer = null
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun saveTelemetry(samples: List<String>) {
        // GPS sidecar CSV; not burned into video in this MVP.
        try {
            val values = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, "SpeedCam_GPS_${System.currentTimeMillis()}.csv"); put(MediaStore.Downloads.MIME_TYPE, "text/csv"); put(MediaStore.Downloads.RELATIVE_PATH, "Download/SpeedCamGPS") }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(samples.joinToString("\n")) }
        } catch (e: Exception) { statusText.text = "Video sparad; GPS-logg kunde inte sparas" }
    }
    override fun onDestroy() {
        gpsStatusHandler.removeCallbacks(gpsStatusTicker)
        cancelSegmentTimer()
        cancelIncidentCountdown()
        cancelParkingStopTimer()
        runCatching { unregisterReceiver(chargingReceiver) }
        speedLimitFetcher.shutdown()
        speedCameraFetcher.shutdown()
        toneGenerator?.release()
        toneGenerator = null
        sensorManager.unregisterListener(this)
        restoreCameraScreen()
        recording?.stop()
        frontRecording?.stop()
        locationClient.removeLocationUpdates(callback)
        if (::miniMap.isInitialized) miniMap.shutdown()
        thumbnailExecutor.shutdownNow()
        // Låt tjänsten leva tills pågående exporter är klara; exportens
        // callback stänger den sedan via refreshGuardService.
        if (pendingExports == 0) RecordingService.stop(this)
        super.onDestroy()
    }
}

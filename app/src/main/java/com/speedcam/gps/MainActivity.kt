package com.speedcam.gps

import android.Manifest
import android.content.ContentValues
import android.content.BroadcastReceiver
import android.content.Context
import android.content.res.Configuration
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
import android.graphics.Rect
import android.hardware.camera2.params.MeteringRectangle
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
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.MeteringPoint
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.core.ConcurrentCamera
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import android.util.Rational
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Recorder
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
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
    companion object {
        /**
         * Sant medan en session/vakt pågår (v10.43). En ny aktivitets-
         * instans (efter att den gamla förstörts i bakgrunden) får
         * aldrig unbindAll:a kameran mitt i inspelningen.
         */
        @Volatile var sessionRunning: Boolean = false
    }
    // Språk/profiler/onboarding (v10.37). Språk och Pro är globala,
    // profiler sparar övriga inställningar (se ProfileLogic).
    private var appLanguage: AppLanguage = AppLanguage.SWEDISH
    private lateinit var profileText: TextView
    private var pendingOnboarding = false
    private var onboardingStep = OnboardingLogic.STEP_LANGUAGE
    private var onboardingDialog: AlertDialog? = null
    private var onboardingProfileName = ""
    // Guidens val är staged (v10.38): språk/profil/inställningar
    // tillämpas först vid Klart, så Hoppa över verkligen avbryter.
    private var onboardingStagedLanguage: AppLanguage = AppLanguage.SYSTEM
    private var onboardingSettingsProfileName: String? = null

    override fun attachBaseContext(newBase: Context) {
        val language = LanguageStore.effective(newBase)
        val locale = Locale.forLanguageTag(language.code)
        // Ingen Locale.setDefault (v10.38): processens default-locale
        // ska förbli telefonens, annars löses "Systemstandard" mot
        // förra explicita språkvalet i stället för systemspråket.
        // Datum/siffror följer därmed telefonens locale, som avsett.
        val config = Configuration(newBase.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    /** Översätter svensk originaltext till valt språk (v10.37). */
    private fun tr(source: String): String = L10n.translate(appLanguage, source)

    /** Översätter mall med %s/%d och fyller i värden. */
    private fun trf(template: String, vararg args: Any?): String =
        L10n.format(appLanguage, template, *args)

    /** Lång förklaringstext via notnyckel. */
    private fun tnote(key: String): String = L10n.note(appLanguage, key)

    private fun globalPrefs() = LanguageStore.prefs(this)
    private fun profilePrefs() = getSharedPreferences("speedcam_profiles", MODE_PRIVATE)

    private data class CameraLens(
        val cameraId: String,
        val logicalCameraId: String,
        val facing: Int,
        val physical: Boolean,
        val label: String,
        val focalEquivalentMm: Float,
        val hasOis: Boolean = false,
        val hasEis: Boolean = false,
    ) {
        fun candidate() = LensCandidate(
            cameraId, logicalCameraId,
            facing == CameraSelector.LENS_FACING_BACK, physical,
            focalEquivalentMm, hasOis, hasEis,
        )
    }

    /** Extralins som spelar in parallellt i läget tr("Alla linser") (v10.31). */
    private class ExtraLensCapture(
        val lens: CameraLens,
        val tag: String,
        val capture: VideoCapture<Recorder>,
    ) {
        var recording: Recording? = null
    }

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
    // Preview-use-cases (v10.43): ytan kopplas loss i onStop och på
    // igen i onStart, medan VideoCapture fortsätter bunden mot
    // tjänstens livscykel i bakgrunden/släckt skärm.
    private var mainPreviewUseCase: Preview? = null
    private var frontPreviewUseCase: Preview? = null
    private var frontRecording: Recording? = null
    private var extraCaptures: List<ExtraLensCapture> = emptyList()
    private var activeStabilizationLabel = "av"
    // Fokus (v10.33): kontinuerlig mittfokus + tryck för fokus.
    private var mainCamera: Camera? = null
    private var frontCamera: Camera? = null
    private var extraCameras: List<Camera> = emptyList()
    private val focusState = FocusStateMachine()
    private val focusHandler = Handler(Looper.getMainLooper())
    private var focusInFlight = false
    private var focusInFlightSinceMs = 0L
    private var focusGeneration = 0
    private lateinit var focusRing: View
    // Senaste accelerometervärde (v10.41): kraftig rörelse skjuter
    // upp periodisk mittomfokusering så fokus inte jagar i skak/mörker.
    private var lastAccelMagnitude = 0f
    private var lastAccelAtMs = 0L
    private val focusTicker = object : Runnable {
        override fun run() {
            // I bakgrunden utan session behövs ingen ticker: den
            // kontinuerliga AF:n (mittregion) ägs av kameran själv
            // och inget fokuslås ligger kvar (v10.46). Under
            // inspelning/vakt fortsätter tickern även med släckt
            // skärm så lås släpps och återgång till mitten sker.
            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
                recording == null && !sessionActive && !parkingGuardActive
            ) return
            val now = SystemClock.elapsedRealtime()
            val shaking = now - lastAccelAtMs < 1_000L && lastAccelMagnitude >= 18f
            applyFocusAction(focusState.tick(now, shaking))
            focusHandler.postDelayed(this, 500L)
        }
    }
    private var allLensesRequested = false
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
    // SpeedCam Pro (v10.40): prenumeration via Google Play;
    // testupplåsning endast i debug-build.
    private val billingManager by lazy {
        BillingManager(applicationContext) { purchased ->
            runOnUiThread {
                if (purchased) {
                    Toast.makeText(this, tr("SpeedCam Pro är aktivt ✓"), Toast.LENGTH_LONG).show()
                    if (recording == null) bindCamera()
                }
                updateHud()
            }
        }
    }
    private val segmentHandler = Handler(Looper.getMainLooper())
    private var segmentTimer: Runnable? = null
    private var sessionActive = false
    private var segmentIndex = 0
    private var sessionSegmentMinutes = 3
    private var sessionSegmentMs = 180_000L
    private var sessionLoopLimitBytes = 10L * 1024 * 1024 * 1024
    private var restartAfterFinalize = false
    private var currentSegmentLocked = false
    // Startorsak och sampel per segment, så exporten (även frontkamerans och
    // efter segmentbyte) alltid får rätt HUD-data och märkning.
    private class SegmentState(
        var trigger: RecordingTrigger,
        val startedWallMs: Long,
        /** Fångat vid segmentstart: buffertsegment exporteras först vid lås (v10.32). */
        val bufferOwned: Boolean = false,
        /** Session segmentet tillhör; sent avslutade filer känner igen sin session (v10.34). */
        val sessionId: Int = 0,
        /** Buffertfönstret sessionen startade med (v10.38), följer segmentet. */
        val bufferWindowMs: Long = 0L,
    ) {
        val hudSamples = mutableListOf<SpeedCamHudSample>()
        val locationSamples = mutableListOf<String>()
        /** Telemetri-CSV sparas en gång per segment, först vid lås/behåll (v10.36). */
        var telemetrySaved = false
        var locked = false
        /** Sessionen stoppades medan segmentet pågick: exportera vid avslut. */
        var exportOnFinalize = false
        /** PiP-parning (v10.43): bak-/frontfil för samma segment. */
        var mainUri: android.net.Uri? = null
        var frontUri: android.net.Uri? = null
        /** Segmentet startades med dubbel kamera (v10.45): PiP-väntan
         *  ska bygga på detta, inte på aktuell kamerabindning vid
         *  avslut – bindningen kan ha ändrats/nollställts då. */
        var dualExpected: Boolean = false
        /** Bakexport som väntar på frontfilen för PiP-komposition. */
        var pendingMainExport: (() -> Unit)? = null
    }

    /**
     * Ett olåst buffertsegment vars HUD-export skjuts upp (v10.32): original
     * + sampel väntar här tills segmentet låses (SPARA/ryck), sessionen
     * stoppas, eller segmentet passerar 2 minuter och kastas oomkodat.
     */
    private class DeferredBufferExport(
        val sourceUri: android.net.Uri,
        val stabilization: RecordingStabilizer.Strength,
        val burnHud: Boolean,
        val keepOriginal: Boolean,
        val state: SegmentState,
        val outputTagOverride: String?,
        /** Segmentets sluttid – exportkopian ärver den, inte exportens sluttid. */
        val segmentCreatedAtMs: Long,
        /** Frontfilm för PiP i exporten (v10.43), null = ingen. */
        val pipUri: android.net.Uri? = null,
        /** Bakfilmens post (v10.45): PiP-väntan vid buffertstopp. */
        val isMain: Boolean = false,
    ) {
        val pending get() = BufferLogic.PendingBufferSegment(
            sourceUri.toString(), segmentCreatedAtMs, state.bufferWindowMs)
    }
    private val deferredBufferExports = mutableListOf<DeferredBufferExport>()

    /**
     * Telemetri för olåsta buffertsegment utan exportpost (HUD +
     * stabilisering av): sparas först om segmentet låses/behålls,
     * kastas annars med segmentet (v10.36).
     */
    private class PendingTelemetry(
        val sourceUri: android.net.Uri,
        val state: SegmentState,
        val segmentCreatedAtMs: Long,
    )
    private val pendingTelemetry = mutableListOf<PendingTelemetry>()
    /** Sant när användaren själv stoppade sessionen (behåll buffertfönstret låst). */
    private var sessionStoppedManually = false
    // Sent avslutade front-/extralinsfiler (v10.34): vilken session som
    // slutade, om användaren stoppade själv, och senaste låshändelse så
    // filer som avslutades efter låset ändå får lås + HUD-export.
    private var currentSessionId = 0
    private var endedSessionId = -1
    private var endedSessionManualStop = false
    private var lastBufferLockEventMs = 0L
    /** Original vars HUD-export pågår just nu (märks i filmlistan). */
    private val exportingSourceUris = mutableSetOf<String>()
    /**
     * Dubblettvakt (v10.42): segment som redan hanterats vid avslut.
     * Ett dubbelt Finalize-event för samma fil får aldrig registrera,
     * exportera eller spara telemetri en gång till.
     */
    private val handledFinalizedUris = LinkedHashSet<String>()
    /** Dubblettvakt (v10.42): bevisklipp byggs redan – dubbeltryck ger
     *  inte två paket (två filmkopior med samma namn i Videor-vyn). */
    private var evidencePackageInProgress = false
    /** Molnvalvet (v10.51, Pro): bevisklipp till privat molnutrymme. */
    private val cloudVault by lazy { CloudVault(this) }
    private val cloudExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "speedcam-cloud").apply { isDaemon = true }
    }
    /** Aktiviteten i förgrunden (v10.47): felpopup visas direkt eller köas. */
    private var activityResumed = false
    private var errorPopupShowing = false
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
    private var sessionBuffer = false
    /** Buffertfönstret sessionen startade med (v10.36, se ProLogic.sessionBufferMs). */
    private var sessionBufferMs = 0L
    private var bufferSaveActive = false
    private lateinit var saveButton: Button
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
                statusText.text = tr("Laddning ansluten – autostartar")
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
            lastLatitude = loc.latitude
            lastLongitude = loc.longitude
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
                // G-topp sedan förra GPS-sampel (v10.36): ögonblicksvärdet
                // missade ryck mellan samplen. Saknas sensor blir det
                // null/tomt fält, aldrig falsk 0.
                val g = if (::gForceView.isInitialized && gForceView.hasSensor) {
                    gForceView.consumePeakG()
                } else null
                // G-kraft i CSV:n (v10.35) så bevisklipp kan redovisa toppen.
                locationSamples.add(CsvLogic.formatRow(elapsed, loc.time, loc.latitude, loc.longitude, kmh, loc.accuracy, g))
                hudSamples.add(SpeedCamHudSample(elapsed, loc.latitude, loc.longitude, kmh ?: Double.NaN, g ?: 0f))
            }
        }
    }
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[Manifest.permission.CAMERA] == true) bindCamera()
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true || granted[Manifest.permission.ACCESS_COARSE_LOCATION] == true) startLocation()
        // Första start: guiden visas efter behörighetsfrågan, så
        // dialogerna inte krockar (v10.37).
        if (pendingOnboarding) {
            pendingOnboarding = false
            window.decorView.post { startOnboarding() }
        }
    }

    private val bluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.all { it }) {
            goProStatusText?.text = tr("Söker GoPro…")
            goPro().startScan()
        } else {
            goProStatusText?.text = tr("Bluetooth-behörighet nekades – GoPro kan inte sökas")
        }
    }

    private val goProImportLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importGoProVideo(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appLanguage = LanguageStore.effective(this)
        if (appLanguage.rtl) {
            window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        // Nyinstallation eller uppgradering? Befintliga data (Oleg)
        // ska aldrig tvingas genom startguiden (v10.37).
        // Billing-cachen (pro_entitlement) räknas inte (v10.38): den
        // skrivs vid varje start, så en avbruten första guide skulle
        // annars räknas som uppgradering och guiden försvinna för alltid.
        val hasExistingData = OnboardingLogic.hasExistingData(
            hasVideoSettings = videoPrefs().all.isNotEmpty(),
            hasCameraSettings =
                getSharedPreferences("speedcam_camera", MODE_PRIVATE).all.isNotEmpty(),
            hasSegmentIndex =
                getSharedPreferences("segment_index", MODE_PRIVATE).all.isNotEmpty(),
        )
        pendingOnboarding = OnboardingLogic.shouldShow(
            LanguageStore.onboardingDone(this), hasExistingData)
        if (hasExistingData && !LanguageStore.onboardingDone(this)) {
            LanguageStore.setOnboardingDone(this)
        }
        ensureProfilesMigrated()
        dualEnabled = videoPrefs().getBoolean("dual_enabled", true)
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
            text = tr("Kamera startar…")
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
            text = tr("STARTA INSPELNING")
            textSize = 14f
            letterSpacing = 0.06f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(18), 0, dp(18), 0)
            stateListAnimator = null
            background = rounded(Color.parseColor("#D8323F"), dp(18).toFloat())
            elevation = dp(3).toFloat()
            setOnClickListener { if (sessionActive || recording != null) stopRecording(manualStop = true) else startRecording() }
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

        // Fokusindikator (v10.33): ring på tryckpunkten som bleknar bort.
        focusRing = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), Color.parseColor("#FFD54F"))
            }
            visibility = View.GONE
            isClickable = false
        }
        root.addView(focusRing, FrameLayout.LayoutParams(dp(72), dp(72)))
        // Tryck på förhandsvisningen = fokus där. Knappar och paneler
        // ligger ovanpå och tar sina egna tryck först, så det här
        // krockar inte med befintliga kontroller.
        previewView.setOnTouchListener { view, event ->
            if (event.action == android.view.MotionEvent.ACTION_UP &&
                !blackScreenEnabled && view.width > 0 && view.height > 0 &&
                !isInsidePip(event.x, event.y)
            ) {
                onPreviewTap(event.x, event.y)
            }
            true
        }

        frameText = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 13f; setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.08f; setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        root.addView(frameText, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            marginStart = dp(18); topMargin = dp(62)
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
        profileText = TextView(this).apply {
            textSize = 9f
            letterSpacing = 0.08f
            setTextColor(Color.parseColor("#8FD3FF"))
        }
        brand.addView(profileText)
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
            text = tr("KM/H  ·  GPS SÖKER")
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
            contentDescription = tr("Hastighetsgräns")
        }
        root.addView(speedLimitText, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.TOP or Gravity.START).apply {
            topMargin = dp(100); marginStart = dp(16)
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
            topMargin = dp(103); marginEnd = dp(16)
        })

        cameraModeButton = Button(this).apply {
            text = if (dualEnabled) tr("DUBBEL PÅ") else tr("DUBBEL AV")
            isAllCaps = false
            setOnClickListener {
                if (recording == null) {
                    dualEnabled = !dualEnabled
                    videoPrefs().edit().putBoolean("dual_enabled", dualEnabled).apply()
                    bindCamera()
                }
            }
        }
        lensButton = Button(this).apply {
            text = tr("LINS")
            isAllCaps = false
            setOnClickListener { showCameraLensPicker() }
        }
        styleUtilityButton(cameraModeButton)
        styleUtilityButton(lensButton)
        val recentVideosButton = Button(this).apply {
            text = tr("FILMER")
            isAllCaps = false
            setOnClickListener { showRecentVideos() }
        }
        styleUtilityButton(recentVideosButton)
        val settingsButton = Button(this).apply {
            text = tr("⚙  INSTÄLLNINGAR")
            isAllCaps = false
            setOnClickListener { showSettingsMenu() }
        }
        styleUtilityButton(settingsButton)
        parkingButton = Button(this).apply {
            text = tr("🅿 PARKERINGSVAKT AV")
            isAllCaps = false
            setOnClickListener { toggleParkingGuard() }
        }
        styleUtilityButton(parkingButton)
        // En rad, aldrig radbrytning (v10.41): PARKERINGSVAKT AV
        // bröts till två rader och andra raden klipptes av knappens
        // fasta höjd i Olegs telefontest. Mindre text + ellips vid
        // långa översättningar i stället för klippning. (Linsknappen
        // ska däremot få vara flerradig.)
        parkingButton.maxLines = 1
        parkingButton.isSingleLine = true
        // Hela texten ska synas (v10.43): auto-size krymper texten
        // i stället för ellips "..." som i Olegs skärmbild.
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
            parkingButton, 7, 10, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        parkingButton.setPadding(dp(2), 0, dp(2), 0)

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
        saveButton = Button(this).apply {
            text = tr("💾 SPARA")
            isAllCaps = false
            setOnClickListener { saveBufferEvent(incident = false) }
        }
        styleUtilityButton(saveButton)
        secondRow.addView(settingsButton, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(6) })
        secondRow.addView(saveButton, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(6) })
        secondRow.addView(parkingButton, LinearLayout.LayoutParams(0, dp(46), 1f))
        bottomPanel.addView(secondRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        bottomPanel.addView(recordButton, LinearLayout.LayoutParams(-1, dp(54)))
        root.addView(bottomPanel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            leftMargin = dp(12); rightMargin = dp(12); bottomMargin = dp(18)
        })

        miniMap = RoadMiniMapView(this)
        gForceView = GForceOverlayView(this)
        // marginStart/marginEnd (v10.38) så marginalen följer sidan
        // även i RTL (arabiska) i stället för att hamna mot fel kant.
        root.addView(miniMap, FrameLayout.LayoutParams(dp(118), dp(118), Gravity.BOTTOM or Gravity.START).apply {
            marginStart = dp(14); bottomMargin = dp(205)
        })
        root.addView(gForceView, FrameLayout.LayoutParams(dp(80), dp(80), Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(18); bottomMargin = dp(224)
        })

        blackScreenOverlay = View(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isClickable = true
            contentDescription = tr("Tryck för att visa SpeedCam igen")
            setOnClickListener { restoreCameraScreen() }
        }
        root.addView(blackScreenOverlay, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        updateProfileLabel()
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
        // Notisens SPARA/STOPPA (v10.43) går samma väg som knapparna.
        // Ny instans under pågående bakgrundsinspelning (v10.49):
        // skriv inte över notishandlers som pekar på den gamla
        // instansen som äger sessionen.
        if (!sessionRunning) {
            RecordingService.saveHandler = { runOnUiThread { saveBufferEvent(incident = false) } }
            RecordingService.stopHandler = {
                runOnUiThread { if (sessionActive || recording != null) stopRecording(manualStop = true) }
            }
        }
        refreshGuardService()
        // Verifiera Pro-köp mot Google Play (cachen gäller offline).
        billingManager.start()
    }

    private fun setRecordingUi(active: Boolean) {
        recordButton.text = when { active && sessionBuffer -> tr("STOPPA BUFFERT"); active -> tr("STOPPA INSPELNING"); bufferModeEnabled() -> trf("STARTA BUFFERT (%d MIN)", bufferMinutes()); else -> tr("STARTA INSPELNING") }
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

    /**
     * Inställningar grupperade i sektioner med mörka kort (v10.43,
     * Olegs önskemål: snyggare och mindre rörigt än den platta
     * listan). Alla befintliga funktioner kvar, bara struktur:
     * rubrik + rad med ikon, titel, undertext med aktuellt värde
     * där det är enkelt, och chevron. Skrollbar så sista posterna
     * aldrig klipps.
     */
    private fun showSettingsMenu() {
        val dialog = AlertDialog.Builder(this).create()
        fun row(icon: String, title: String, subtitle: String?, action: () -> Unit): View {
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            texts.addView(TextView(this).apply {
                text = title; textSize = 15f; setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
            })
            if (!subtitle.isNullOrBlank()) texts.addView(TextView(this).apply {
                text = subtitle; textSize = 12f
                setTextColor(Color.parseColor("#9AA0AE"))
            })
            return LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = rounded(Color.parseColor("#1C1F27"), dp(14).toFloat(),
                    Color.parseColor("#303F424B"), dp(1))
                isClickable = true
                setOnClickListener { dialog.dismiss(); action() }
                addView(TextView(this@MainActivity).apply {
                    text = icon; textSize = 18f
                    layoutParams = LinearLayout.LayoutParams(dp(36), -2)
                })
                addView(texts)
                addView(TextView(this@MainActivity).apply {
                    text = "›"; textSize = 20f
                    setTextColor(Color.parseColor("#9AA0AE"))
                })
            }
        }
        fun section(title: String): View = TextView(this).apply {
            text = title.uppercase()
            textSize = 11f; letterSpacing = 0.14f
            setTextColor(Color.parseColor("#8FD3FF"))
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(4), dp(16), dp(4), dp(6))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(16))
            setBackgroundColor(Color.parseColor("#111319"))
            fun addRow(icon: String, title: String, subtitle: String?, action: () -> Unit) {
                addView(row(icon, title, subtitle, action),
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
            addView(section(tr("Kamera & video")))
            addRow("🎥", tr("Videokvalitet och filstorlek"), null) { showVideoQualitySettings() }
            addRow("📷", tr("Kamera: stabilisering, linser och kvalitet"),
                if (dualEnabled) tr("DUBBEL PÅ") else tr("DUBBEL AV")) { showCameraSettings() }
            addRow("🔭", tr("Välj kamera och lins"), lensButton.text.toString()) { showCameraLensPicker() }
            addRow("🧭", tr("Originalvideo och HUD-export"),
                if (videoPrefs().getBoolean("pip_enabled", PipLogic.DEFAULT_ENABLED))
                    tr("Bild-i-bild i exporten på") else tr("Bild-i-bild i exporten av")) { showExportSettings() }
            addRow("🎬", tr("Externa kameror"),
                if (goProBle?.isConnected == true) tr("GoPro ansluten ✓")
                else if (goProSyncEnabled()) tr("GoPro-synk på") else tr("GoPro-synk av")) { showGoProSettings() }
            addView(section(tr("Inspelning & buffert")))
            addRow("⏺", tr("Dashcam: segment, loop och hastighetsvarning"),
                trf("Buffert %d min", bufferMinutes())) { showDashcamSettings() }
            addRow("🎙", tr("Röststyrning"),
                if (videoPrefs().getBoolean("voice_control", false)) tr("På") else tr("Av")) { showVoiceSettings() }
            addRow("🆘", tr("Olyckslarm (Pro)"),
                if (videoPrefs().getBoolean("emergency_alert", false)) tr("På") else tr("Av")) { showEmergencySettings() }
            addRow("⬛", tr("Svart skärm under inspelning"), null) { toggleBlackScreen() }
            addView(section(tr("Vakt & varningar")))
            addRow("🛡", tr("Vakt: autostart, parkering och fartkameror"),
                if (parkingGuardActive) tr("🅿 PARKERINGSVAKT PÅ") else null) { showGuardSettings() }
            addView(section(tr("Filmer & delning")))
            addRow("🎞", tr("Senaste filmerna"), null) { showRecentVideos() }
            addRow("📤", tr("Dela senaste video"), null) { shareLatestVideo() }
            addRow("🗺", tr("Resedagbok och GPX"), null) { showTripLog() }
            addRow("☁", tr("Molnvalv (Pro)"),
                when {
                    !cloudVault.configured -> tr("Inte aktiverat ännu")
                    !cloudVault.signedIn -> tr("Inte inloggad")
                    cloudVault.enabled -> tr("På")
                    else -> tr("Av")
                }) { showCloudSettings() }
            addRow("📡", tr("Livestream-inställningar"), null) { showLiveSettings() }
            addView(section(tr("App")))
            addRow("🌐", tr("Språk"), LanguageStore.choice(this@MainActivity).nativeName) { showLanguageSettings() }
            addRow("👤", tr("Profiler"), activeProfile().name) { showProfiles() }
            addRow("🧭", tr("Startguide"), null) { startOnboarding() }
            addRow("⭐", "SpeedCam Pro",
                if (isPro()) tr("SpeedCam Pro är aktivt ✓") else "49 kr/mån · 399 kr/år") { showProScreen() }
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#111319"))
            addView(content)
        }
        dialog.setTitle(tr("Inställningar"))
        dialog.setView(scroll)
        dialog.setButton(AlertDialog.BUTTON_NEGATIVE, tr("Stäng")) { _, _ -> }
        dialog.show()
    }

    // ---- Språk, profiler och startguide (v10.37) ----

    /** Läser profiler + aktiv id; migrerar befintliga inställningar vid behov. */
    private fun loadProfiles(): Pair<List<UserProfile>, String> {
        val prefs = profilePrefs()
        val (profiles, activeId) = ProfileLogic.ensureProfiles(
            prefs.getString("profiles", null),
            prefs.getString("active_profile", null),
            snapshotCurrentSettings(),
            tr("Standard"),
            Triple(tr("Bil"), tr("Motorcykel"), tr("Parkering")),
        )
        saveProfiles(profiles, activeId)
        return profiles to activeId
    }

    private fun ensureProfilesMigrated() {
        loadProfiles()
    }

    private fun saveProfiles(profiles: List<UserProfile>, activeId: String) {
        profilePrefs().edit()
            .putString("profiles", ProfileLogic.encodeProfiles(profiles))
            .putString("active_profile", activeId)
            .apply()
    }

    private fun activeProfile(): UserProfile {
        val (profiles, activeId) = loadProfiles()
        return profiles.firstOrNull { it.id == activeId } ?: profiles.first()
    }

    /** Nuvarande inställningar som typade profilvärden (globala val ingår aldrig). */
    private fun snapshotCurrentSettings(): Map<String, String> {
        val result = mutableMapOf<String, String>()
        for ((file, keys) in ProfileLogic.PROFILE_KEYS) {
            val all = getSharedPreferences(file, MODE_PRIVATE).all
            for (key in keys) {
                val value = all[key] ?: continue
                ProfileLogic.encodeValue(value)?.let { result["$file:$key"] = it }
            }
        }
        return result
    }

    /**
     * Tillämpar en profils inställningar. Profilnycklar som saknas i
     * profilen tas bort så standardvärden gäller; globala val (språk,
     * Pro/testupplåsning) rörs aldrig. Pro-lås gäller fortfarande:
     * sparade maxval används nedgraderat utan Pro (ProLogic).
     */
    private fun applyProfileSettings(settings: Map<String, String>) {
        val filtered = ProfileLogic.filterProfileSettings(settings)
        for ((file, keys) in ProfileLogic.PROFILE_KEYS) {
            val editor = getSharedPreferences(file, MODE_PRIVATE).edit()
            for (key in keys) {
                val raw = filtered["$file:$key"]
                val value = raw?.let { ProfileLogic.decodeValue(it) }
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is String -> editor.putString(key, value)
                    else -> editor.remove(key)
                }
            }
            editor.apply()
        }
        dualEnabled = videoPrefs().getBoolean("dual_enabled", true)
        cameraModeButton.text = if (dualEnabled) tr("DUBBEL PÅ") else tr("DUBBEL AV")
        updateProfileLabel()
        updateHud()
        setRecordingUi(recording != null)
        // Vaktsynk (v10.38): har nya profilen parkeringsläge av ska en
        // armerad vakt stängas av, annars förblir sensorn armerad och
        // blockerar autostart trots att profilen säger av.
        val parkingMode = videoPrefs().getBoolean(
            SettingsLogic.KEY_PARKING_MODE, SettingsLogic.DEFAULT_PARKING_MODE)
        if (ChangeGuardLogic.guardActionAfterProfileApply(
                parkingMode, parkingGuardActive,
                recording != null || sessionActive,
            ) == ChangeGuardLogic.GuardAction.STOP_GUARD
        ) {
            stopParkingGuard()
        } else {
            refreshGuardService()
        }
        if (recording == null && !sessionActive) bindCamera()
    }

    private fun updateProfileLabel() {
        if (::profileText.isInitialized) {
            profileText.text = trf("Profil: %s", activeProfile().name)
        }
    }

    /** Sparar nuvarande inställningar i aktiva profilen. */
    private fun persistActiveProfileSnapshot() {
        val (profiles, activeId) = loadProfiles()
        val updated = profiles.map {
            if (it.id == activeId) it.copy(settings = snapshotCurrentSettings()) else it
        }
        saveProfiles(updated, activeId)
    }

    /** Tillstånd för ChangeGuardLogic: får språk/profil/guide bytas nu? (v10.38) */
    private fun changeGuardState() = ChangeGuardLogic.State(
        recording = recording != null,
        sessionActive = sessionActive,
        frontFinalizing = frontRecording != null,
        extraFinalizing = extraCaptures.any { it.recording != null },
        parkingGuardActive = parkingGuardActive,
        pendingExports = pendingExports,
    )

    /** Visar varför ett byte blockeras; sant om det är blockerat. */
    private fun toastIfBlocked(
        block: ChangeGuardLogic.Block,
        recordingMessage: String,
    ): Boolean {
        if (block == ChangeGuardLogic.Block.NONE) return false
        val message = when (block) {
            ChangeGuardLogic.Block.RECORDING -> recordingMessage
            ChangeGuardLogic.Block.FINALIZING ->
                tr("Vänta tills inspelningen avslutats helt först")
            ChangeGuardLogic.Block.PARKING_GUARD ->
                tr("Stäng av parkeringsvakten först")
            ChangeGuardLogic.Block.EXPORTING ->
                tr("Vänta tills videoexporten är klar först")
            ChangeGuardLogic.Block.NONE -> return false
        }
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        return true
    }

    private fun switchToProfile(targetId: String) {
        if (toastIfBlocked(
                ChangeGuardLogic.profileSwitchBlock(changeGuardState()),
                tr("Stoppa inspelningen innan du byter profil"),
            )
        ) return
        val (profiles, activeId) = loadProfiles()
        if (targetId == activeId) return
        val (updated, settings) = ProfileLogic.switchProfile(
            profiles, activeId, targetId, snapshotCurrentSettings())
        saveProfiles(updated, targetId)
        applyProfileSettings(settings)
        Toast.makeText(
            this, trf("Profil: %s", activeProfile().name), Toast.LENGTH_SHORT,
        ).show()
    }

    private fun showLanguageSettings() {
        // Språkbyte återskapar aktiviteten: blockeras även av aktiv
        // parkeringsvakt, pågående export och front-/extralinsavslut,
        // annars försvinner vakt/exportskydd tyst (v10.38).
        if (toastIfBlocked(
                ChangeGuardLogic.languageSwitchBlock(changeGuardState()),
                tr("Stoppa inspelningen först"),
            )
        ) return
        val languages = AppLanguage.entries
        val labels = languages.map { language ->
            if (language == AppLanguage.SYSTEM) {
                // Systemets språk, aldrig Locale.getDefault() (v10.38).
                tr("Systemstandard") + " (" +
                    LanguageStore.systemDefaultLanguage().nativeName + ")"
            } else language.nativeName
        }.toTypedArray()
        val selected = languages.indexOf(LanguageStore.choice(this)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(tr("Välj språk"))
            .setSingleChoiceItems(labels, selected) { dialog, index ->
                // Omkontroll (v10.38): autostart/vakt/export kan ha
                // börjat medan dialogen var öppen.
                if (toastIfBlocked(
                        ChangeGuardLogic.languageSwitchBlock(changeGuardState()),
                        tr("Stoppa inspelningen först"),
                    )
                ) {
                    dialog.dismiss()
                    return@setSingleChoiceItems
                }
                LanguageStore.setChoice(this, languages[index])
                appLanguage = LanguageStore.effective(this)
                Toast.makeText(this, tr("Språk sparat"), Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                // Återskapa så hela UI:t (inkl. RTL för arabiska) byter språk.
                recreate()
            }
            .setNegativeButton(tr("Stäng"), null)
            .show()
    }

    private fun showProfiles() {
        val (profiles, activeId) = loadProfiles()
        var dialog: AlertDialog? = null
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(4))
        }
        layout.addView(TextView(this).apply {
            text = tr("Profilen sparar dina inställningar. Du kan byta profil när som helst i inställningarna.")
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, 0, 0, dp(10))
        })
        profiles.forEach { profile ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val nameButton = Button(this).apply {
                text = (if (profile.id == activeId) "✓ " else "") + profile.name
                isAllCaps = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setOnClickListener {
                    dialog?.dismiss()
                    switchToProfile(profile.id)
                }
            }
            row.addView(nameButton, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(Button(this).apply {
                text = "✎"
                contentDescription = tr("Byt namn")
                setOnClickListener {
                    dialog?.dismiss()
                    renameProfileDialog(profile)
                }
            })
            row.addView(Button(this).apply {
                text = "🗑"
                contentDescription = tr("Ta bort profil")
                setOnClickListener {
                    dialog?.dismiss()
                    confirmDeleteProfile(profile)
                }
            })
            layout.addView(row)
        }
        layout.addView(Button(this).apply {
            text = tr("Ny profil")
            isAllCaps = false
            setOnClickListener {
                dialog?.dismiss()
                createProfileDialog()
            }
        })
        val scroll = ScrollView(this).apply { addView(layout) }
        dialog = AlertDialog.Builder(this)
            .setTitle(tr("Profiler"))
            .setView(scroll)
            .setNegativeButton(tr("Stäng"), null)
            .create()
        dialog.show()
    }

    private fun createProfileDialog() {
        val input = EditText(this).apply {
            hint = tr("Profilnamn")
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Ny profil"))
            .setView(input)
            .setNegativeButton(tr("Avbryt"), null)
            .setPositiveButton(tr("Skapa")) { _, _ ->
                val name = ProfileLogic.sanitizeName(input.text?.toString())
                val (profiles, activeId) = loadProfiles()
                when {
                    name.isEmpty() -> showProfiles()
                    ProfileLogic.nameTaken(profiles, name) -> Toast.makeText(
                        this, tr("En profil med det namnet finns redan"), Toast.LENGTH_LONG,
                    ).show()
                    else -> {
                        // Ny profil utgår från nuvarande inställningar och aktiveras.
                        persistActiveProfileSnapshot()
                        val (current, _) = loadProfiles()
                        val profile = UserProfile(
                            ProfileLogic.nextId(current), name, snapshotCurrentSettings())
                        saveProfiles(current + profile, profile.id)
                        updateProfileLabel()
                        Toast.makeText(this, tr("Profil sparad"), Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun renameProfileDialog(profile: UserProfile) {
        val input = EditText(this).apply {
            hint = tr("Profilnamn")
            setSingleLine(true)
            setText(profile.name)
            setSelection(profile.name.length)
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Byt namn"))
            .setView(input)
            .setNegativeButton(tr("Avbryt"), null)
            .setPositiveButton(tr("Spara")) { _, _ ->
                val name = ProfileLogic.sanitizeName(input.text?.toString())
                val (profiles, activeId) = loadProfiles()
                when {
                    name.isEmpty() -> showProfiles()
                    ProfileLogic.nameTaken(profiles, name, exceptId = profile.id) ->
                        Toast.makeText(
                            this, tr("En profil med det namnet finns redan"), Toast.LENGTH_LONG,
                        ).show()
                    else -> {
                        saveProfiles(
                            profiles.map { if (it.id == profile.id) it.copy(name = name) else it },
                            activeId,
                        )
                        updateProfileLabel()
                        Toast.makeText(this, tr("Profil sparad"), Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    /** Bekräftelse före radering (v10.38): feltryck ska inte radera en profil. */
    private fun confirmDeleteProfile(profile: UserProfile) {
        val (profiles, activeId) = loadProfiles()
        if (profiles.size <= 1) {
            Toast.makeText(
                this, tr("Minst en profil måste finnas"), Toast.LENGTH_LONG,
            ).show()
            return
        }
        if (toastIfBlocked(
                ChangeGuardLogic.deleteProfileBlock(
                    profile.id == activeId, changeGuardState()),
                tr("Stoppa inspelningen innan du byter profil"),
            )
        ) return
        val message = if (profile.id == activeId) {
            val next = profiles.first { it.id != profile.id }
            trf("Profilen tas bort och %s blir aktiv profil.", next.name)
        } else {
            tr("Profilen och dess inställningar tas bort.")
        }
        AlertDialog.Builder(this)
            .setTitle(trf("Ta bort profilen %s?", profile.name))
            .setMessage(message)
            .setNegativeButton(tr("Avbryt"), null)
            .setPositiveButton(tr("Ta bort")) { _, _ -> deleteProfile(profile) }
            .show()
    }

    private fun deleteProfile(profile: UserProfile) {
        val (profiles, activeId) = loadProfiles()
        if (profiles.size <= 1) {
            Toast.makeText(
                this, tr("Minst en profil måste finnas"), Toast.LENGTH_LONG,
            ).show()
            return
        }
        if (toastIfBlocked(
                ChangeGuardLogic.deleteProfileBlock(
                    profile.id == activeId, changeGuardState()),
                tr("Stoppa inspelningen innan du byter profil"),
            )
        ) return
        val remaining = profiles.filter { it.id != profile.id }
        if (profile.id == activeId) {
            val next = remaining.first()
            saveProfiles(remaining, next.id)
            applyProfileSettings(next.settings)
        } else {
            saveProfiles(remaining, activeId)
        }
        Toast.makeText(this, tr("Profil borttagen"), Toast.LENGTH_SHORT).show()
    }

    // ---- Startguide (onboarding) ----

    private var obLensMode = 0
    private var obQuality = 1
    private var obBufferOn = true
    private var obBufferMinutes = 2
    private var obAutostart = false
    private var obCameraWarning = true
    private var obSpeedWarning = true

    private fun startOnboarding() {
        // Guiden kan byta språk och profil och återskapar aktiviteten
        // vid språkbyte: blockeras som språkbyte (v10.38), annars kan
        // en inspelning stoppas mitt i eller vakten försvinna tyst.
        if (toastIfBlocked(
                ChangeGuardLogic.onboardingBlock(changeGuardState()),
                tr("Stoppa inspelningen först"),
            )
        ) return
        onboardingStep = OnboardingLogic.STEP_LANGUAGE
        onboardingProfileName = activeProfile().name
        onboardingStagedLanguage = LanguageStore.choice(this)
        onboardingSettingsProfileName = onboardingProfileName
        initOnboardingSettingsFromPrefs()
        showOnboardingStep()
    }

    private fun onboardingSettingsFromPrefs(): OnboardingLogic.Settings {
        val prefs = videoPrefs()
        return OnboardingLogic.Settings(
            lensMode = rawLensMode().ordinal,
            quality = RecordingQualityLevel.fromPref(
                prefs.getInt("quality_level", 1)).ordinal,
            bufferOn = prefs.getBoolean("buffer_mode", true),
            bufferMinutes = bufferMinutesPref(),
            autostartDrive = prefs.getBoolean(
                SettingsLogic.KEY_AUTOSTART_DRIVE, SettingsLogic.DEFAULT_AUTOSTART_DRIVE),
            cameraWarning = prefs.getBoolean(
                SettingsLogic.KEY_CAMERA_WARNING, SettingsLogic.DEFAULT_CAMERA_WARNING),
            speedWarning = prefs.getBoolean(
                SettingsLogic.KEY_SPEED_WARNING, SettingsLogic.DEFAULT_SPEED_WARNING),
        )
    }

    private fun applyOnboardingSettings(settings: OnboardingLogic.Settings) {
        obLensMode = settings.lensMode
        obQuality = settings.quality
        obBufferOn = settings.bufferOn
        obBufferMinutes = settings.bufferMinutes
        obAutostart = settings.autostartDrive
        obCameraWarning = settings.cameraWarning
        obSpeedWarning = settings.speedWarning
    }

    private fun initOnboardingSettingsFromPrefs() {
        applyOnboardingSettings(onboardingSettingsFromPrefs())
    }

    /**
     * Steg 3:s förval för det staged profilvalet (v10.38): befintlig
     * annan profil ger sina sparade inställningar som förval utan att
     * profilen tillämpas – det sker först vid Klart. Oförändrat namn
     * behåller användarens steg-3-ändringar vid Tillbaka/Nästa.
     */
    private fun initOnboardingSettingsForStagedProfile() {
        if (onboardingSettingsProfileName == onboardingProfileName) return
        onboardingSettingsProfileName = onboardingProfileName
        val (profiles, activeId) = loadProfiles()
        val existing = profiles.firstOrNull {
            it.name.equals(onboardingProfileName, ignoreCase = true)
        }
        if (existing != null && existing.id != activeId) {
            applyOnboardingSettings(
                OnboardingLogic.settingsFromProfile(
                    existing.settings, onboardingSettingsFromPrefs()))
        } else {
            initOnboardingSettingsFromPrefs()
        }
    }

    private fun showOnboardingStep() {
        onboardingDialog?.dismiss()
        // Guiden visas på det staged språkvalet (v10.38) så användaren
        // ser språket direkt, men valet sparas först vid Klart.
        val obLanguage = L10n.resolve(
            onboardingStagedLanguage, LanguageStore.systemLanguageCode())
        fun obTr(source: String): String = L10n.translate(obLanguage, source)
        fun obTrf(template: String, vararg args: Any?): String =
            L10n.format(obLanguage, template, *args)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
        }
        val title = when (onboardingStep) {
            OnboardingLogic.STEP_LANGUAGE ->
                obTr("Välkommen till SpeedCam GPS") + "\n" + obTr("Steg 1: Språk")
            OnboardingLogic.STEP_PROFILE -> obTr("Steg 2: Profil")
            OnboardingLogic.STEP_SETTINGS -> obTr("Steg 3: Inställningar")
            else -> obTr("Steg 4: Klart")
        }
        when (onboardingStep) {
            OnboardingLogic.STEP_LANGUAGE -> {
                AppLanguage.entries.forEach { language ->
                    val label = if (language == AppLanguage.SYSTEM) {
                        obTr("Systemstandard") + " (" +
                            LanguageStore.systemDefaultLanguage().nativeName + ")"
                    } else language.nativeName
                    layout.addView(android.widget.RadioButton(this).apply {
                        text = label
                        isChecked = language == onboardingStagedLanguage
                        textSize = 16f
                        setOnClickListener {
                            // Staged (v10.38): sparas först vid Klart,
                            // Hoppa över lämnar språket orört.
                            onboardingStagedLanguage = language
                            showOnboardingStep()
                        }
                    })
                }
            }
            OnboardingLogic.STEP_PROFILE -> {
                layout.addView(TextView(this).apply {
                    text = obTr("Profilen sparar dina inställningar. Du kan byta profil när som helst i inställningarna.")
                    textSize = 14f
                    setPadding(0, 0, 0, dp(10))
                })
                layout.addView(EditText(this).apply {
                    id = android.R.id.edit
                    hint = obTr("Profilnamn")
                    setSingleLine(true)
                    setText(onboardingProfileName)
                    setSelection(onboardingProfileName.length)
                })
            }
            OnboardingLogic.STEP_SETTINGS -> {
                val pro = isPro()
                fun spinner(labels: Array<String>, selected: Int) =
                    android.widget.Spinner(this).apply {
                        adapter = android.widget.ArrayAdapter(
                            this@MainActivity,
                            android.R.layout.simple_spinner_dropdown_item, labels)
                        setSelection(selected.coerceIn(0, labels.lastIndex))
                    }
                fun label(text: String) = TextView(this).apply {
                    this.text = text
                    setPadding(0, dp(10), 0, 0)
                }
                val lensSpinner = spinner(
                    arrayOf(
                        obTr("Vald lins"),
                        ProLogic.lockLabel(
                            obTr("Alla linser samtidigt (egna filer)"),
                            ProLogic.lensModeLocked(LensMode.ALL, pro)),
                        obTr("Auto: bästa linsen"),
                    ), obLensMode)
                lensSpinner.id = 1001
                val qualitySpinner = spinner(
                    arrayOf(
                        obTr("Standard (enligt videokvalitet)"),
                        obTr("Hög (1080p)"),
                        ProLogic.lockLabel(
                            obTr("Max (4K om telefonen klarar)"),
                            ProLogic.qualityLocked(RecordingQualityLevel.MAX, pro)),
                    ), obQuality)
                qualitySpinner.id = 1002
                val bufferSpinner = spinner(
                    arrayOf(
                        obTr("Buffert 2 minuter"),
                        ProLogic.lockLabel(
                            obTr("Buffert 5 minuter"),
                            ProLogic.bufferChoiceLocked(ProLogic.PRO_BUFFER_MINUTES, pro)),
                    ),
                    ProLogic.BUFFER_MINUTE_CHOICES.indexOf(obBufferMinutes).coerceAtLeast(0))
                bufferSpinner.id = 1003
                layout.addView(label(obTr("Kameraläge")))
                layout.addView(lensSpinner)
                layout.addView(label(obTr("Kvalitet")))
                layout.addView(qualitySpinner)
                layout.addView(android.widget.CheckBox(this).apply {
                    id = 1004
                    text = obTr("Buffert på")
                    isChecked = obBufferOn
                    textSize = 16f
                })
                layout.addView(label(obTr("Buffertlängd")))
                layout.addView(bufferSpinner)
                layout.addView(android.widget.CheckBox(this).apply {
                    id = 1005
                    text = obTr("Autostart vid körning")
                    isChecked = obAutostart
                    textSize = 16f
                })
                layout.addView(android.widget.CheckBox(this).apply {
                    id = 1006
                    text = obTr("Fartkameravarningar")
                    isChecked = obCameraWarning
                    textSize = 16f
                })
                layout.addView(android.widget.CheckBox(this).apply {
                    id = 1007
                    text = obTr("Hastighetsvarning")
                    isChecked = obSpeedWarning
                    textSize = 16f
                })
            }
            else -> {
                layout.addView(TextView(this).apply {
                    text = obTr("Allt klart! Appen är redo att användas.") + "\n\n" +
                        obTrf("Profil: %s", onboardingProfileName) + "\n" +
                        obTr("Språk") + ": " + obLanguage.nativeName
                    textSize = 15f
                })
            }
        }
        val scroll = ScrollView(this).apply { addView(layout) }
        val builder = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(scroll)
            .setCancelable(false)
        if (onboardingStep > OnboardingLogic.STEP_LANGUAGE) {
            builder.setNeutralButton(obTr("Tillbaka")) { _, _ ->
                captureOnboardingStep(layout)
                onboardingStep = OnboardingLogic.previousStep(onboardingStep)
                showOnboardingStep()
            }
        }
        builder.setNegativeButton(obTr("Hoppa över")) { _, _ -> finishOnboarding(save = false) }
        builder.setPositiveButton(
            if (OnboardingLogic.isLastStep(onboardingStep)) obTr("Klart") else obTr("Nästa")
        ) { _, _ ->
            captureOnboardingStep(layout)
            if (OnboardingLogic.isLastStep(onboardingStep)) {
                finishOnboarding(save = true)
            } else {
                if (onboardingStep == OnboardingLogic.STEP_PROFILE) {
                    // Staged (v10.38): profilen tillämpas först vid
                    // Klart; steg 3 får bara dess förval.
                    initOnboardingSettingsForStagedProfile()
                }
                onboardingStep = OnboardingLogic.nextStep(onboardingStep)
                showOnboardingStep()
            }
        }
        onboardingDialog = builder.create()
        onboardingDialog?.show()
    }

    /** Läser av guidens aktuella steg innan det byts. */
    private fun captureOnboardingStep(layout: LinearLayout) {
        when (onboardingStep) {
            OnboardingLogic.STEP_PROFILE -> {
                val input = layout.findViewById<EditText>(android.R.id.edit)
                val name = ProfileLogic.sanitizeName(input?.text?.toString())
                if (name.isNotEmpty()) onboardingProfileName = name
            }
            OnboardingLogic.STEP_SETTINGS -> {
                obLensMode = layout.findViewById<android.widget.Spinner>(1001)
                    ?.selectedItemPosition ?: obLensMode
                obQuality = layout.findViewById<android.widget.Spinner>(1002)
                    ?.selectedItemPosition ?: obQuality
                val bufferIndex = layout.findViewById<android.widget.Spinner>(1003)
                    ?.selectedItemPosition ?: 0
                obBufferMinutes = ProLogic.BUFFER_MINUTE_CHOICES
                    .getOrElse(bufferIndex) { 2 }
                obBufferOn = layout.findViewById<android.widget.CheckBox>(1004)
                    ?.isChecked ?: obBufferOn
                obAutostart = layout.findViewById<android.widget.CheckBox>(1005)
                    ?.isChecked ?: obAutostart
                obCameraWarning = layout.findViewById<android.widget.CheckBox>(1006)
                    ?.isChecked ?: obCameraWarning
                obSpeedWarning = layout.findViewById<android.widget.CheckBox>(1007)
                    ?.isChecked ?: obSpeedWarning
            }
        }
    }

    /**
     * Profilsteget, tillämpat först vid Klart (v10.38): befintligt
     * profilnamn aktiverar den profilen, nytt namn döper om aktiva.
     */
    private fun applyOnboardingProfile() {
        val name = ProfileLogic.sanitizeName(onboardingProfileName)
        if (name.isEmpty()) return
        val (profiles, activeId) = loadProfiles()
        val existing = profiles.firstOrNull { it.name.equals(name, ignoreCase = true) }
        when {
            existing != null && existing.id != activeId -> switchToProfile(existing.id)
            existing == null -> {
                saveProfiles(
                    profiles.map { if (it.id == activeId) it.copy(name = name) else it },
                    activeId,
                )
                updateProfileLabel()
            }
        }
        onboardingProfileName = activeProfile().name
    }

    private fun finishOnboarding(save: Boolean) {
        // Tillståndet kan ha ändrats medan guiden var öppen (autostart,
        // auto-vakt, export): Klart får då inte tillämpa staged val
        // mitt i inspelning/vakt/export. Dialogen blir kvar så
        // användaren kan vänta eller hoppa över (v10.38).
        if (save && toastIfBlocked(
                ChangeGuardLogic.onboardingBlock(changeGuardState()),
                tr("Stoppa inspelningen först"),
            )
        ) return
        onboardingDialog?.dismiss()
        onboardingDialog = null
        if (save) {
            // Staged profil tillämpas först nu, före steg-3-valen så
            // de sparas i rätt profil.
            applyOnboardingProfile()
            val pro = isPro()
            val editor = videoPrefs().edit()
                .putBoolean("buffer_mode", obBufferOn)
                .putBoolean(SettingsLogic.KEY_AUTOSTART_DRIVE, obAutostart)
                .putBoolean(SettingsLogic.KEY_CAMERA_WARNING, obCameraWarning)
                .putBoolean(SettingsLogic.KEY_SPEED_WARNING, obSpeedWarning)
            // Låsta Pro-val sparas inte utan Pro.
            if (!ProLogic.lensModeLocked(LensMode.fromPref(obLensMode), pro)) {
                editor.putInt("lens_mode", obLensMode)
            }
            if (!ProLogic.qualityLocked(RecordingQualityLevel.fromPref(obQuality), pro)) {
                editor.putInt("quality_level", obQuality)
            }
            if (!ProLogic.bufferChoiceLocked(obBufferMinutes, pro)) {
                editor.putInt("buffer_minutes", obBufferMinutes)
            }
            editor.apply()
            persistActiveProfileSnapshot()
            refreshGuardService()
            if (recording == null && !sessionActive) bindCamera()
            setRecordingUi(recording != null)
            // Staged språk tillämpas sist (v10.38).
            val languageChanged =
                onboardingStagedLanguage != LanguageStore.choice(this)
            if (languageChanged) {
                LanguageStore.setChoice(this, onboardingStagedLanguage)
                appLanguage = LanguageStore.effective(this)
            }
            LanguageStore.setOnboardingDone(this)
            updateProfileLabel()
            if (languageChanged) recreate()
        } else {
            // Hoppa över (v10.38): staged språk/profil/inställningar
            // tillämpas inte alls; guiden markeras bara som klar.
            LanguageStore.setOnboardingDone(this)
            updateProfileLabel()
        }
    }

    private fun showExportSettings() {
        val prefs = videoPrefs()
        val keepOriginal = android.widget.CheckBox(this).apply {
            text = tr("Behåll originalvideo efter export")
            isChecked = prefs.getBoolean(SettingsLogic.KEY_KEEP_ORIGINAL, SettingsLogic.DEFAULT_KEEP_ORIGINAL)
            textSize = 16f
        }
        val burnHud = android.widget.CheckBox(this).apply {
            text = tr("Bränn in GPS-HUD i exporterad video")
            isChecked = prefs.getBoolean(SettingsLogic.KEY_BURN_HUD, SettingsLogic.DEFAULT_BURN_HUD)
            textSize = 16f
        }
        val pipCheck = android.widget.CheckBox(this).apply {
            text = tr("Bild-i-bild: frontkamera i exporten")
            isChecked = prefs.getBoolean("pip_enabled", PipLogic.DEFAULT_ENABLED)
            textSize = 16f
        }
        val note = TextView(this).apply {
            text = tnote("note_export")
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(12), 0, 0)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
            addView(keepOriginal)
            addView(burnHud)
            addView(pipCheck)
            addView(note)
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Originalvideo och HUD-export"))
            .setView(layout)
            .setNegativeButton(tr("Avbryt"), null)
            .setPositiveButton(tr("Spara")) { _, _ ->
                prefs.edit()
                    .putBoolean(SettingsLogic.KEY_KEEP_ORIGINAL, keepOriginal.isChecked)
                    .putBoolean(SettingsLogic.KEY_BURN_HUD, burnHud.isChecked)
                    .putBoolean("pip_enabled", pipCheck.isChecked)
                    .apply()
                Toast.makeText(this, tr("Exportinställningar sparade"), Toast.LENGTH_SHORT).show()
            }
            .show()
    }


    private fun showDashcamSettings() {
        val prefs = videoPrefs()
        val segmentChoices = listOf(0, 1, 3, 5)
        val segmentLabels = arrayOf(tr("Av (en lång film)"), tr("1 minut"), tr("3 minuter"), tr("5 minuter"))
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
            text = tr("Varna vid hastighetsöverträdelse (ljud + färg)")
            isChecked = prefs.getBoolean(SettingsLogic.KEY_SPEED_WARNING, SettingsLogic.DEFAULT_SPEED_WARNING)
            textSize = 16f
        }
        val bufferCheck = android.widget.CheckBox(this).apply {
            text = tr("Buffertinspelning (raderar automatiskt om inget händer)")
            isChecked = prefs.getBoolean("buffer_mode", true)
            textSize = 16f
        }
        val pro = isPro()
        val bufferMinuteChoices = ProLogic.BUFFER_MINUTE_CHOICES
        val bufferSpinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf(
                    tr("Buffert 2 minuter"),
                    ProLogic.lockLabel(
                        tr("Buffert 5 minuter"),
                        ProLogic.bufferChoiceLocked(ProLogic.PRO_BUFFER_MINUTES, pro),
                    ),
                ),
            )
            setSelection(
                bufferMinuteChoices.indexOf(bufferMinutesPref()).coerceAtLeast(0))
        }
        val note = TextView(this).apply {
            text = tnote("note_dashcam")
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(12), 0, 0)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
            addView(TextView(this@MainActivity).apply { text = tr("Segmentlängd") })
            addView(segmentSpinner)
            addView(TextView(this@MainActivity).apply { text = tr("Loop-gräns för inspelningar") })
            addView(loopSpinner)
            addView(warningCheck)
            addView(bufferCheck)
            addView(TextView(this@MainActivity).apply { text = tr("Buffertlängd") })
            addView(bufferSpinner)
            addView(note)
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Dashcam: segment, loop och hastighetsvarning"))
            .setView(layout)
            .setNegativeButton(tr("Avbryt"), null)
            .setPositiveButton(tr("Spara")) { _, _ ->
                // Buffert 5 min kräver Pro; låst val sparas inte (v10.35).
                val chosenBufferMinutes =
                    bufferMinuteChoices[bufferSpinner.selectedItemPosition]
                // Läs om Pro vid sparning: ett köp kan ha blivit klart
                // medan dialogen var öppen (v10.36).
                val bufferLocked = ProLogic.bufferChoiceLocked(chosenBufferMinutes, isPro())
                val editor = prefs.edit()
                    .putInt(SettingsLogic.KEY_SEGMENT_MINUTES, segmentChoices[segmentSpinner.selectedItemPosition])
                    .putInt(SettingsLogic.KEY_LOOP_LIMIT_GB, loopChoices[loopSpinner.selectedItemPosition])
                    .putBoolean(SettingsLogic.KEY_SPEED_WARNING, warningCheck.isChecked)
                    .putBoolean("buffer_mode", bufferCheck.isChecked)
                if (!bufferLocked) editor.putInt("buffer_minutes", chosenBufferMinutes)
                editor.apply()
                updateHud()
                setRecordingUi(recording != null)
                if (bufferLocked) {
                    Toast.makeText(
                        this,
                        tr("Buffert 5 minuter kräver SpeedCam Pro 🔒"),
                        Toast.LENGTH_LONG,
                    ).show()
                    showProScreen()
                } else {
                    Toast.makeText(this, tr("Dashcam-inställningar sparade"), Toast.LENGTH_SHORT).show()
                }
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
        val autostartDrive = check(tr("Autostarta vid körning (över 15 km/h)"), "autostart_drive", false)
        val autostartCharge = check(tr("Autostarta när laddning ansluts"), "autostart_charge", false)
        val parking = check(tr("Parkeringsläge (vakt vid stillastående)"), "parking_mode", false)
        val cameraWarning = check(tr("Varna för fartkameror (OpenStreetMap)"), "camera_warning", true)
        val note = TextView(this).apply {
            text = tnote("note_guard") +
                if (lastParkingEventText.isNotEmpty()) "\n\n" + trf("Senaste parkeringsevent: %s", lastParkingEventText) else ""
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
            .setTitle(tr("Vakt: autostart, parkering och fartkameror"))
            .setView(layout)
            .setNegativeButton(tr("Avbryt"), null)
            .setPositiveButton(tr("Spara")) { _, _ ->
                prefs.edit()
                    .putBoolean(SettingsLogic.KEY_AUTOSTART_DRIVE, autostartDrive.isChecked)
                    .putBoolean(SettingsLogic.KEY_AUTOSTART_CHARGE, autostartCharge.isChecked)
                    .putBoolean(SettingsLogic.KEY_PARKING_MODE, parking.isChecked)
                    .putBoolean(SettingsLogic.KEY_CAMERA_WARNING, cameraWarning.isChecked)
                    .apply()
                if (!parking.isChecked && parkingGuardActive && recording == null) stopParkingGuard()
                refreshGuardService()
                startLocation()
                Toast.makeText(this, tr("Vaktinställningar sparade"), Toast.LENGTH_SHORT).show()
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
        // Annan instans äger en pågående session (v10.49): den här
        // instansens tomma fält får inte stoppa tjänsten/sessionen.
        if (sessionRunning && recording == null && !sessionActive &&
            !parkingGuardActive && mainCamera == null) return
        sessionRunning = recording != null || sessionActive || parkingGuardActive
        when {
            recording != null || sessionActive ->
                RecordingService.start(this, if (sessionParkingEvent) tr("Parkeringsevent spelas in 🔒") else tr("● Spelar in"))
            parkingGuardActive ->
                RecordingService.start(this, tr("🅿 Parkeringsvakt aktiv"))
            pendingExports > 0 ->
                RecordingService.start(this, tr("Exporterar video med inbränd HUD…"))
            guardFeaturesEnabled() ->
                RecordingService.start(this, tr("SpeedCam vaktar (autostart/parkering på)"))
            else -> RecordingService.stop(this)
        }
        if (::parkingButton.isInitialized) {
            parkingButton.text = if (parkingGuardActive) tr("🅿 VAKT PÅ") else tr("🅿 PARKERINGSVAKT AV")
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
                statusText.text = tr("Körning upptäckt – autostartar")
                startRecording(autoStarted = true)
            }
            AutoStartLogic.Action.STOP -> {
                statusText.text = tr("Stillastående – autostoppar")
                stopRecording()
            }
            AutoStartLogic.Action.NONE -> Unit
        }
        if (parkingGuardActive && recording == null && ParkingLogic.shouldLeaveGuard(kmh)) {
            stopParkingGuard()
            statusText.text = tr("Körning igen – vakten av")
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
            statusText.text = tr("Parkeringsvakt av")
        } else if (sessionActive || recording != null) {
            Toast.makeText(this, tr("Stoppa inspelningen innan vakten startas"), Toast.LENGTH_SHORT).show()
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
        statusText.text = tr("🅿 PARKERINGSVAKT PÅ")
        Toast.makeText(this, tr("Parkeringsvakt på – spelar in vid ordentligt ryck"), Toast.LENGTH_LONG).show()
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
            " · " + trf("gräns %d km/h", limit)
        } else {
            ""
        }
        cameraBanner.text = trf("📷 Fartkamera %d m", distance.toInt()) + speedPart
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
            GpsStatusLogic.State.SEARCHING -> tr("KM/H  ·  GPS SÖKER")
            GpsStatusLogic.State.STALE -> tr("KM/H  ·  GPS GAMMAL")
            GpsStatusLogic.State.NO_SPEED -> tr("KM/H  ·  GPS UTAN HASTIGHET")
            GpsStatusLogic.State.LIVE -> tr("KM/H  ·  LIVE GPS")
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
    private fun stabilizationMode(): StabilizationMode =
        StabilizationMode.fromPref(videoPrefs().getInt("stabilization_mode", 2))

    /** Sparat linsval, även om det ligger över gratisgränsen. */
    private fun rawLensMode(): LensMode =
        LensMode.fromPref(videoPrefs().getInt("lens_mode", 0))

    /** Effektivt linsläge: Alla linser kräver Pro (v10.35). */
    private fun lensMode(): LensMode =
        ProLogic.effectiveLensMode(rawLensMode(), isPro())

    private fun focusMode(): FocusMode =
        FocusMode.fromPref(videoPrefs().getInt("focus_mode", 0))

    /** Sant om punkten (i förhandsvisningens koordinater) är i PiP-rutan. */
    private fun isInsidePip(x: Float, y: Float): Boolean {
        if (!::pipFrame.isInitialized || pipFrame.visibility != View.VISIBLE) return false
        return x >= pipFrame.left && x <= pipFrame.right &&
            y >= pipFrame.top && y <= pipFrame.bottom
    }

    /** Tryck på förhandsvisningen: fokus där, ring visas, återgång om 5 s. */
    private fun onPreviewTap(x: Float, y: Float) {
        val camera = mainCamera ?: return
        val now = SystemClock.elapsedRealtime()
        focusState.setMode(focusMode())
        focusState.onTap(x / previewView.width, y / previewView.height, now)
        showFocusRing(x, y)
        statusText.text = "◎ ${tr(FocusLogic.label(focusState.mode, tapActive = true))}"
        val point = runCatching { previewView.meteringPointFactory.createPoint(x, y) }.getOrNull()
            ?: return
        // Tryckfokus får låsa AF, men bara i TAP_HOLD_MS: auto-cancel
        // släpper låset och kontinuerlig AF tar över igen (v10.46).
        // disableAutoCancel() här låste fokus på ett avstånd för evigt.
        startMetering(camera, point)
    }

    private fun showFocusRing(x: Float, y: Float) {
        val size = dp(72)
        focusRing.layoutParams = FrameLayout.LayoutParams(size, size).apply {
            leftMargin = (x - size / 2f).toInt()
            topMargin = (y - size / 2f).toInt()
        }
        focusRing.animate().cancel()
        focusRing.alpha = 1f
        focusRing.scaleX = 1.25f
        focusRing.scaleY = 1.25f
        focusRing.visibility = View.VISIBLE
        focusRing.animate().scaleX(1f).scaleY(1f).setDuration(180L).start()
        focusHandler.removeCallbacks(hideFocusRing)
        focusHandler.postDelayed(hideFocusRing, 900L)
    }

    private val hideFocusRing = Runnable {
        focusRing.animate().alpha(0f).setDuration(300L)
            .withEndAction { focusRing.visibility = View.GONE }.start()
    }

    /** Utför fokusbeslutet från den rena logiken; fel sväljs alltid. */
    private fun applyFocusAction(action: FocusAction) {
        when (action) {
            FocusAction.NONE -> Unit
            FocusAction.FOCUS_CENTER -> focusCenterNow()
            FocusAction.RELEASE_TO_AUTO -> {
                cancelMeteringAll()
                if (recording == null) {
                    statusText.text = "◎ ${tr(FocusLogic.label(focusState.mode, tapActive = false))}"
                }
            }
        }
    }

    /**
     * Återställer kontinuerlig mitt-AF på alla linser (v10.46).
     *
     * Rotorsaken till Olegs "samma focus vart man än tittar": den
     * gamla koden körde FocusMeteringAction med FLAG_AF och
     * disableAutoCancel() mot mitten var 6:e sekund. Enligt CameraX
     * låser en sådan åtgärd fokusavståndet och stänger av
     * kontinuerlig AF tills cancelFocusAndMetering anropas – vilket
     * aldrig gjordes i CENTER-läge. Kontinuerliga video-AF:n som
     * sattes via Camera2Interop blev alltså överkörd av låset.
     *
     * Nu låser mittläget aldrig AF: åtgärden är att släppa alla
     * metering-lås så kamerans kontinuerliga video-AF med
     * mittregion (satt i makeVideoCapture) följer motivet löpande,
     * även i bakgrunden/släckt skärm där tickern inte kör. Den
     * periodiska upprepningen är ett skyddsnät som släpper lås
     * efter tryckfokus/linsbyte, inte själva fokuseringen.
     */
    private fun focusCenterNow() {
        cancelMeteringAll()
        // Synlig indikator: liten ring i mitten när mitt-AF
        // återställs, så Oleg ser att fokus arbetar. Bara i
        // förgrunden och när previewn har mått.
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
            ::previewView.isInitialized && previewView.width > 0 && previewView.height > 0 &&
            ::focusRing.isInitialized
        ) {
            showFocusRing(previewView.width / 2f, previewView.height / 2f)
        }
        if (recording == null && focusState.mode == FocusMode.CENTER) {
            // Diskret status bara när inspelningsstatus inte äger raden;
            // uppdatera inte om något annat (t.ex. kamerafel) visas.
            val current = statusText.text?.toString().orEmpty()
            if (current.startsWith("◎")) {
                statusText.text = "◎ ${tr("FOKUS MITTEN")} · STAB $activeStabilizationLabel"
            }
        }
    }

    /** Släpper alla metering-lås (huvud/front/extra) utan att krascha. */
    private fun cancelMeteringAll() {
        runCatching { mainCamera?.cameraControl?.cancelFocusAndMetering() }
        runCatching { frontCamera?.cameraControl?.cancelFocusAndMetering() }
        extraCameras.forEach { camera ->
            runCatching { camera.cameraControl.cancelFocusAndMetering() }
        }
        focusInFlight = false
        focusGeneration++
    }

    /**
     * Startar en metering-åtgärd utan att någonsin krascha: den kan
     * misslyckas eller avbrytas vid lins-/segmentbyte, och då tar
     * nästa tick (eller nästa bindning) om det. En pågående åtgärd
     * för huvudlinsen hoppas över i stället för att köas.
     */
    private fun startMetering(camera: Camera, point: MeteringPoint) {
        val isMain = camera === mainCamera
        val now = SystemClock.elapsedRealtime()
        // En pågående åtgärd för huvudlinsen hoppas över – men aldrig
        // längre än 3 s: om framtiden aldrig slutförs (sett på vissa
        // HAL:ar vid samtidig dubbelkamera) får den inte blockera
        // fokus för resten av sessionen (v10.46).
        if (isMain && focusInFlight && now - focusInFlightSinceMs < 3_000L) return
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or
                FocusMeteringAction.FLAG_AWB,
        ).setAutoCancelDuration(
            FocusLogic.TAP_HOLD_MS, java.util.concurrent.TimeUnit.MILLISECONDS,
        ).build()
        runCatching {
            val future = camera.cameraControl.startFocusAndMetering(action)
            if (isMain) {
                focusInFlight = true
                focusInFlightSinceMs = now
                val generation = ++focusGeneration
                future.addListener({
                    if (generation == focusGeneration) focusInFlight = false
                }, ContextCompat.getMainExecutor(this))
            }
        }.onFailure { if (isMain) focusInFlight = false }
    }

    /** Startar fokusloopen efter bindning/linsbyte med omedelbar fokus. */
    private fun restartFocusLoop() {
        focusState.setMode(focusMode())
        focusState.onCameraBound()
        focusInFlight = false
        focusGeneration++
        focusHandler.removeCallbacks(focusTicker)
        focusHandler.post(focusTicker)
    }

    /** Digital exportstabilisering enligt valt läge (v10.31). */
    private fun effectiveDigitalStrength(): RecordingStabilizer.Strength {
        if (!StabilizationLogic.digitalExportEnabled(stabilizationMode())) {
            return RecordingStabilizer.Strength.OFF
        }
        val chosen = RecordingStabilizer.get(this)
        return if (chosen == RecordingStabilizer.Strength.OFF) {
            RecordingStabilizer.Strength.MEDIUM
        } else chosen
    }

    private fun showCameraSettings() {
        val prefs = videoPrefs()
        fun spinner(labels: Array<String>, selected: Int) = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@MainActivity, android.R.layout.simple_spinner_dropdown_item, labels)
            setSelection(selected.coerceIn(0, labels.lastIndex))
        }
        val stabilizationSpinner = spinner(
            arrayOf(tr("Av"), tr("Hårdvara (OIS + elektronisk)"), tr("Hårdvara + digital i export")),
            stabilizationMode().ordinal)
        val digitalSpinner = spinner(
            arrayOf(tr("Digital styrka: av (medel används)"), tr("Digital styrka: låg"),
                tr("Digital styrka: medel"), tr("Digital styrka: hög")),
            RecordingStabilizer.get(this).ordinal)
        val pro = isPro()
        val lensSpinner = spinner(
            arrayOf(
                tr("Vald lins"),
                ProLogic.lockLabel(
                    tr("Alla linser samtidigt (egna filer)"),
                    ProLogic.lensModeLocked(LensMode.ALL, pro),
                ),
                tr("Auto: bästa linsen"),
            ),
            rawLensMode().ordinal)
        val qualitySpinner = spinner(
            arrayOf(
                tr("Standard (enligt videokvalitet)"),
                tr("Hög (1080p)"),
                ProLogic.lockLabel(
                    tr("Max (4K om telefonen klarar)"),
                    ProLogic.qualityLocked(RecordingQualityLevel.MAX, pro),
                ),
            ),
            RecordingQualityLevel.fromPref(prefs.getInt("quality_level", 1)).ordinal)
        val focusSpinner = spinner(
            arrayOf(tr("Mitten (kontinuerlig) + tryck för fokus"), tr("Auto (kamerans vanliga) + tryck för fokus")),
            focusMode().ordinal)
        val note = TextView(this).apply {
            text = tnote("note_camera")
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(12), 0, 0)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
            addView(TextView(this@MainActivity).apply { text = tr("Stabilisering") })
            addView(stabilizationSpinner)
            addView(digitalSpinner)
            addView(TextView(this@MainActivity).apply { text = tr("Linser") })
            addView(lensSpinner)
            addView(TextView(this@MainActivity).apply { text = tr("Bildkvalitet") })
            addView(qualitySpinner)
            addView(TextView(this@MainActivity).apply { text = tr("Fokus") })
            addView(focusSpinner)
            addView(note)
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Kamera: stabilisering, linser och kvalitet"))
            .setView(layout)
            .setNegativeButton(tr("Avbryt"), null)
            .setPositiveButton(tr("Spara")) { _, _ ->
                // Låsta Pro-val sparas inte utan Pro; tidigare val behålls
                // och Pro-skärmen visas i stället (v10.35).
                val chosenLens = LensMode.fromPref(lensSpinner.selectedItemPosition)
                val chosenQuality =
                    RecordingQualityLevel.fromPref(qualitySpinner.selectedItemPosition)
                // Läs om Pro vid sparning (köp kan ha blivit klart
                // medan dialogen var öppen, v10.36).
                val proNow = isPro()
                val lensLocked = ProLogic.lensModeLocked(chosenLens, proNow)
                val qualityLocked = ProLogic.qualityLocked(chosenQuality, proNow)
                val editor = prefs.edit()
                    .putInt("stabilization_mode", stabilizationSpinner.selectedItemPosition)
                    .putInt("focus_mode", focusSpinner.selectedItemPosition)
                if (!lensLocked) editor.putInt("lens_mode", chosenLens.ordinal)
                if (!qualityLocked) editor.putInt("quality_level", chosenQuality.ordinal)
                editor.apply()
                getSharedPreferences("recording_stabilizer", MODE_PRIVATE).edit()
                    .putInt("strength", digitalSpinner.selectedItemPosition).apply()
                if (recording == null) bindCamera()
                if (lensLocked || qualityLocked) {
                    Toast.makeText(
                        this,
                        tr("Det valet kräver SpeedCam Pro 🔒"),
                        Toast.LENGTH_LONG,
                    ).show()
                    showProScreen()
                } else {
                    Toast.makeText(this, tr("Kamerainställningar sparade"), Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun makeVideoCapture(
        cameraInfo: androidx.camera.core.CameraInfo,
        isMain: Boolean = false,
    ): Pair<Preview, VideoCapture<Recorder>> {
        val camera2Info = Camera2CameraInfo.from(cameraInfo)
        val videoModes = camera2Info.getCameraCharacteristic(
            CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES
        ) ?: intArrayOf()
        val opticalModes = camera2Info.getCameraCharacteristic(
            CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION
        ) ?: intArrayOf()
        // v10.31: hårdvarustabilisering PÅ där linsen stöder det (tidigare
        // tvingades OIS/EIS av). Beslutet är ren logik och testat.
        val stabilization = StabilizationLogic.decide(
            stabilizationMode(), videoModes.toList(), opticalModes.toList())
        if (isMain) activeStabilizationLabel = stabilization.label
        val previewBuilder = Preview.Builder()
        val legacyHd = videoPrefs().getString("recording_quality", "fhd") == "hd"
        // Max/4K kräver Pro; sparat Max utan Pro spelas in i Hög (v10.35).
        val qualityLevel = ProLogic.effectiveQuality(
            RecordingQualityLevel.fromPref(videoPrefs().getInt("quality_level", 1)),
            isPro(),
        )
        // Ordnad lista nedåt, aldrig över målkvaliteten: den gamla
        // fallbacken kunde gå ÖVER 1080p (till 4K) om FHD saknades för
        // linsen, vilket kringgick Pro-låset på Max (v10.36).
        val orderedQualities = QualityLogic.orderedLevels(qualityLevel, legacyHd).map { level ->
            when (level) {
                2 -> Quality.UHD
                1 -> Quality.FHD
                0 -> Quality.HD
                else -> Quality.SD
            }
        }
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.fromOrderedList(orderedQualities))
            .build()
        val videoBuilder = VideoCapture.Builder(recorder)
        val previewInterop = Camera2Interop.Extender(previewBuilder)
        val videoInterop = Camera2Interop.Extender(videoBuilder)
        if (videoModes.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF) ||
            videoModes.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)) {
            val eisMode = if (stabilization.eisOn) {
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            } else CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            previewInterop.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, eisMode)
            videoInterop.setCaptureRequestOption(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, eisMode)
        }
        if (opticalModes.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF) ||
            opticalModes.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)) {
            val oisMode = if (stabilization.oisOn) {
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            } else CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
            previewInterop.setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, oisMode)
            videoInterop.setCaptureRequestOption(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, oisMode)
        }
        // v10.33: kontinuerlig video-AF där linsen stöder det, så fokus
        // följer motivet löpande i stället för att fastna ofokuserat.
        // Mitt-/tryckpunkten sätts separat med FocusMeteringAction.
        val afModes = camera2Info.getCameraCharacteristic(
            CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES
        ) ?: intArrayOf()
        val afMode = when {
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO in afModes ->
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes ->
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            else -> null
        }
        if (afMode != null) {
            previewInterop.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, afMode)
            videoInterop.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, afMode)
            // v10.46: kontinuerlig AF ska mäta i mitten (Olegs krav),
            // inte på hela bilden. Sätt AF-regionen till mittre 20 %
            // av sensorns aktiva yta där linsen stöder regioner.
            // I AUTO-läge lämnas regionen till kameran. Frontlinser
            // med fast fokus rapporterar 0 regioner och hoppas över.
            if (focusMode() == FocusMode.CENTER) {
                val maxAfRegions = camera2Info.getCameraCharacteristic(
                    CameraCharacteristics.CONTROL_MAX_REGIONS_AF
                ) ?: 0
                val activeArray = camera2Info.getCameraCharacteristic(
                    CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE
                )
                if (maxAfRegions > 0 && activeArray != null) {
                    val bounds = FocusLogic.centerRegionBounds(
                        activeArray.width(), activeArray.height())
                    val region = MeteringRectangle(
                        Rect(
                            activeArray.left + bounds[0],
                            activeArray.top + bounds[1],
                            activeArray.left + bounds[2],
                            activeArray.top + bounds[3],
                        ),
                        MeteringRectangle.METERING_WEIGHT_MAX,
                    )
                    previewInterop.setCaptureRequestOption(
                        CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
                    videoInterop.setCaptureRequestOption(
                        CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
                }
            }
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
                    val ois = physical?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                        ?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
                    val eis = physical?.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                        ?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true
                    candidates += CameraLens(physicalId, id, facing, true, "", equivalent, ois, eis)
                }
            } else if (seen.add(facing to id)) {
                val focal = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.maxOrNull() ?: 0f
                val sensorWidth = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: 0f
                val equivalent = if (sensorWidth > 0f) focal * 36f / sensorWidth else focal
                val ois = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                        ?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
                val eis = characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                    ?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true
                candidates += CameraLens(id, id, facing, false, "", equivalent, ois, eis)
            }
        }

        return candidates.groupBy { it.facing }.flatMap { (facing, group) ->
            val sorted = group.sortedWith(compareBy<CameraLens> { it.focalEquivalentMm }.thenBy { it.cameraId })
            sorted.mapIndexed { index, lens ->
                val label = if (facing == CameraSelector.LENS_FACING_FRONT) {
                    if (sorted.size > 1) trf("Framkamera %d", index + 1) else tr("Framkamera")
                } else {
                    when {
                        lens.focalEquivalentMm > 0f && lens.focalEquivalentMm < 22f -> tr("Ultravidvinkel")
                        lens.focalEquivalentMm >= 45f -> tr("Tele")
                        sorted.size > 1 -> tr("Huvudkamera")
                        else -> tr("Bakre kamera")
                    }.let { name ->
                        if (lens.focalEquivalentMm > 0f) trf("%s · %d mm ekv.", name, lens.focalEquivalentMm.toInt()) else name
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
            Toast.makeText(this, tr("Stoppa inspelningen innan du byter kamera"), Toast.LENGTH_SHORT).show()
            return
        }
        if (cameraLenses.isEmpty()) {
            Toast.makeText(this, tr("Telefonens kameror har inte lästs in ännu"), Toast.LENGTH_SHORT).show()
            return
        }
        val selected = cameraLenses.indexOfFirst {
            it.cameraId == selectedCameraId && it.facing == selectedLensFacing && it.physical == selectedLensPhysical
        }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(tr("Välj kamera eller lins"))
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
                lensButton.text = tr("LINS")
                dialog.dismiss()
                bindCamera()
            }
            .setNegativeButton(tr("Stäng"), null)
            .show()
    }

    private fun videoPrefs() = getSharedPreferences(SettingsLogic.PREFS_NAME, MODE_PRIVATE)

    // ---- SpeedCam Pro (v10.35) ----

    /**
     * Testupplåsning under utveckling (v10.40): gäller ENBART i
     * debug-build. I release/AAB returnerar den alltid false, så Pro
     * aldrig kan låsas upp gratis där – oavsett sparad inställning.
     */
    private fun proTestUnlock(): Boolean =
        ProLogic.testUnlockEffective(
            videoPrefs().getBoolean("pro_test_unlock", false),
            BuildConfig.DEBUG,
        )

    private fun proEntitlement(): ProLogic.Entitlement = ProLogic.entitlement(
        subscriptionActive = billingManager.isPurchasedCached(),
        testUnlockPref = videoPrefs().getBoolean("pro_test_unlock", false),
        debugBuild = BuildConfig.DEBUG,
    )

    private fun isPro(): Boolean = proEntitlement().isPro

    /** Sparat buffertval i minuter (2 gratis, 5 Pro). */
    private fun bufferMinutesPref(): Int =
        ProLogic.normalizedBufferMinutes(videoPrefs().getInt("buffer_minutes", 2))

    /**
     * Effektivt buffertfönster: 5 min utan Pro används som 2 min.
     * Under pågående session gäller fönstret sessionen startade med,
     * så Pro av/på mitt i inspelningen aldrig raderar i efterhand.
     */
    private fun bufferMs(): Long = ProLogic.sessionBufferMs(
        sessionActive, sessionBufferMs, bufferMinutesPref(), isPro())

    private fun bufferMinutes(): Int = (bufferMs() / 60_000L).toInt()

    /**
     * Pro-skärmen (v10.40): prenumeration 49 kr/månad eller 399 kr/år
     * (priser från Google Play när de finns, annars fallback-text),
     * villkor, återställ köp och hantera-länk. Testupplåsningen visas
     * bara i debug-build. Riktig betalning kräver Play-konto och
     * prenumerationen "speedcam_pro" med base plans monthly/yearly i
     * Play Console (docs/PRO.md) – fram till dess säger köpknappen
     * det rakt ut.
     */
    private fun showProScreen() {
        val entitlement = proEntitlement()
        val monthlyPrice = billingManager.monthlyPrice
        val yearlyPrice = billingManager.yearlyPrice
        val pricesFromPlay = monthlyPrice != null && yearlyPrice != null
        val monthlyText = monthlyPrice ?: "${ProLogic.MONTHLY_PRICE_SEK} kr"
        val yearlyText = yearlyPrice ?: "${ProLogic.YEARLY_PRICE_SEK} kr"
        val statusLine = when {
            entitlement.purchased &&
                billingManager.isAutoRenewingCached() == false ->
                tr("Status: SpeedCam Pro-prenumeration aktiv, förnyas inte – gäller till periodens slut ✓")
            entitlement.purchased ->
                tr("Status: SpeedCam Pro-prenumeration aktiv ✓")
            entitlement.testUnlock ->
                tr("Status: Pro upplåst via testupplåsning (utveckling) ✓")
            else -> tr("Status: Gratisversion")
        }
        val aboveLimit = !entitlement.isPro && ProLogic.savedSettingsAboveFreeLimit(
            RecordingQualityLevel.fromPref(videoPrefs().getInt("quality_level", 1)),
            LensMode.fromPref(videoPrefs().getInt("lens_mode", 0)),
            bufferMinutesPref(),
        )
        val info = TextView(this).apply {
            text = statusLine + "\n\n" +
                tr("Pro låser upp:") + "\n" +
                tr("• Max-kvalitet (4K om telefonen klarar)") + "\n" +
                tr("• Alla linser samtidigt (egna filer per lins)") + "\n" +
                tr("• Buffert 5 minuter (gratis: 2 minuter)") + "\n" +
                tr("• Bevisklipp: paket med film, rapport, rutt och SHA-256-kontrollsumma från ett låst klipp") + "\n" +
                tr("• Molnvalv: bevisklipp laddas upp privat till molnet och kan återställas om telefonen försvinner") + "\n\n" +
                tr("Gratis ingår som förut: upp till 1080p, en baklins + front, buffert 2 minuter, HUD-inbränning, fokus och fartkameror.") + "\n\n" +
                trf("SpeedCam Pro är en prenumeration: %s/månad eller %s/år.", monthlyText, yearlyText) +
                (if (pricesFromPlay) "" else " " + tr("(Priserna bekräftas i Google Play innan köp.)")) +
                "\n" +
                tr("Prenumerationen förnyas automatiskt tills du avslutar den i Google Play. Avsluta när som helst – Pro gäller då till periodens slut.") +
                if (aboveLimit) {
                    "\n\n" + tr("Dina sparade val ligger över gratisgränsen. De behålls i inställningarna men används på gratisnivå tills Pro aktiveras – då gäller de igen automatiskt.")
                } else ""
            textSize = 15f
            setPadding(dp(24), dp(8), dp(24), dp(4))
        }
        var dialog: AlertDialog? = null
        fun actionButton(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { action() }
        }
        fun subscribe(plan: ProLogic.BillingPlan) {
            billingManager.launchPurchase(this@MainActivity, plan) { error ->
                Toast.makeText(this@MainActivity, error, Toast.LENGTH_LONG).show()
            }
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(info)
            if (!entitlement.purchased) {
                addView(actionButton(
                    trf("Prenumerera månadsvis – %s/månad", monthlyText)
                ) { subscribe(ProLogic.BillingPlan.MONTHLY) })
                addView(actionButton(
                    if (pricesFromPlay) {
                        trf("Prenumerera årsvis – %s/år", yearlyText)
                    } else {
                        trf(
                            "Prenumerera årsvis – %s/år (spara %d kr)",
                            yearlyText, ProLogic.YEARLY_SAVINGS_SEK,
                        )
                    }
                ) { subscribe(ProLogic.BillingPlan.YEARLY) })
            }
            addView(actionButton(tr("Återställ köp")) {
                billingManager.restorePurchases { owned, error ->
                    runOnUiThread {
                        when {
                            owned -> {
                                Toast.makeText(
                                    this@MainActivity,
                                    tr("SpeedCam Pro återställt ✓"), Toast.LENGTH_LONG,
                                ).show()
                                dialog?.dismiss()
                                if (recording == null) bindCamera()
                            }
                            error != null -> Toast.makeText(
                                this@MainActivity, error, Toast.LENGTH_LONG,
                            ).show()
                            else -> Toast.makeText(
                                this@MainActivity,
                                tr("Inget Pro-köp hittades på det här Google-kontot"),
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                }
            })
            addView(actionButton(tr("Hantera prenumeration i Google Play")) {
                runCatching {
                    startActivity(
                        Intent(
                            Intent.ACTION_VIEW,
                            android.net.Uri.parse(
                                ProLogic.manageSubscriptionUrl(packageName)
                            ),
                        )
                    )
                }.onFailure {
                    Toast.makeText(
                        this@MainActivity,
                        tr("Kunde inte öppna Google Play"),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            })
            // Utveckling: lås upp allt utan köp så Oleg kan testa Pro i
            // debug-APK. Knappen finns inte i release/AAB (v10.40).
            if (BuildConfig.DEBUG) {
                addView(actionButton(
                    if (entitlement.testUnlock) {
                        tr("Stäng av testupplåsning (utveckling)")
                    } else {
                        tr("Testupplåsning (utveckling)")
                    }
                ) {
                    val nowOn = !proTestUnlock()
                    videoPrefs().edit().putBoolean("pro_test_unlock", nowOn).apply()
                    Toast.makeText(
                        this@MainActivity,
                        if (nowOn) tr("Pro testupplåst ✓ (utveckling)")
                        else tr("Testupplåsning avstängd"),
                        Toast.LENGTH_LONG,
                    ).show()
                    dialog?.dismiss()
                    if (recording == null) bindCamera()
                    setRecordingUi(recording != null)
                })
            }
        }
        val scroll = ScrollView(this).apply { addView(layout) }
        dialog = AlertDialog.Builder(this)
            .setTitle("SpeedCam Pro")
            .setView(scroll)
            .setNegativeButton(tr("Stäng"), null)
            .create()
        dialog.show()
    }

    private fun showVideoQualitySettings() {
        val isHd = videoPrefs().getString("recording_quality", "fhd") == "hd"
        val useHevc = videoPrefs().getBoolean(SettingsLogic.KEY_USE_HEVC, SettingsLogic.DEFAULT_USE_HEVC)
        val choices = arrayOf(
            tr("720p + H.265 – minsta fil"),
            tr("1080p + H.265 – mindre fil"),
            tr("1080p + H.264 – bredare kompatibilitet")
        )
        val dialogNote = TextView(this).apply {
            text = tnote("note_quality")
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
            .setTitle(tr("Videokvalitet och encoder"))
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
            .setNegativeButton(tr("Stäng"), null)
            .show()
    }

    private fun bindCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                if (recording != null) return@addListener
                // Ny instans medan bakgrundsinspelning pågår (v10.43):
                // rör inte kamerabindningen, den ägs av tjänsten.
                if (sessionRunning && mainCamera == null) {
                    statusText.text = tr("● Spelar in")
                    return@addListener
                }
                provider.unbindAll()
                cameraLenses = discoverCameraLenses()
                if (cameraLenses.isEmpty()) throw IllegalStateException("Telefonen visar inga tillgängliga kameror")
                val prefs = getSharedPreferences("speedcam_camera", MODE_PRIVATE)
                val savedId = prefs.getString("camera_id", null)
                val savedFacing = prefs.getInt("lens_facing", CameraSelector.LENS_FACING_BACK)
                val savedPhysical = prefs.getBoolean("is_physical", false)
                val mode = lensMode()
                allLensesRequested = mode == LensMode.ALL
                val savedLens = cameraLenses.firstOrNull {
                    it.cameraId == savedId && it.facing == savedFacing && it.physical == savedPhysical
                }
                // Auto: bästa baklinsen (huvudlins + OIS/EIS). Alla linser:
                // vald baklins som huvud, annars bästa baklinsen.
                val bestBack = LensLogic.bestBackLens(cameraLenses.map { it.candidate() })
                    ?.let { best -> cameraLenses.firstOrNull { it.cameraId == best.cameraId } }
                val selected = when (mode) {
                    LensMode.AUTO_BEST -> bestBack ?: savedLens
                    LensMode.ALL -> savedLens?.takeIf { it.facing == CameraSelector.LENS_FACING_BACK }
                        ?: bestBack ?: savedLens
                    LensMode.SELECTED -> savedLens
                } ?: cameraLenses.firstOrNull {
                    it.facing == CameraSelector.LENS_FACING_BACK && it.label.startsWith(tr("Huvudkamera"))
                } ?: cameraLenses.firstOrNull { it.facing == CameraSelector.LENS_FACING_BACK }
                ?: cameraLenses.first()
                selectedCameraId = selected.cameraId
                selectedLensFacing = selected.facing
                selectedLensPhysical = selected.physical
                lensButton.text = trf("Kamera: %s", selected.label)
                val selectedSelector = selectorFor(selected)
                val selectedInfo = provider.availableCameraInfos.firstOrNull {
                    selectedSelector.filter(listOf(it)).isNotEmpty()
                } ?: throw IllegalStateException("${selected.label} saknas i CameraX")
                val (mainPreview, mainVideo) = makeVideoCapture(selectedInfo, isMain = true)
                mainPreviewUseCase = mainPreview
                frontPreviewUseCase = null
                mainPreview.surfaceProvider = previewView.surfaceProvider
                videoCapture = mainVideo
                frontCapture = null
                extraCaptures = emptyList()
                selfiePreview.visibility = android.view.View.GONE
                pipFrame.visibility = View.GONE
                val selectedIsBack = selected.facing == CameraSelector.LENS_FACING_BACK
                val concurrentSets = provider.availableConcurrentCameraInfos.map { cameraList ->
                    cameraList.map { Camera2CameraInfo.from(it).cameraId }.toSet()
                }
                concurrentSupported = selectedIsBack && provider.availableConcurrentCameraInfos.any { cameraList ->
                    cameraList.any { selectedSelector.filter(listOf(it)).isNotEmpty() } &&
                        cameraList.any { CameraSelector.DEFAULT_FRONT_CAMERA.filter(listOf(it)).isNotEmpty() }
                }
                // Extralinser för tr("Alla linser"): bara kombinationer telefonen
                // själv listar som concurrent. Fysiska underlinser under samma
                // logiska kamera kan inte köras samtidigt (se CameraLogic).
                val wantedExtras: List<ExtraLensCapture> = if (mode == LensMode.ALL && selectedIsBack) {
                    LensLogic.extraLenses(
                        selected.candidate(), cameraLenses.map { it.candidate() }, concurrentSets,
                    ).mapIndexedNotNull { index, candidate ->
                        val lens = cameraLenses.firstOrNull { it.cameraId == candidate.cameraId }
                            ?: return@mapIndexedNotNull null
                        val selector = selectorFor(lens)
                        val info = provider.availableCameraInfos.firstOrNull {
                            selector.filter(listOf(it)).isNotEmpty()
                        } ?: return@mapIndexedNotNull null
                        ExtraLensCapture(lens, LensLogic.fileTag(candidate, index), makeVideoCapture(info).second)
                    }
                } else emptyList()
                val frontPair = if (selectedIsBack && dualEnabled && concurrentSupported) {
                    provider.availableCameraInfos.firstOrNull {
                        CameraSelector.DEFAULT_FRONT_CAMERA.filter(listOf(it)).isNotEmpty()
                    }?.let { makeVideoCapture(it) }
                } else null
                // Försök rikaste kombinationen först; trappa ned ärligt:
                // alla extralinser+front -> färre extralinser -> bara front
                // -> enkelkamera. Statusraden säger vad som faktiskt blev.
                var boundExtras: List<ExtraLensCapture> = emptyList()
                var boundFront = false
                var bound = false
                // Kameraobjekt för fokus (v10.33), i samma ordning som
                // konfigurationerna: huvud, extralinser, front.
                var boundCameras: List<Camera> = emptyList()
                val attempts = mutableListOf<Pair<Int, Boolean>>()
                for (count in wantedExtras.size downTo 0) {
                    if (frontPair != null) attempts += count to true
                    attempts += count to false
                }
                for ((extraCount, useFront) in attempts) {
                    if (extraCount == 0 && !useFront) break
                    try {
                        provider.unbindAll()
                        val configs = mutableListOf(
                            ConcurrentCamera.SingleCameraConfig(
                                selectedSelector,
                                UseCaseGroup.Builder().addUseCase(mainPreview).addUseCase(mainVideo).build(),
                                RecordingService.cameraLifecycleOwner,
                            )
                        )
                        val extras = wantedExtras.take(extraCount)
                        extras.forEach { extra ->
                            configs += ConcurrentCamera.SingleCameraConfig(
                                selectorFor(extra.lens),
                                UseCaseGroup.Builder().addUseCase(extra.capture).build(),
                                RecordingService.cameraLifecycleOwner,
                            )
                        }
                        if (useFront && frontPair != null) {
                            frontPair.first.surfaceProvider = selfiePreview.surfaceProvider
                            configs += ConcurrentCamera.SingleCameraConfig(
                                CameraSelector.DEFAULT_FRONT_CAMERA,
                                UseCaseGroup.Builder().addUseCase(frontPair.first)
                                    .addUseCase(frontPair.second).build(),
                                RecordingService.cameraLifecycleOwner,
                            )
                        }
                        boundCameras = provider.bindToLifecycle(configs).cameras
                        boundExtras = extras
                        boundFront = useFront && frontPair != null
                        bound = true
                        break
                    } catch (bindError: Exception) {
                        // Nästa, enklare kombination.
                    }
                }
                if (!bound) {
                    provider.unbindAll()
                    boundCameras = listOf(
                        provider.bindToLifecycle(RecordingService.cameraLifecycleOwner, selectedSelector, mainPreview, mainVideo))
                }
                extraCaptures = boundExtras
                mainCamera = boundCameras.firstOrNull()
                extraCameras = boundCameras.drop(1).take(boundExtras.size)
                frontCamera = if (boundFront) {
                    boundCameras.getOrNull(1 + boundExtras.size)
                } else null
                restartFocusLoop()
                if (boundFront && frontPair != null) {
                    frontCapture = frontPair.second
                    frontPreviewUseCase = frontPair.first
                    selfiePreview.visibility = android.view.View.VISIBLE
                    pipFrame.visibility = View.VISIBLE
                }
                statusText.text = when {
                    boundExtras.isNotEmpty() ->
                        trf("ALLA LINSER: %d BAK", boundExtras.size + 1) +
                            (if (boundFront) "+FRONT" else "") +
                            " · STAB $activeStabilizationLabel"
                    allLensesRequested ->
                        tr("ALLA LINSER EJ STÖDD · ENKEL") + " · STAB $activeStabilizationLabel"
                    boundFront -> tr("DUBBEL PÅ") + " · STAB $activeStabilizationLabel"
                    selectedIsBack && dualEnabled ->
                        tr("DUBBEL EJ STÖDD") + " · STAB $activeStabilizationLabel"
                    else -> tr("KAMERA KLAR") + " · STAB $activeStabilizationLabel"
                } + " · ◎ ${tr(FocusLogic.label(focusMode(), tapActive = false))}"
                cameraModeButton.text = if (frontCapture != null) tr("DUBBEL PÅ") else tr("DUBBEL AV")
            } catch (e: Exception) { statusText.text = trf("Kamerafel: %s", e.message) }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        // Felpopup som köades i bakgrunden/släckt skärm (v10.47)
        // visas nu när användaren är tillbaka i appen.
        showPendingErrorPopup()
        // Molnvalvet (v10.51): försök köade uppladdningar och städa
        // utgångna klipp när appen är i förgrunden och nät finns.
        processCloudQueue()
    }

    override fun onPause() {
        activityResumed = false
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        // Koppla på preview-ytorna igen (v10.43) utan ombindning:
        // inspelningen har fortsatt mot tjänstens livscykel.
        if (::previewView.isInitialized) {
            mainPreviewUseCase?.surfaceProvider = previewView.surfaceProvider
            if (frontCapture != null && ::selfiePreview.isInitialized) {
                frontPreviewUseCase?.surfaceProvider = selfiePreview.surfaceProvider
            }
        }
        gpsStatusHandler.removeCallbacks(gpsStatusTicker)
        gpsStatusHandler.postDelayed(gpsStatusTicker, 1_000L)
        if (mainCamera != null) restartFocusLoop()
        startLocation()
    }

    override fun onStop() {
        // Koppla loss preview-ytorna (v10.43): aktiviteten försvinner
        // men VideoCapture är bunden mot tjänsten och fortsätter
        // spela in med släckt skärm/i bakgrunden.
        runCatching { mainPreviewUseCase?.surfaceProvider = null }
        runCatching { frontPreviewUseCase?.surfaceProvider = null }
        gpsStatusHandler.removeCallbacks(gpsStatusTicker)
        // Fokustickern fortsätter under inspelning/vakt (v10.46) så
        // trycklås släpps och mitt-AF återställs även med släckt
        // skärm; den stannar själv när sessionen är slut. Utan
        // session tas den bort direkt. Kontinuerlig AF i sig ägs
        // av kameran och behöver ingen ticker.
        if (recording == null && !sessionActive && !parkingGuardActive) {
            focusHandler.removeCallbacks(focusTicker)
        }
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

    private fun bufferModeEnabled(): Boolean =
        videoPrefs().getBoolean("buffer_mode", true)

    private fun startRecording(autoStarted: Boolean = false, parkingEvent: Boolean = false) {
        if (sessionActive || recording != null) return
        sessionAutoStarted = autoStarted
        sessionParkingEvent = parkingEvent
        // Buffertläget gäller manuell och autostartad inspelning, inte parkeringsevent.
        sessionBuffer = !parkingEvent && bufferModeEnabled()
        bufferSaveActive = false
        sessionTrigger = TriggerLogic.fromFlags(autoStarted, parkingEvent)
        sessionSegmentMinutes = SettingsLogic.segmentMinutes(
            videoPrefs().getInt(SettingsLogic.KEY_SEGMENT_MINUTES, SettingsLogic.DEFAULT_SEGMENT_MINUTES))
        sessionLoopLimitBytes = SettingsLogic.loopLimitBytes(
            videoPrefs().getInt(SettingsLogic.KEY_LOOP_LIMIT_GB, SettingsLogic.DEFAULT_LOOP_LIMIT_GB))
        sessionSegmentMs = if (sessionBuffer) BufferLogic.SEGMENT_MS
            else sessionSegmentMinutes * 60_000L
        // Fånga buffertfönstret för hela sessionen (v10.36).
        sessionBufferMs = ProLogic.effectiveBufferMs(bufferMinutesPref(), isPro())
        sessionActive = true
        sessionStoppedManually = false
        currentSessionId++
        segmentIndex = 0
        previousSegmentUri = null
        restartAfterFinalize = false
        // Städa utgångna olåsta buffertsegment från en tidigare session
        // (t.ex. autostopp) innan nya segment börjar rulla.
        cleanupExpiredBuffer()
        // Omfokusera på mitten vid inspelningsstart (stör inte tryckfokus).
        focusState.requestCenterRefocus(SystemClock.elapsedRealtime())
        applyFocusAction(focusState.tick(SystemClock.elapsedRealtime()))
        // FGS startas vid REC-tryck, inte först vid Start-eventet
        // (v10.49): annars kan startForegroundService blockeras om
        // skärmen släcks direkt efter trycket.
        RecordingService.start(this, tr("● Spelar in"))
        startSegment()
    }

    /** Startar ett segment (bak + eventuell front). Anropas även automatiskt vid segmentbyte. */
    private fun startSegment() {
        val capture = videoCapture ?: run { sessionActive = false; return }
        val stabilization = effectiveDigitalStrength()
        val burnHud = videoPrefs().getBoolean(SettingsLogic.KEY_BURN_HUD, SettingsLogic.DEFAULT_BURN_HUD)
        val keepOriginal = videoPrefs().getBoolean(SettingsLogic.KEY_KEEP_ORIGINAL, SettingsLogic.DEFAULT_KEEP_ORIGINAL)
        segmentIndex++
        currentSegmentLocked = false
        val state = SegmentState(sessionTrigger, System.currentTimeMillis(),
            bufferOwned = sessionBuffer, sessionId = currentSessionId,
            bufferWindowMs = sessionBufferMs)
        state.dualExpected = frontCapture != null
        currentSegmentState = state
        hudSamples = state.hudSamples
        locationSamples = state.locationSamples
        val values = ContentValues().apply { put(MediaStore.Video.Media.DISPLAY_NAME, "SpeedCam_${if (sessionBuffer) "BUFFERT_" else ""}${state.trigger.fileTag}_${System.currentTimeMillis()}.mp4"); put(MediaStore.Video.Media.MIME_TYPE, "video/mp4"); put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SpeedCamGPS") }
        val options = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(values).build()
        var pending = capture.output.prepareRecording(this, options)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) pending = pending.withAudioEnabled()
        locationSamples.add(CsvLogic.HEADER)
        startElapsed = SystemClock.elapsedRealtime()
        startFrontSegment(stabilization, state)
        startExtraSegments(stabilization, state)
        recording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    setRecordingUi(true)
                    refreshGuardService()
                    startLocation()
                    statusText.text = when { sessionBuffer -> trf("● BUFFERT %d MIN · SEGMENT %d", bufferMinutes(), segmentIndex); sessionSegmentMinutes > 0 -> trf("● REC · SEGMENT %d", segmentIndex); else -> "● REC" }
                    sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                        sensorManager.registerListener(this@MainActivity, it, SensorManager.SENSOR_DELAY_GAME)
                    }
                    scheduleSegmentRoll()
                    startVoiceControl()
                    syncGoProRecording(start = true)
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    cancelSegmentTimer()
                    val restart = restartAfterFinalize && sessionActive && !event.hasError()
                    restartAfterFinalize = false
                    if (!restart) {
                        sessionActive = false
                        // Sent avslutade front-/extralinsfiler från denna
                        // session ska exporteras direkt (låsta vid manuellt
                        // stopp), inte vänta som buffert (v10.34).
                        endedSessionId = state.sessionId
                        endedSessionManualStop = sessionStoppedManually
                        cancelIncidentCountdown()
                        cancelParkingStopTimer()
                        sensorManager.unregisterListener(this@MainActivity)
                        restoreCameraScreen()
                        setRecordingUi(false)
                        val wasParkingEvent = sessionParkingEvent
                        sessionParkingEvent = false
                        sessionAutoStarted = false
                        sessionBuffer = false
                        bufferSaveActive = false
                        if (wasParkingEvent && parkingGuardActive) {
                            // Återgå till vakt efter parkeringseventet.
                            sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
                                sensorManager.registerListener(this@MainActivity, it, SensorManager.SENSOR_DELAY_UI)
                            }
                            statusText.text = tr("🅿 PARKERINGSVAKT PÅ")
                        }
                        refreshGuardService()
                    }
                    if (!event.hasError()) lastVideoUri = event.outputResults.outputUri
                    statusText.text = when {
                        event.hasError() -> trf("Inspelningsfel: %s", event.error)
                        restart -> trf("● REC · SEGMENT %d", segmentIndex + 1)
                        else -> tr("Video sparad i Movies/SpeedCamGPS")
                    }
                    startLocation()
                    if (!event.hasError()) {
                        // Telemetri-CSV sparas i handleFinalizedSegment,
                        // för buffert först vid lås/behåll (v10.36).
                        val sourceUri = event.outputResults.outputUri
                        val locked = state.locked || currentSegmentLocked
                        if (!locked) previousSegmentUri = sourceUri
                        // Samma export oavsett startorsak: manuell, autostart,
                        // parkering och incident får alla inbränd HUD enligt
                        // inställningarna – även utan GPS-sampel (GPS SÖKER).
                        // Undantag (v10.32): olåsta buffertsegment väntar på
                        // lås/stopp i stället för att omkodas direkt.
                        state.mainUri = sourceUri
                        val exported = handleFinalizedSegment(
                            sourceUri, stabilization, burnHud, keepOriginal, state, locked,
                            outputTagOverride = if (state.bufferOwned) "BUFFERT_${state.trigger.fileTag}" else null,
                            isMain = true)
                        if (!exported && !restart) statusText.text = tr("Video sparad utan omkodning")
                    }
                    if (!restart) onBufferSessionEnded(state)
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
                            if (sessionActive) statusText.text = trf("Selfievideo misslyckades: %s", frontEvent.error)
                        } else {
                            val frontUri = frontEvent.outputResults.outputUri
                            state.frontUri = frontUri
                            // En film-designen (v10.45): med PiP på
                            // exporteras fronten inte separat – den
                            // ingår i bakfilmens kombinerade film och
                            // originalet raderas efter verifierad
                            // PiP-export. Utan PiP (eller om baken
                            // inte exporteras) får fronten sin egen
                            // HUD-kopia som förut.
                            val mainWillExport = ExportLogic.shouldExport(
                                burnHud,
                                stabilization == RecordingStabilizer.Strength.OFF,
                                state.trigger,
                            )
                            if (PipLogic.shouldSuppressFrontExport(
                                    pipEnabled(), state.dualExpected, mainWillExport)) {
                                segmentStore.register(
                                    frontUri, locked = state.locked,
                                    bufferOwned = state.bufferOwned,
                                    createdAtMs = System.currentTimeMillis(),
                                    bufferWindowMs = state.bufferWindowMs,
                                )
                            } else {
                                handleFinalizedSegment(
                                    frontUri, stabilization, burnHud, keepOriginal, state, state.locked)
                            }
                            // Bakexporten väntade på frontfilen för PiP.
                            state.pendingMainExport?.let { pending ->
                                state.pendingMainExport = null
                                pending()
                            }
                        }
                        // Segmentbyte hann före frontfilens avslut: starta nästa frontsegment nu.
                        val nextState = currentSegmentState
                        if (sessionActive && recording != null && nextState != null && nextState !== state) {
                            startFrontSegment(effectiveDigitalStrength(), nextState)
                        }
                    }
                }
        } catch (e: Exception) { statusText.text = trf("Selfie kunde inte startas: %s", e.message) }
    }

    /**
     * Extralinser (tr("Alla linser")) segmenteras i samma takt som huvudlinsen
     * och exporteras med samma inbrända HUD, märkta med linstagg i filnamnet.
     */
    private fun startExtraSegments(stabilization: RecordingStabilizer.Strength, state: SegmentState) {
        val burnHud = videoPrefs().getBoolean(SettingsLogic.KEY_BURN_HUD, SettingsLogic.DEFAULT_BURN_HUD)
        val keepOriginal = videoPrefs().getBoolean(SettingsLogic.KEY_KEEP_ORIGINAL, SettingsLogic.DEFAULT_KEEP_ORIGINAL)
        extraCaptures.forEach { extra ->
            if (extra.recording != null) return@forEach
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME,
                    "SpeedCam_${extra.tag}_${state.trigger.fileTag}_${System.currentTimeMillis()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SpeedCamGPS")
            }
            val options = MediaStoreOutputOptions.Builder(
                contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                .setContentValues(values).build()
            try {
                extra.recording = extra.capture.output.prepareRecording(this, options)
                    .start(ContextCompat.getMainExecutor(this)) { event ->
                        if (event is VideoRecordEvent.Finalize) {
                            extra.recording = null
                            if (event.hasError()) {
                                if (sessionActive) {
                                    statusText.text = trf("%s-video misslyckades: %s", extra.tag, event.error.toString())
                                }
                            } else {
                                val uri = event.outputResults.outputUri
                                // Alla linser delar buffertregeln (v10.32):
                                // olåst extralins väntar på lås som huvudlinsen.
                                handleFinalizedSegment(
                                    uri, stabilization, burnHud, keepOriginal, state, state.locked,
                                    outputTagOverride = "${extra.tag}_${state.trigger.fileTag}",
                                )
                            }
                            val nextState = currentSegmentState
                            if (sessionActive && recording != null && nextState != null && nextState !== state) {
                                startExtraSegments(effectiveDigitalStrength(), nextState)
                            }
                        }
                    }
            } catch (e: Exception) {
                statusText.text = trf("%s kunde inte startas: %s", extra.tag, e.message ?: "")
            }
        }
    }

    private fun stopExtraRecordings() {
        extraCaptures.forEach { it.recording?.stop() }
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
    /**
     * Registrerar ett avslutat segment och avgör exporten (v10.32):
     * olåsta buffertsegment omkodas inte direkt utan väntar på lås
     * (SPARA/ryck) eller sessionsslut, och kastas oomkodade efter 2 min.
     * Allt annat – låsta klipp, manuell REC, autostart utan buffert,
     * parkering, incident – exporteras direkt med inbränd HUD som förut.
     * Returnerar sant om segmentet exporteras eller väntar på export.
     */
    private fun handleFinalizedSegment(
        sourceUri: android.net.Uri,
        stabilization: RecordingStabilizer.Strength,
        burnHud: Boolean,
        keepOriginal: Boolean,
        state: SegmentState,
        locked: Boolean,
        outputTagOverride: String? = null,
        isMain: Boolean = false,
    ): Boolean {
        // Dubblettvakt (v10.42): samma fil hanteras bara en gång, även
        // om Finalize skulle levereras dubbelt för ett segment.
        if (!handledFinalizedUris.add(sourceUri.toString())) return true
        if (handledFinalizedUris.size > 1000) {
            handledFinalizedUris.remove(handledFinalizedUris.first())
        }
        val segmentCreatedAtMs = System.currentTimeMillis()
        // Sent avslutad front/extralins (v10.34): sessionen kan redan ha
        // slutat, eller buffertfönstret låsts, innan filen avslutades.
        // Den ska då få samma lås/export som huvudlinsen – inte vänta
        // som olåst buffert och raderas utan HUD efter 2 minuter.
        val sessionEndedForSegment = state.sessionId == endedSessionId ||
            state.sessionId != currentSessionId
        // Segmentets eget sessionsfönster (5 min med Pro, v10.38) –
        // standardvärdet 2 min gjorde att sent avslutade linser i
        // Pro-bufferten missade låset och raderades trots SPARA (v10.36).
        val segmentWindowMs = when {
            state.bufferWindowMs > 0L -> state.bufferWindowMs
            sessionBufferMs > 0L -> sessionBufferMs
            else -> bufferMs()
        }
        val lateLocked = HudExportLogic.lateSegmentInLockWindow(
            state.bufferOwned, state.startedWallMs, lastBufferLockEventMs,
            bufferMs = segmentWindowMs)
        val lockedNow = locked || state.locked || segmentStore.isLocked(sourceUri) ||
            lateLocked ||
            (sessionEndedForSegment && endedSessionManualStop && state.bufferOwned)
        segmentStore.register(
            sourceUri, locked = lockedNow, bufferOwned = state.bufferOwned,
            createdAtMs = segmentCreatedAtMs, bufferWindowMs = segmentWindowMs,
        )
        // Loopen får aldrig radera ett original som väntar på lås/export.
        val protected = deferredBufferExports.map { it.sourceUri.toString() }.toSet() +
            exportingSourceUris + sourceUri.toString()
        segmentStore.enforceLoop(sessionLoopLimitBytes, protectedUris = protected)
        val decision = HudExportLogic.decide(
            burnHud = burnHud,
            stabilizationOff = stabilization == RecordingStabilizer.Strength.OFF,
            bufferOwned = state.bufferOwned,
            locked = lockedNow,
            exportOnFinalize = state.exportOnFinalize,
            sessionEndedForSegment = sessionEndedForSegment,
        )
        // Telemetri följer filmen (v10.36): olåsta buffertsegment får
        // ingen CSV på disk förrän de låses/behålls – tidigare sparades
        // GPS-CSV för varje buffertsegment och raderades aldrig, så
        // GPS-historik blev kvar trots att buffertfilmen raderades.
        when {
            decision == HudExportLogic.Decision.DEFER_BUFFER -> Unit // sparas vid lås
            state.bufferOwned && !lockedNow &&
                decision == HudExportLogic.Decision.NO_EXPORT -> {
                pendingTelemetry.removeAll { it.sourceUri == sourceUri }
                pendingTelemetry += PendingTelemetry(sourceUri, state, segmentCreatedAtMs)
            }
            else -> saveTelemetryOnce(state, segmentCreatedAtMs)
        }
        if (decision == HudExportLogic.Decision.DEFER_BUFFER) {
            deferredBufferExports.removeAll { it.sourceUri == sourceUri }
            deferredBufferExports += DeferredBufferExport(
                sourceUri, stabilization, burnHud, keepOriginal, state,
                outputTagOverride, segmentCreatedAtMs,
                pipUri = if (isMain) pipUriFor(state) else null,
                isMain = isMain,
            )
            cleanupExpiredBuffer()
            return true
        }
        // PiP (v10.43): bakfilmens export väntar kort på frontfilen
        // så den kan läggas in som bild-i-bild. Frontfilen får ändå
        // sin egen HUD-kopia och originalen behålls separat. Kommer
        // ingen frontfilm inom FRONT_WAIT_MS exporteras bakfilmen
        // som förut – men statusraden har sagt att den väntade.
        if (PipLogic.shouldWaitForFront(isMain, pipEnabled(), state.dualExpected, state.frontUri != null)) {
            statusText.text = tr("Väntar på frontfil för bild-i-bild…")
            state.pendingMainExport = {
                enqueueExport(
                    sourceUri, stabilization, burnHud, keepOriginal, state, lockedNow,
                    outputTagOverride = outputTagOverride,
                    bufferOwned = state.bufferOwned,
                    segmentCreatedAtMs = segmentCreatedAtMs,
                    pipUri = pipUriFor(state),
                    pipExpected = state.dualExpected && pipEnabled(),
                )
            }
            segmentHandler.postDelayed({
                state.pendingMainExport?.let { pending ->
                    state.pendingMainExport = null
                    pending()
                }
            }, PipLogic.FRONT_WAIT_MS)
            cleanupExpiredBuffer()
            return true
        }
        val exported = enqueueExport(
            sourceUri, stabilization, burnHud, keepOriginal, state, lockedNow,
            outputTagOverride = outputTagOverride,
            bufferOwned = state.bufferOwned,
            segmentCreatedAtMs = segmentCreatedAtMs,
            pipUri = if (isMain) pipUriFor(state) else null,
            pipExpected = isMain && state.dualExpected && pipEnabled(),
        )
        cleanupExpiredBuffer()
        return exported
    }

    private fun pipEnabled(): Boolean =
        videoPrefs().getBoolean("pip_enabled", PipLogic.DEFAULT_ENABLED)

    /** Frontfilm för PiP om inställningen är på och filen finns. */
    private fun pipUriFor(state: SegmentState): android.net.Uri? =
        PipLogic.pipUriOrNull(pipEnabled(), state.frontUri?.toString())
            ?.let { android.net.Uri.parse(it) }

    /**
     * Raderar utgångna olåsta buffertsegment och kastar deras väntande
     * exportposter/sampel – de omkodas aldrig. Körs vid segmentavslut,
     * exportcallback, sessionsstart och sessionsslut (v10.32).
     */
    private fun cleanupExpiredBuffer(windowMs: Long = bufferMs()) {
        // Aldrig kortare fönster än sessionen som skapade segmenten
        // (v10.38): varje post bär sitt eget sessionsfönster som golv
        // i BufferLogic, och källor som väntar på/pågår i HUD-export
        // skyddas helt. Profilbyte/Pro av efter en 5-minuterssession
        // kan alltså inte radera köade exporter eller deras kopior
        // i efterhand med ett 2-minutersfönster.
        val expiredPending = BufferLogic.pendingExpired(
            deferredBufferExports.map { it.pending }, System.currentTimeMillis(),
            windowMs,
        ).map { it.uri }.toSet()
        if (expiredPending.isNotEmpty()) {
            deferredBufferExports.removeAll { it.sourceUri.toString() in expiredPending }
        }
        // Utgången väntande telemetri kastas med segmentet (v10.36),
        // med segmentets eget fönster som golv (v10.38).
        val nowMs = System.currentTimeMillis()
        pendingTelemetry.removeAll { pending ->
            val itemWindowMs = maxOf(windowMs, pending.state.bufferWindowMs)
            pending.segmentCreatedAtMs in 1..(nowMs - itemWindowMs)
        }
        segmentStore.deleteExpiredBuffer(
            bufferMs = windowMs, protectedUris = exportingSourceUris.toSet())
    }

    /** Släpper väntande buffertsegment som nu är låsta till HUD-export. */
    private fun releaseDeferredLockedExports(force: Boolean = false) {
        val records = segmentStore.records()
        val lockedUris = records.filter { it.locked }.map { it.uri }.toSet()
        // Låst telemetri utan exportpost sparas nu (v10.36).
        val lockedTelemetry = pendingTelemetry.filter {
            it.sourceUri.toString() in lockedUris
        }
        pendingTelemetry.removeAll(lockedTelemetry)
        lockedTelemetry.forEach { saveTelemetryOnce(it.state, it.segmentCreatedAtMs) }
        if (deferredBufferExports.isEmpty()) return
        val released = BufferLogic.pendingToExportOnLock(
            deferredBufferExports.map { it.pending }, lockedUris,
        ).map { it.uri }.toSet()
        if (released.isEmpty()) return
        // PiP (v10.45): låst baksegment vars frontfilm ännu inte
        // avslutats väntar kvar i kön tills fronten kommer (eller
        // timeout), annars exporteras det utan PiP trots dubbel.
        val waiting = if (force || !pipEnabled()) emptyList() else
            deferredBufferExports.filter {
                it.sourceUri.toString() in released && it.isMain &&
                    it.state.dualExpected && it.state.frontUri == null
            }
        waiting.forEach { deferred ->
            deferred.state.pendingMainExport = { releaseDeferredLockedExports(force = true) }
            segmentHandler.postDelayed({
                deferred.state.pendingMainExport?.let { pending ->
                    deferred.state.pendingMainExport = null
                    pending()
                }
            }, PipLogic.FRONT_WAIT_MS)
        }
        val toExport = deferredBufferExports.filter {
            it.sourceUri.toString() in released && it !in waiting
        }
        deferredBufferExports.removeAll(toExport)
        toExport.forEach { deferred ->
            saveTelemetryOnce(deferred.state, deferred.segmentCreatedAtMs)
            enqueueExport(
                deferred.sourceUri, deferred.stabilization, deferred.burnHud,
                deferred.keepOriginal, deferred.state, locked = true,
                outputTagOverride = deferred.outputTagOverride,
                bufferOwned = true,
                segmentCreatedAtMs = deferred.segmentCreatedAtMs,
                pipUri = deferred.pipUri ?: pipUriFor(deferred.state),
                pipExpected = deferred.isMain && deferred.state.dualExpected && pipEnabled(),
            )
        }
    }

    /**
     * Buffertsessionen slutade: väntande segment inom 2-minutersfönstret
     * exporteras nu i stället för att omkodas löpande under körningen.
     * Stoppade användaren själv låses fönstret (avsikt att behålla);
     * vid autostopp förblir klippen olåsta buffert med ursprunglig tid
     * och raderas av buffertregeln när de passerar fönstret. Utgångna
     * segment kastas oomkodade.
     */
    private fun onBufferSessionEnded(state: SegmentState, force: Boolean = false) {
        if (!state.bufferOwned && deferredBufferExports.isEmpty() &&
            pendingTelemetry.isEmpty()) return
        // PiP (v10.45): buffertstopp exporterade bakfilmen direkt vid
        // bakens Finalize – innan frontfilen avslutats – så pipUri
        // blev null trots dubbel kamera. Vänta på fronten (eller
        // timeout) innan de väntande segmenten släpps.
        if (!force && pipEnabled() && deferredBufferExports.any {
                it.isMain && it.state.dualExpected && it.state.frontUri == null
            }) {
            statusText.text = tr("Väntar på frontfil för bild-i-bild…")
            state.pendingMainExport = { onBufferSessionEnded(state, force = true) }
            segmentHandler.postDelayed({
                state.pendingMainExport?.let { pending ->
                    state.pendingMainExport = null
                    pending()
                }
            }, PipLogic.FRONT_WAIT_MS)
            return
        }
        // Sessionens eget fönster, även om Pro hunnit ändras (v10.36).
        val windowMs = if (sessionBufferMs > 0L) sessionBufferMs else bufferMs()
        val keep = BufferLogic.pendingToKeepOnSessionStop(
            deferredBufferExports.map { it.pending }, System.currentTimeMillis(),
            windowMs,
        ).map { it.uri }.toSet()
        val toExport = deferredBufferExports.filter { it.sourceUri.toString() in keep }
        deferredBufferExports.clear()
        // Telemetri för behållna segment sparas, utgången kastas (v10.36).
        val keepTelemetry = pendingTelemetry.filter {
            it.segmentCreatedAtMs > System.currentTimeMillis() - windowMs
        }
        pendingTelemetry.clear()
        keepTelemetry.forEach { saveTelemetryOnce(it.state, it.segmentCreatedAtMs) }
        toExport.forEach { deferred ->
            if (sessionStoppedManually) segmentStore.lock(deferred.sourceUri)
            saveTelemetryOnce(deferred.state, deferred.segmentCreatedAtMs)
            enqueueExport(
                deferred.sourceUri, deferred.stabilization, deferred.burnHud,
                deferred.keepOriginal, deferred.state,
                locked = sessionStoppedManually || segmentStore.isLocked(deferred.sourceUri),
                outputTagOverride = deferred.outputTagOverride,
                bufferOwned = true,
                segmentCreatedAtMs = deferred.segmentCreatedAtMs,
                pipUri = deferred.pipUri ?: pipUriFor(deferred.state),
                pipExpected = deferred.isMain && deferred.state.dualExpected && pipEnabled(),
            )
        }
        // Sessionens eget fönster, inte aktuellt (v10.38).
        cleanupExpiredBuffer(windowMs)
    }

    // ---------- Beständig PiP-status + felpopup (v10.47) ----------

    private fun pipStatusPrefs() = getSharedPreferences("pip_export", MODE_PRIVATE)

    /** Senaste PiP-exportstatus ur prefs, eller null om ingen ännu. */
    private fun lastPipStatus(): PipLogic.ExportStatus? =
        PipLogic.ExportStatus.decode(pipStatusPrefs().getString("last_status", null))

    /**
     * Sparar statusen beständigt (filmlistans översta rad) och vid
     * fel köar/visar popupen. Lyckad PiP ger ingen popup.
     */
    private fun recordPipStatus(status: PipLogic.ExportStatus) {
        pipStatusPrefs().edit().putString("last_status", status.encode()).apply()
        if (status.isFailure) queueErrorPopup(status.encode())
    }

    /**
     * Felpopup (Olegs önskemål v10.47): tydlig titel, exakt orsak
     * med felkod, OK-knapp, försvinner inte av sig själv. I
     * bakgrunden/släckt skärm köas den i prefs och visas i onResume.
     * [encoded] är ExportStatus.encode() eller "EXPORT|<meddelande>"
     * för annan export (t.ex. GoPro/HUD) utan PiP-status.
     */
    private fun queueErrorPopup(encoded: String) {
        pipStatusPrefs().edit().putString("pending_popup", encoded).apply()
        if (PipLogic.popupDecision(activityResumed, errorPopupShowing) ==
            PipLogic.PopupDecision.SHOW_NOW && !isDestroyed) {
            showPendingErrorPopup()
        }
    }

    private fun showPendingErrorPopup() {
        if (errorPopupShowing || isDestroyed) return
        val encoded = pipStatusPrefs().getString("pending_popup", null) ?: return
        val status = PipLogic.ExportStatus.decode(encoded)
        val title: String
        val message: String
        if (status != null) {
            title = tr("⚠ Bild-i-bild misslyckades")
            message = pipStatusDetail(status) + "\n\n" +
                tr("Originalen finns kvar – ingen film har raderats.")
        } else if (encoded.startsWith("CLOUD|")) {
            title = tr("⚠ Molnuppladdningen misslyckades")
            message = encoded.removePrefix("CLOUD|") + "\n\n" +
                tr("Klippet finns kvar på telefonen – inget har raderats.")
        } else {
            title = tr("⚠ Exporten misslyckades")
            message = encoded.removePrefix("EXPORT|") + "\n\n" +
                tr("Originalen finns kvar – ingen film har raderats.")
        }
        errorPopupShowing = true
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton(tr("OK")) { _, _ ->
                errorPopupShowing = false
                pipStatusPrefs().edit().remove("pending_popup").apply()
            }
            .show()
    }

    /** Detaljrader för statusrad/popup: orsak, tid, strategi, mått. */
    private fun pipStatusDetail(status: PipLogic.ExportStatus): String {
        val lines = mutableListOf<String>()
        if (status.reason.isNotBlank()) lines += trf("Orsak: %s", tr(status.reason))
        if (status.timeMs > 0L) {
            val time = java.text.SimpleDateFormat("d MMM, HH:mm:ss", Locale.getDefault())
                .format(java.util.Date(status.timeMs))
            lines += trf("Tid: %s", time)
        }
        status.strategy?.let { lines += trf("Strategi: %s", it.name) }
        status.back?.let { lines += trf("Bak: %s", it.describe()) }
        status.front?.let { lines += trf("Front: %s", it.describe()) }
        return lines.joinToString("\n")
    }

    /** Rubrik för filmlistans statusrad, översatt. */
    private fun pipStatusHeadline(status: PipLogic.ExportStatus): String = when (status.outcome) {
        PipLogic.PipOutcome.SUCCESS -> tr("Senaste bild-i-bild-export: lyckades ✓")
        PipLogic.PipOutcome.FAILED -> tr("Senaste bild-i-bild-export: misslyckades ⚠")
        PipLogic.PipOutcome.NOT_ATTEMPTED ->
            tr("Senaste bild-i-bild-export: genomfördes inte ⚠")
    }

    /** Original vars HUD-export misslyckades, beständigt märkta i filmlistan. */
    private fun failedHudPrefs() = getSharedPreferences("hud_export", MODE_PRIVATE)

    private fun markHudExportFailed(sourceUri: android.net.Uri, failed: Boolean) {
        val prefs = failedHudPrefs()
        val current = prefs.getStringSet("failed_sources", emptySet())?.toMutableSet()
            ?: mutableSetOf()
        if (failed) current += sourceUri.toString() else current -= sourceUri.toString()
        prefs.edit().putStringSet("failed_sources", current).apply()
    }

    private fun enqueueExport(
        sourceUri: android.net.Uri,
        stabilization: RecordingStabilizer.Strength,
        burnHud: Boolean,
        keepOriginal: Boolean,
        state: SegmentState,
        locked: Boolean,
        outputTagOverride: String? = null,
        bufferOwned: Boolean = false,
        segmentCreatedAtMs: Long = System.currentTimeMillis(),
        attempt: Int = 0,
        pipUri: android.net.Uri? = null,
        /** Dubbelinspelning med PiP på: fronten förväntas ingå (v10.47). */
        pipExpected: Boolean = false,
        recordPipSkip: Boolean = true,
    ): Boolean {
        if (!ExportLogic.shouldExport(burnHud, stabilization == RecordingStabilizer.Strength.OFF, state.trigger)) {
            return false
        }
        // Dubblettvakt (v10.42): exporterar redan samma original –
        // köa aldrig en andra HUD-kopia av samma segment. Omförsöket
        // efter ett misslyckande påverkas inte: callbacken tar bort
        // URI:n ur mängden innan den köar omförsöket.
        if (sourceUri.toString() in exportingSourceUris) return true
        // PiP förväntades men frontfilen saknas (v10.47): beständig
        // status + felpopup i stället för tyst export utan front.
        if (pipExpected && pipUri == null && recordPipSkip) {
            recordPipStatus(PipLogic.ExportStatus(
                outcome = PipLogic.PipOutcome.NOT_ATTEMPTED,
                reason = "Frontfilmen saknades när exporten startade",
                timeMs = System.currentTimeMillis(),
            ))
        }
        // Omförsöket (attempt 1) kör enklast möjliga väg till inbränd HUD:
        // ingen digital stabiliseringsanalys, H.264 i stället för H.265.
        val useHevc = attempt == 0 &&
            videoPrefs().getBoolean(SettingsLogic.KEY_USE_HEVC, SettingsLogic.DEFAULT_USE_HEVC)
        pendingExports++
        exportingSourceUris += sourceUri.toString()
        // Frontoriginalet skyddas under hela PiP-exporten (v10.49):
        // buffert-/looprensning får inte radera det ur kön.
        pipUri?.let { exportingSourceUris += it.toString() }
        refreshGuardService()
        stabilizer.enqueue(
            sourceUri, stabilization, state.hudSamples.toList(), null, useHevc,
            includeHud = burnHud,
            triggerLabel = state.trigger.label,
            startedWallMs = state.startedWallMs,
            outputTag = HudExportLogic.outputTag(
                outputTagOverride ?: state.trigger.fileTag, burnHud),
            pipUri = pipUri,
        ) { uri, message, pipIncluded, pipStatus ->
            pendingExports = (pendingExports - 1).coerceAtLeast(0)
            exportingSourceUris -= sourceUri.toString()
            pipUri?.let { exportingSourceUris -= it.toString() }
            if (uri != null && isReadableNonEmpty(uri)) {
                markHudExportFailed(sourceUri, failed = false)
                // Incident kan ha låst originalet medan exporten pågick:
                // exportkopian ska då också vara låst. Kopian ärver
                // segmentets ursprungliga tid och buffertägande (v10.32),
                // fångat vid segmentet – inte sessionBuffer/exportsluttiden
                // nu – så den låses/raderas tillsammans med originalet
                // även om exporten blev klar efter buffertstopp.
                val lockedNow = locked || state.locked || segmentStore.isLocked(sourceUri)
                val copyRecord = BufferLogic.exportCopyRecord(
                    copyUri = uri.toString(), sizeBytes = 0L,
                    sourceCreatedAtMs = segmentCreatedAtMs,
                    locked = lockedNow, bufferOwned = bufferOwned,
                    bufferWindowMs = state.bufferWindowMs,
                )
                segmentStore.register(
                    uri, locked = copyRecord.locked,
                    bufferOwned = copyRecord.bufferOwned,
                    createdAtMs = copyRecord.createdAtMs,
                    bufferWindowMs = copyRecord.bufferWindowMs,
                    // PiP-märkning per film (v10.47): ✓ PiP / ⚠ UTAN PiP.
                    pipMark = PipLogic.markFor(pipExpected || pipUri != null, pipIncluded),
                )
                if (lastVideoUri == sourceUri) lastVideoUri = uri
                // En film (v10.45): verifierad PiP-export raderar
                // BÅDA originalen – kvar i filmlistan finns bara den
                // kombinerade filmen (låst/registrerad ovan, så
                // låsning och bevisklipp fungerar på den). Vid
                // misslyckad PiP rörs originalen aldrig.
                if (PipLogic.shouldDeleteOriginalsAfterPip(pipIncluded, true)) {
                    // Indexposten tas bara bort om filen verkligen
                    // raderades (v10.49), annars föräldralöst original.
                    if (runCatching { contentResolver.delete(sourceUri, null, null) }
                            .getOrDefault(0) > 0) segmentStore.remove(sourceUri)
                    pipUri?.let { front ->
                        if (runCatching { contentResolver.delete(front, null, null) }
                                .getOrDefault(0) > 0) segmentStore.remove(front)
                    }
                    lastVideoUri = uri
                } else if (ExportLogic.shouldDeleteOriginal(keepOriginal, true, true)) {
                    if (runCatching { contentResolver.delete(sourceUri, null, null) }
                            .getOrDefault(0) > 0) segmentStore.remove(sourceUri)
                }
                val protected = deferredBufferExports.map { it.sourceUri.toString() }.toSet() +
                    exportingSourceUris + uri.toString()
                segmentStore.enforceLoop(sessionLoopLimitBytes, protectedUris = protected)
            }
            var displayMessage = message
            val willRetry = (uri == null || !isReadableNonEmpty(uri)) &&
                HudExportLogic.shouldRetryExport(burnHud, attempt)
            if (uri == null || !isReadableNonEmpty(uri)) {
                // Exporten misslyckades: en film utan HUD ska aldrig vara
                // tyst (v10.34). Försök en gång till enklare, märk annars
                // originalet beständigt i filmlistan.
                if (HudExportLogic.shouldRetryExport(burnHud, attempt)) {
                    displayMessage = tr("HUD-export misslyckades – försöker igen utan stabilisering/H.265")
                    enqueueExport(
                        sourceUri, RecordingStabilizer.Strength.OFF, burnHud,
                        keepOriginal, state, locked,
                        outputTagOverride = outputTagOverride,
                        bufferOwned = bufferOwned,
                        segmentCreatedAtMs = segmentCreatedAtMs,
                        attempt = attempt + 1,
                        pipUri = pipUri,
                        pipExpected = pipExpected,
                        recordPipSkip = false,
                    )
                } else if (burnHud) {
                    markHudExportFailed(sourceUri, failed = true)
                    displayMessage = tr("⚠ HUD kunde inte brännas in – originalet finns kvar utan HUD (märkt i filmlistan)")
                }
            }
            // Beständig PiP-status + felpopup (v10.47), först när
            // utfallet är slutgiltigt (inte inför HUD-omförsöket).
            if (!willRetry) {
                if (pipStatus != null && (pipExpected || pipUri != null)) {
                    recordPipStatus(pipStatus)
                } else if ((uri == null || !isReadableNonEmpty(uri)) && !pipExpected) {
                    // Annan export misslyckades: popup med felet.
                    val detail = pipStatus?.reason?.takeIf { it.isNotBlank() }
                        ?.let { "\n" + trf("Orsak: %s", it) } ?: ""
                    queueErrorPopup("EXPORT|" + displayMessage + detail)
                }
            }
            // En fördröjd export kan ha passerat buffertfönstret: städa
            // utgångna olåsta segment/kopior direkt efter callbacken.
            cleanupExpiredBuffer()
            if (!isDestroyed) Toast.makeText(this, displayMessage, Toast.LENGTH_LONG).show()
            refreshGuardService()
        }
        return true
    }

    private fun scheduleSegmentRoll() {
        cancelSegmentTimer()
        if (sessionSegmentMs <= 0L) return
        val timer = Runnable {
            if (sessionActive && recording != null && incidentCountdown == null &&
                SystemClock.elapsedRealtime() - startElapsed >= sessionSegmentMs
            ) {
                // Avsluta segmentet snyggt; Finalize startar nästa automatiskt.
                restartAfterFinalize = true
                recording?.stop()
                frontRecording?.stop()
                stopExtraRecordings()
            }
        }
        segmentTimer = timer
        segmentHandler.postDelayed(timer, sessionSegmentMs)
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

    /**
     * Städar exakta dubbletter i appens egen filmmapp (v10.42): samma
     * namn + storlek + längd, en post behålls (låst/registrerad/äldst).
     * Bevisklippskopior i Download/SpeedCamGPS/Bevis rörs aldrig och
     * låsta filer raderas aldrig – se DuplicateLogic. Körs när
     * filmlistan öppnas, så gamla dubbletter försvinner av sig själva.
     */
    private fun cleanupDuplicateVideos() {
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val rows = mutableListOf<DuplicateLogic.MediaVideoRow>()
        runCatching {
            contentResolver.query(
                collection,
                arrayOf(
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.SIZE,
                    MediaStore.Video.Media.DURATION,
                    MediaStore.Video.Media.DATE_ADDED,
                    MediaStore.Video.Media.RELATIVE_PATH,
                ),
                "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
                arrayOf("Movies/SpeedCamGPS%"),
                null,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val pathCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.RELATIVE_PATH)
                while (cursor.moveToNext()) {
                    val uri = android.content.ContentUris.withAppendedId(
                        collection, cursor.getLong(idCol))
                    rows += DuplicateLogic.MediaVideoRow(
                        uri = uri.toString(),
                        displayName = cursor.getString(nameCol) ?: continue,
                        sizeBytes = cursor.getLong(sizeCol),
                        durationMs = cursor.getLong(durationCol),
                        dateAddedSeconds = cursor.getLong(dateCol),
                        relativePath = cursor.getString(pathCol) ?: continue,
                    )
                }
            }
        }
        if (rows.size < 2) return
        val records = segmentStore.records()
        val toDelete = DuplicateLogic.duplicatesToDelete(
            rows,
            registeredUris = records.map { it.uri }.toSet(),
            lockedUris = records.filter { it.locked }.map { it.uri }.toSet(),
        )
        toDelete.forEach { uriString ->
            val uri = android.net.Uri.parse(uriString)
            // Export pågår eller väntar för originalet: rör aldrig posten.
            if (uriString in exportingSourceUris) return@forEach
            if (deferredBufferExports.any { it.sourceUri.toString() == uriString }) {
                return@forEach
            }
            runCatching { contentResolver.delete(uri, null, null) }
            segmentStore.remove(uri)
        }
    }

    /** Refreshes recordings from the app's movie folder whenever the gallery opens. */
    private fun showRecentVideos() {
        cleanupDuplicateVideos()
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
            Toast.makeText(this, tr("Kunde inte läsa filmerna"), Toast.LENGTH_LONG).show()
        }

        if (videos.isEmpty()) {
            val status = lastPipStatus()
            val message = tr("Inga filmer sparade ännu. Dina inspelningar visas här.") +
                if (status != null) "\n\n" + pipStatusHeadline(status) +
                    "\n" + pipStatusDetail(status) else ""
            AlertDialog.Builder(this).setTitle(tr("Senaste filmerna"))
                .setMessage(message)
                .setPositiveButton(tr("Stäng"), null).show()
            return
        }

        // Miniatyrbild bredvid varje film: original, exporter, segment,
        // låsta incidentsegment, frontvideo och automatiska inspelningar.
        val lockedUris = segmentStore.records().filter { it.locked }.map { it.uri }.toSet()
        val cloudStatusByName = cloudVault.statusByFileName()
        val pipMarks = segmentStore.records().associate { it.uri to it.pipMark }
        // HUD-status per original (v10.34): pågående export, väntande
        // buffertsegment och misslyckad export märks ärligt i listan.
        val deferredUris = deferredBufferExports.map { it.sourceUri.toString() }.toSet()
        val failedUris = failedHudPrefs().getStringSet("failed_sources", emptySet())
            ?: emptySet()
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        var dialog: AlertDialog? = null
        // Beständig PiP-exportstatus överst (v10.47): läsbar i
        // efterhand, markerbar text för skärmbild/kopiering.
        lastPipStatus()?.let { status ->
            list.addView(TextView(this).apply {
                text = pipStatusHeadline(status) +
                    pipStatusDetail(status).takeIf { it.isNotBlank() }
                        ?.let { "\n" + it }.orEmpty()
                setTextColor(when (status.outcome) {
                    PipLogic.PipOutcome.SUCCESS -> 0xFF7BD88A.toInt()
                    else -> 0xFFFFB74D.toInt()
                })
                textSize = 13f
                setTextIsSelectable(true)
                setPadding(dp(6), dp(6), dp(6), dp(8))
            })
        }
        list.addView(TextView(this).apply {
            text = tnote("film_legend")
            setTextColor(0xFFB8BDC7.toInt())
            textSize = 12f
            setPadding(dp(6), dp(4), dp(6), dp(8))
        })
        videos.forEach { video ->
            val minutes = (video.durationMs / 60000L).toString().padStart(2, '0')
            val seconds = ((video.durationMs / 1000L) % 60L).toString().padStart(2, '0')
            val date = java.text.SimpleDateFormat("d MMM, HH:mm", Locale.getDefault())
                .format(java.util.Date(video.dateAddedSeconds * 1000L))
            val hudState = when (video.uri.toString()) {
                in exportingSourceUris -> HudExportLogic.HudState.EXPORTING
                in deferredUris -> HudExportLogic.HudState.DEFERRED_BUFFER
                in failedUris -> HudExportLogic.HudState.FAILED
                else -> HudExportLogic.HudState.NONE
            }
            val badge = VideoLabelLogic.badge(
                video.name, video.uri.toString() in lockedUris, hudState,
                pipMarks[video.uri.toString()] ?: PipLogic.PipMark.UNKNOWN) { tr(it) }
            // Molnstatus per klipp (v10.51): ☁ uppladdat/väntar/fel.
            val cloudBadge = CloudLogic.badgeKey(cloudStatusByName[video.name])
                ?.let { tr(it) }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(6), dp(6), dp(6))
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dialog?.dismiss()
                    showVideoOptions(video, video.uri.toString() in lockedUris)
                }
            }
            val thumbnail = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(96), dp(54)).apply { marginEnd = dp(12) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(0xFF23262D.toInt())
                contentDescription = trf("Miniatyr för %s", video.name)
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
                text = listOfNotNull("$date  •  $minutes:$seconds", badge, cloudBadge)
                    .joinToString("  •  ")
                setTextColor(0xFFB8BDC7.toInt())
                textSize = 12f
            })
            row.addView(thumbnail)
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            list.addView(row)
        }
        val scroll = ScrollView(this).apply { addView(list) }
        dialog = AlertDialog.Builder(this).setTitle(tr("Senaste filmerna"))
            .setView(scroll)
            .setPositiveButton(tr("Stäng"), null)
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
        // Centrerad i rätt aspekt (v10.49): tidigare MATCH_PARENT×330dp
        // med standardgravity uppe/vänster – stående film hamnade i
        // vänstra halvan med grå yta till höger. Nu svart bakgrund,
        // gravity CENTER och storlek satt efter filmens visningsmått
        // (rotation inräknad) så hela bilden syns, centrerad.
        val metrics = resources.displayMetrics
        val maxW = (metrics.widthPixels * 0.92f).toInt()
        val maxH = (metrics.heightPixels * 0.72f).toInt()
        val frame = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(videoView, FrameLayout.LayoutParams(maxW, maxH).apply {
                gravity = android.view.Gravity.CENTER
            })
        }
        videoView.setOnPreparedListener { mp ->
            val rotation = runCatching {
                val r = android.media.MediaMetadataRetriever()
                try {
                    r.setDataSource(this, video.uri)
                    r.extractMetadata(
                        android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION
                    )?.toIntOrNull() ?: 0
                } finally { runCatching { r.release() } }
            }.getOrDefault(0)
            val (w, h) = VideoDisplayLogic.fitSize(
                mp.videoWidth, mp.videoHeight, rotation, maxW, maxH)
            if (w > 0 && h > 0) {
                videoView.layoutParams = FrameLayout.LayoutParams(w, h).apply {
                    gravity = android.view.Gravity.CENTER
                }
            }
            mp.start()
        }
        videoView.setVideoURI(video.uri)
        val dialog = AlertDialog.Builder(this).setTitle(video.name).setView(frame)
            .setPositiveButton(tr("Stäng"), null).create()
        dialog.setOnDismissListener { videoView.stopPlayback() }
        dialog.show()
    }

    /** Val för en film i listan: spela, bevisklipp (Pro) eller dela. */
    private fun showVideoOptions(video: RecentVideo, locked: Boolean) {
        val evidenceLabel = when {
            ProLogic.evidenceLocked(isPro()) -> tr("Skapa bevisklipp 🔒 PRO")
            !locked -> tr("Skapa bevisklipp (kräver låst klipp 🔒)")
            else -> tr("Skapa bevisklipp")
        }
        val cloudItem = cloudVault.statusByFileName()[video.name]
        val cloudLabel = when (cloudItem?.status) {
            CloudLogic.CloudStatus.UPLOADED -> tr("Ta bort från molnvalvet")
            CloudLogic.CloudStatus.QUEUED, CloudLogic.CloudStatus.UPLOADING ->
                tr("☁ väntar på uppladdning")
            else -> tr("Ladda upp till molnvalvet (Pro)")
        }
        val options = arrayOf(tr("Spela upp"), evidenceLabel, cloudLabel, tr("Dela film"))
        AlertDialog.Builder(this).setTitle(video.name)
            .setItems(options) { _, index ->
                when (index) {
                    0 -> playVideoInsideApp(video)
                    1 -> createEvidencePackage(video, locked)
                    2 -> cloudActionForVideo(video, locked, cloudItem)
                    3 -> shareVideo(video.uri)
                }
            }
            .setNegativeButton(tr("Stäng"), null)
            .show()
    }

    private fun shareVideo(uri: android.net.Uri) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, tr("Dela video till…")))
    }

    /**
     * Bevisklipp (v10.35, Pro): kopierar ett låst klipp till
     * Download/SpeedCamGPS/Bevis/<datum-tid>/ tillsammans med en
     * HTML-rapport (tidsstämpel, GPS start/slut, max-/snittshastighet,
     * G-kraftstopp, ruttbild och SHA-256 av videofilen) och telemetri-
     * CSV:n om den hittas. Saknas telemetri säger rapporten det rakt ut.
     * Körs i bakgrunden; resultatet kan delas direkt.
     */
    private fun createEvidencePackage(video: RecentVideo, locked: Boolean) {
        if (ProLogic.evidenceLocked(isPro())) {
            Toast.makeText(this, tr("Bevisklipp kräver SpeedCam Pro 🔒"), Toast.LENGTH_LONG).show()
            showProScreen()
            return
        }
        if (!locked) {
            Toast.makeText(
                this,
                tr("Bevisklipp skapas från låsta klipp 🔒 – lås via SPARA, ryck eller STOPPA BUFFERT först"),
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        // Dubblettvakt (v10.42): paketet kopierar filmen med samma
        // namn/storlek till Download/SpeedCamGPS/Bevis – ett dubbeltryck
        // medan kopieringen pågår gav två identiska filmkopior som
        // filhanterarens Videor-vy visade bredvid originalet.
        if (evidencePackageInProgress) {
            Toast.makeText(this, tr("Bevisklipp skapas redan…"), Toast.LENGTH_SHORT).show()
            return
        }
        evidencePackageInProgress = true
        Toast.makeText(this, tr("Skapar bevisklipp…"), Toast.LENGTH_SHORT).show()
        thumbnailExecutor.execute {
            val result = runCatching { buildEvidencePackage(video) }
            runOnUiThread {
                evidencePackageInProgress = false
                result.onSuccess { uris ->
                    // Molnvalvet (v10.51): bevisklippet (film + rapport
                    // + telemetri) köas automatiskt om molnet är på.
                    enqueueEvidenceToCloud(uris)
                    AlertDialog.Builder(this)
                        .setTitle(tr("Bevisklipp klart ✓"))
                        .setMessage(
                            tr("Paketet ligger i Download/SpeedCamGPS/Bevis/ med film, rapport (rapport.html) och kontrollsumma.")
                        )
                        .setNegativeButton(tr("Stäng"), null)
                        .setPositiveButton(tr("Dela paket")) { _, _ ->
                            shareEvidencePackage(uris)
                        }
                        .show()
                }.onFailure {
                    Toast.makeText(
                        this,
                        trf("Bevisklippet kunde inte skapas: %s", it.message ?: tr("okänt fel")),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    /** Bygger paketet; returnerar URI:er för delning (film, rapport, ev. CSV). */
    private fun buildEvidencePackage(video: RecentVideo): List<android.net.Uri> {
        val createdAtMs = System.currentTimeMillis()
        val relativePath =
            "Download/SpeedCamGPS/Bevis/${EvidenceLogic.folderName(createdAtMs)}"
        // Alla skapade filer spåras: misslyckas något mitt i tas det
        // halvfärdiga paketet bort i stället för att lämna en ensam
        // filmkopia utan rapport/kontrollsumma (v10.36).
        val inserted = mutableListOf<android.net.Uri>()

        fun insertDownload(name: String, mimeType: String): android.net.Uri {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                // Osynlig för andra appar tills filen är färdigskriven.
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("kunde inte skapa $name")
            inserted += uri
            return uri
        }

        fun finishDownload(uri: android.net.Uri) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            contentResolver.update(uri, values, null, null)
        }

        try {
            // Kopiera filmen och räkna kontrollsumman på samma ström.
            val videoCopyUri = insertDownload(video.name, "video/mp4")
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            var copiedBytes = 0L
            val input = contentResolver.openInputStream(video.uri)
                ?: throw IllegalStateException("kunde inte läsa filmen")
            input.use { source ->
                val output = contentResolver.openOutputStream(videoCopyUri)
                    ?: throw IllegalStateException("kunde inte skriva filmkopian")
                output.use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = source.read(buffer)
                        if (read <= 0) break
                        digest.update(buffer, 0, read)
                        sink.write(buffer, 0, read)
                        copiedBytes += read
                    }
                }
            }
            if (copiedBytes <= 0L) {
                throw IllegalStateException("filmen var tom eller kunde inte läsas")
            }
            finishDownload(videoCopyUri)
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }

            // Telemetri matchas mot segmentets egen sluttid ur registret,
            // inte MediaStore-datumet (exportens sluttid för HUD-kopior
            // kunde matcha grannsegmentets CSV, v10.36).
            val recordCreatedAtMs = segmentStore.records()
                .firstOrNull { it.uri == video.uri.toString() }?.createdAtMs ?: 0L
            val matchTimeMs = EvidenceLogic.telemetryMatchTimeMs(
                recordCreatedAtMs, video.dateAddedSeconds * 1000L)
            val csv = findTelemetryCsv(matchTimeMs)
            val points = csv?.second?.let { EvidenceLogic.parseCsv(it) } ?: emptyList()
            val stats = EvidenceLogic.stats(points)
            val report = EvidenceLogic.reportHtml(
                videoFileName = video.name,
                videoSizeBytes = copiedBytes,
                videoDurationMs = video.durationMs,
                sha256 = sha256,
                createdAtMs = createdAtMs,
                stats = stats,
                points = points,
            )
            val reportUri = insertDownload("rapport.html", "text/html")
            contentResolver.openOutputStream(reportUri)?.bufferedWriter()?.use {
                it.write(report)
            } ?: throw IllegalStateException("kunde inte skriva rapporten")
            finishDownload(reportUri)

            val uris = mutableListOf(videoCopyUri, reportUri)
            if (csv != null) {
                val csvUri = insertDownload("telemetri.csv", "text/csv")
                contentResolver.openOutputStream(csvUri)?.bufferedWriter()?.use {
                    it.write(csv.second)
                } ?: throw IllegalStateException("kunde inte skriva telemetrin")
                finishDownload(csvUri)
                uris += csvUri
            }
            return uris
        } catch (e: Exception) {
            inserted.forEach { uri ->
                runCatching { contentResolver.delete(uri, null, null) }
            }
            throw e
        }
    }

    /**
     * Hittar telemetri-CSV:n för en film i Download/SpeedCamGPS.
     * Returnerar (filnamn, innehåll) eller null om ingen CSV matchar
     * filmens sluttid tillräckligt nära.
     */
    private fun findTelemetryCsv(videoEndMs: Long): Pair<String, String>? {
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val candidates = mutableListOf<Pair<String, android.net.Uri>>()
        runCatching {
            contentResolver.query(
                collection,
                arrayOf(
                    MediaStore.Downloads._ID,
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.RELATIVE_PATH,
                ),
                "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                arrayOf("Download/SpeedCamGPS%"),
                null,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                val pathCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.RELATIVE_PATH)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameCol) ?: continue
                    val path = cursor.getString(pathCol) ?: continue
                    // Bara telemetri i huvudmappen, inte gamla bevipaket.
                    if (!path.trimEnd('/').endsWith("Download/SpeedCamGPS")) continue
                    if (EvidenceLogic.csvMillis(name) == null) continue
                    candidates += name to android.content.ContentUris.withAppendedId(
                        collection, cursor.getLong(idCol))
                }
            }
        }
        val bestName = EvidenceLogic.nearestCsvName(
            candidates.map { it.first }, videoEndMs,
        ) ?: return null
        val bestUri = candidates.first { it.first == bestName }.second
        val text = runCatching {
            contentResolver.openInputStream(bestUri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull() ?: return null
        return bestName to text
    }

    private fun shareEvidencePackage(uris: List<android.net.Uri>) {
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            // ClipData krävs för att läsbehörigheten ska gälla alla
            // filer i paketet, inte bara den första (v10.36).
            clipData = android.content.ClipData(
                "Bevisklipp",
                arrayOf("*/*"),
                android.content.ClipData.Item(uris.first()),
            ).apply {
                uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) }
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, tr("Dela bevisklipp till…")))
    }

    /** Uses Android Sharesheet: the receiving social app controls whether it accepts/uploads the file. */
    private fun shareLatestVideo() {
        val uri = lastVideoUri
        if (uri == null) {
            Toast.makeText(this, tr("Spela in och spara en video först"), Toast.LENGTH_LONG).show()
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, tr("Dela video till…")))
    }

    // ---- Externa kameror / GoPro (v10.43) ----

    private var goProBle: GoProBle? = null
    private var goProDevices: List<android.bluetooth.BluetoothDevice> = emptyList()
    private var goProStatusText: TextView? = null
    private var goProDeviceList: LinearLayout? = null

    private fun goProSyncEnabled(): Boolean =
        videoPrefs().getBoolean("gopro_sync", false)

    private fun goPro(): GoProBle = goProBle ?: GoProBle(
        applicationContext,
        onStatus = { status ->
            runOnUiThread {
                val text = when {
                    status == "connected" -> tr("GoPro ansluten ✓")
                    status == "connecting" -> tr("Ansluter till GoPro…")
                    status == "disconnected" -> tr("GoPro frånkopplad")
                    status == "recording" -> tr("GoPro spelar in ●")
                    status == "bluetooth_off" -> tr("Bluetooth är avstängt")
                    status.startsWith("scan_failed") -> tr("GoPro-sökningen misslyckades")
                    else -> tr("Kunde inte ansluta till GoPro")
                }
                goProStatusText?.text = text
                if (status == "connected" || status == "recording") {
                    statusText.text = text
                }
            }
        },
        onDevices = { devices ->
            runOnUiThread {
                goProDevices = devices
                refreshGoProDeviceList()
            }
        },
    ).also { goProBle = it }

    @android.annotation.SuppressLint("MissingPermission")
    private fun refreshGoProDeviceList() {
        val list = goProDeviceList ?: return
        list.removeAllViews()
        if (goProDevices.isEmpty()) {
            list.addView(TextView(this).apply {
                text = tr("Ingen GoPro hittad ännu – sätt kameran i parkopplingsläge och sök igen")
                textSize = 13f
                setTextColor(Color.DKGRAY)
            })
            return
        }
        goProDevices.forEach { device ->
            list.addView(Button(this).apply {
                text = device.name ?: "GoPro"
                isAllCaps = false
                setOnClickListener { goPro().connect(device) }
            })
        }
    }

    private fun showGoProSettings() {
        val prefs = videoPrefs()
        val syncCheck = android.widget.CheckBox(this).apply {
            text = tr("Synka GoPro start/stopp med appens inspelning")
            isChecked = prefs.getBoolean("gopro_sync", false)
            textSize = 16f
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("gopro_sync", checked).apply()
            }
        }
        val explanation = TextView(this).apply {
            text = tr("En GoPro kan inte bli en lins i appen. Via Open GoPro (HERO9 och nyare) kan appen hitta kameran via Bluetooth, starta/stoppa dess inspelning synkat med telefonens frontkamera och bränna in HUD i GoPro-filmen efteråt via import. Ingen live-HUD från GoPro. Overifierat mot fysisk kamera ännu.")
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(8), 0, dp(8))
        }
        goProStatusText = TextView(this).apply {
            text = if (goProBle?.isConnected == true) tr("GoPro ansluten ✓")
                else tr("Ingen GoPro ansluten")
            textSize = 14f
            setPadding(0, dp(8), 0, dp(4))
        }
        goProDeviceList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        refreshGoProDeviceList()
        val scanButton = Button(this).apply {
            text = tr("Sök GoPro via Bluetooth")
            isAllCaps = false
            setOnClickListener { startGoProScan() }
        }
        val importButton = Button(this).apply {
            text = tr("Importera GoPro-film och bränn in HUD")
            isAllCaps = false
            setOnClickListener {
                runCatching {
                    goProImportLauncher.launch(arrayOf("video/*"))
                }.onFailure {
                    Toast.makeText(this@MainActivity,
                        tr("Kunde inte öppna filväljaren"), Toast.LENGTH_LONG).show()
                }
            }
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
            addView(explanation)
            addView(syncCheck)
            addView(goProStatusText)
            addView(scanButton)
            addView(goProDeviceList)
            addView(importButton)
        }
        val scroll = ScrollView(this).apply { addView(layout) }
        AlertDialog.Builder(this)
            .setTitle(tr("Externa kameror"))
            .setView(scroll)
            .setNegativeButton(tr("Stäng")) { _, _ ->
                goProBle?.stopScan()
                goProStatusText = null
                goProDeviceList = null
            }
            .show()
    }

    private fun startGoProScan() {
        if (Build.VERSION.SDK_INT >= 31) {
            val needed = listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            ).filter {
                ContextCompat.checkSelfPermission(this, it) !=
                    PackageManager.PERMISSION_GRANTED
            }
            if (needed.isNotEmpty()) {
                bluetoothPermissionLauncher.launch(needed.toTypedArray())
                return
            }
        }
        goProStatusText?.text = tr("Söker GoPro…")
        if (!goPro().startScan()) {
            goProStatusText?.text = tr("Bluetooth är avstängt")
        }
    }

    /** Synkad GoPro-start/stopp med appens inspelning (av som standard). */
    private fun syncGoProRecording(start: Boolean) {
        if (!goProSyncEnabled()) return
        val ble = goProBle ?: return
        if (!GoProLogic.shouldSyncShutter(true, ble.state, start)) return
        if (start) ble.startRecording() else ble.stopRecording()
    }

    /**
     * Importerad GoPro-film får HUD inbränd med appens telemetri
     * (senaste segmentets sampel om de finns, annars ärlig
     * GPS SÖKER-HUD). Originalet rörs aldrig.
     */
    private fun importGoProVideo(uri: android.net.Uri) {
        val samples = currentSegmentState?.hudSamples?.toList()
            ?: hudSamples.toList()
        pendingExports++
        refreshGuardService()
        stabilizer.enqueue(
            uri,
            RecordingStabilizer.Strength.OFF,
            samples,
            null,
            useHevc = false,
            includeHud = true,
            triggerLabel = RecordingTrigger.MANUAL.label,
            startedWallMs = currentSegmentState?.startedWallMs ?: 0L,
            outputTag = "GOPRO_HUD",
        ) { exported, _, _, exportStatus ->
            pendingExports = (pendingExports - 1).coerceAtLeast(0)
            // Annan export misslyckades: felpopup (v10.47).
            if (exported == null) {
                val detail = exportStatus?.reason?.takeIf { it.isNotBlank() }
                    ?.let { "\n" + trf("Orsak: %s", it) } ?: ""
                queueErrorPopup("EXPORT|" +
                    tr("HUD kunde inte brännas in i GoPro-filmen – originalet finns kvar") +
                    detail)
            }
            if (!isDestroyed) {
                Toast.makeText(
                    this,
                    if (exported != null)
                        tr("GoPro-film klar med inbränd HUD i Movies/SpeedCamGPS")
                    else tr("HUD kunde inte brännas in i GoPro-filmen – originalet finns kvar"),
                    Toast.LENGTH_LONG,
                ).show()
            }
            refreshGuardService()
        }
        Toast.makeText(this,
            tr("Bränner in HUD i GoPro-filmen…"), Toast.LENGTH_LONG).show()
    }

    // ---- Röststyrning, olyckslarm, resedagbok (v10.43) ----

    private var speechRecognizer: android.speech.SpeechRecognizer? = null
    private var voiceListening = false
    private val voiceHandler = Handler(Looper.getMainLooper())
    private var lastLatitude: Double? = null
    private var lastLongitude: Double? = null

    private fun voiceControlEnabled(): Boolean =
        videoPrefs().getBoolean("voice_control", false)


    // ---------- Molnvalvet (v10.51, Pro) ----------

    /**
     * Kör uppladdningskön i bakgrunden om molnet är på, Pro aktivt,
     * inloggat och nätverket tillåter det. Slutgiltiga fel ger popup
     * med orsak (Olegs önskemål); retention städas samtidigt.
     * Utan konfigurerad server/inloggning händer ingenting.
     */
    private fun processCloudQueue() {
        if (!cloudVault.enabled || !cloudVault.configured || !cloudVault.signedIn) return
        val pro = isPro()
        cloudExecutor.execute {
            runCatching { cloudVault.purgeExpired() }
            val failures = runCatching { cloudVault.processQueue(pro) }
                .getOrDefault(emptyList())
            failures.forEach { item ->
                runOnUiThread {
                    queueErrorPopup("CLOUD|" + trf(
                        "%s kunde inte laddas upp till molnvalvet. Orsak: %s",
                        item.fileName, item.lastError ?: tr("okänt fel")))
                }
            }
        }
    }

    /** Köar ett färdigt bevisklipp (film/rapport/telemetri) till molnet. */
    private fun enqueueEvidenceToCloud(uris: List<android.net.Uri>) {
        if (!cloudVault.enabled || !cloudVault.configured ||
            !cloudVault.signedIn || !isPro()) return
        cloudExecutor.execute {
            uris.forEach { uri ->
                val mime = contentResolver.getType(uri) ?: when {
                    uri.toString().endsWith(".html") -> "text/html"
                    uri.toString().endsWith(".csv") -> "text/csv"
                    else -> "video/mp4"
                }
                runCatching { cloudVault.enqueue(uri, mime) }
            }
            processCloudQueue()
        }
    }

    /** Molnåtgärd för en film i listan: ladda upp eller ta bort ur molnet. */
    private fun cloudActionForVideo(
        video: RecentVideo, locked: Boolean, cloudItem: CloudLogic.QueueItem?,
    ) {
        if (cloudItem?.status == CloudLogic.CloudStatus.UPLOADED) {
            AlertDialog.Builder(this)
                .setTitle(tr("Ta bort från molnvalvet"))
                .setMessage(tr("Klippet raderas ur molnet. Filen på telefonen rörs inte."))
                .setNegativeButton(tr("Avbryt"), null)
                .setPositiveButton(tr("Ta bort")) { _, _ ->
                    cloudExecutor.execute {
                        val result = runCatching {
                            cloudVault.deleteClip(cloudItem.objectPath)
                        }
                        runOnUiThread {
                            Toast.makeText(this,
                                if (result.isSuccess) tr("Borttaget ur molnvalvet ✓")
                                else trf("Kunde inte ta bort: %s",
                                    result.exceptionOrNull()?.message ?: tr("okänt fel")),
                                Toast.LENGTH_LONG).show()
                        }
                    }
                }
                .show()
            return
        }
        if (!isPro()) {
            Toast.makeText(this, tr("Molnvalvet kräver SpeedCam Pro 🔒"),
                Toast.LENGTH_LONG).show()
            showProScreen()
            return
        }
        if (!locked) {
            Toast.makeText(this,
                tr("Bara låsta klipp 🔒 laddas upp till molnvalvet"),
                Toast.LENGTH_LONG).show()
            return
        }
        if (!cloudVault.configured || !cloudVault.signedIn || !cloudVault.enabled) {
            showCloudSettings()
            return
        }
        cloudExecutor.execute {
            val item = runCatching { cloudVault.enqueue(video.uri, "video/mp4") }
                .getOrNull()
            runOnUiThread {
                Toast.makeText(this,
                    if (item != null) tr("☁ väntar på uppladdning")
                    else tr("Filen kan inte läsas på telefonen"),
                    Toast.LENGTH_SHORT).show()
            }
            processCloudQueue()
        }
    }

    /**
     * Molnvalvets inställningar: på/av, Wi-Fi endast, inloggning,
     * återställning, radering och avancerad serverkonfig (URL +
     * anon-nyckel tills de byggs in). Av som standard; utan server
     * och inloggning lämnar ingenting telefonen.
     */
    private fun showCloudSettings() {
        if (!isPro()) {
            Toast.makeText(this, tr("Molnvalvet kräver SpeedCam Pro 🔒"),
                Toast.LENGTH_LONG).show()
            showProScreen()
            return
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
        }
        fun note(text: String) = TextView(this).apply {
            this.text = text; textSize = 13f
            setTextColor(Color.DKGRAY); setPadding(0, dp(8), 0, 0)
        }
        fun field(hint: String, value: String, password: Boolean = false) =
            EditText(this).apply {
                this.hint = hint; setText(value); textSize = 15f
                if (password) inputType =
                    android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
        val status = note(when {
            !cloudVault.configured -> tr("Molnvalvet är inte aktiverat ännu – servern kopplas in snart.")
            cloudVault.signedIn -> trf("Inloggad som %s", cloudVault.userEmail ?: "")
            else -> tr("Inte inloggad")
        })
        val enableCheck = android.widget.CheckBox(this).apply {
            text = tr("Ladda upp låsta bevisklipp automatiskt")
            isChecked = cloudVault.enabled; textSize = 16f
        }
        val wifiCheck = android.widget.CheckBox(this).apply {
            text = tr("Bara via Wi-Fi")
            isChecked = cloudVault.wifiOnly; textSize = 16f
        }
        val emailField = field(tr("E-post"), cloudVault.userEmail ?: "")
        val passwordField = field(tr("Lösenord"), "", password = true)
        val serverField = field(tr("Server-URL (avancerat)"), cloudVault.serverUrl)
        val keyField = field(tr("Anon-nyckel (avancerat)"), cloudVault.anonKey)
        layout.addView(status)
        layout.addView(enableCheck)
        layout.addView(wifiCheck)
        layout.addView(note(tr("Bevisklipp (film, rapport och telemetri) sparas privat i molnet i 90 dagar och kan återställas om telefonen försvinner. Ingenting laddas upp förrän du slår på det och loggar in.")))
        if (!cloudVault.signedIn) {
            layout.addView(emailField)
            layout.addView(passwordField)
        }
        layout.addView(serverField)
        layout.addView(keyField)
        val scroll = ScrollView(this).apply { addView(layout) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(tr("Molnvalv (Pro)"))
            .setView(scroll)
            .setNegativeButton(tr("Stäng"), null)
        if (cloudVault.signedIn) {
            dialog.setNeutralButton(tr("Logga ut")) { _, _ ->
                cloudExecutor.execute { cloudVault.signOut() }
                Toast.makeText(this, tr("Utloggad"), Toast.LENGTH_SHORT).show()
            }
            dialog.setPositiveButton(tr("Mina molnklipp")) { _, _ ->
                cloudVault.enabled = enableCheck.isChecked
                cloudVault.wifiOnly = wifiCheck.isChecked
                showCloudClips()
            }
        } else {
            dialog.setNeutralButton(tr("Skapa konto")) { _, _ ->
                cloudVault.serverUrl = serverField.text.toString()
                cloudVault.anonKey = keyField.text.toString()
                cloudAuth(emailField.text.toString(),
                    passwordField.text.toString(), signUp = true)
            }
            dialog.setPositiveButton(tr("Logga in")) { _, _ ->
                cloudVault.serverUrl = serverField.text.toString()
                cloudVault.anonKey = keyField.text.toString()
                cloudAuth(emailField.text.toString(),
                    passwordField.text.toString(), signUp = false)
            }
        }
        dialog.setOnDismissListener {
            cloudVault.enabled = enableCheck.isChecked
            cloudVault.wifiOnly = wifiCheck.isChecked
            if (serverField.text.isNotBlank()) {
                cloudVault.serverUrl = serverField.text.toString()
            }
            if (keyField.text.isNotBlank()) {
                cloudVault.anonKey = keyField.text.toString()
            }
            processCloudQueue()
        }
        dialog.show()
    }

    private fun cloudAuth(email: String, password: String, signUp: Boolean) {
        if (!CloudLogic.isValidEmail(email) || password.length < 6) {
            Toast.makeText(this,
                tr("Ange en giltig e-post och ett lösenord på minst 6 tecken"),
                Toast.LENGTH_LONG).show()
            return
        }
        if (!cloudVault.configured) {
            Toast.makeText(this,
                tr("Molnvalvet är inte aktiverat ännu – servern kopplas in snart."),
                Toast.LENGTH_LONG).show()
            return
        }
        cloudExecutor.execute {
            val result = runCatching {
                if (signUp) {
                    if (cloudVault.signUp(email, password)) "in"
                    else "confirm"
                } else {
                    cloudVault.signIn(email, password); "in"
                }
            }
            runOnUiThread {
                result.onSuccess { state ->
                    Toast.makeText(this,
                        if (state == "confirm")
                            tr("Konto skapat – bekräfta via mejlet och logga sedan in")
                        else trf("Inloggad som %s", cloudVault.userEmail ?: email),
                        Toast.LENGTH_LONG).show()
                    if (state == "in") {
                        cloudVault.enabled = true
                        processCloudQueue()
                    }
                }.onFailure { error ->
                    queueErrorPopup("CLOUD|" + trf("Inloggningen misslyckades. Orsak: %s",
                        error.message ?: tr("okänt fel")))
                }
            }
        }
    }

    /** Lista över molnklipp: återställ (ladda ner) eller radera allt. */
    private fun showCloudClips() {
        cloudExecutor.execute {
            val result = runCatching { cloudVault.listCloudClips() }
            runOnUiThread {
                result.onFailure { error ->
                    queueErrorPopup("CLOUD|" + trf(
                        "Kunde inte hämta molnklippen. Orsak: %s",
                        error.message ?: tr("okänt fel")))
                }.onSuccess { clips ->
                    if (clips.isEmpty()) {
                        AlertDialog.Builder(this)
                            .setTitle(tr("Mina molnklipp"))
                            .setMessage(tr("Inga klipp i molnvalvet ännu."))
                            .setPositiveButton(tr("Stäng"), null)
                            .setNeutralButton(tr("Radera mitt konto och all molndata")) { _, _ ->
                                confirmDeleteCloudAccount()
                            }
                            .show()
                        return@onSuccess
                    }
                    val labels = clips.map { meta ->
                        val name = meta.optString("file_name")
                        val uploaded = meta.optLong("uploaded_at_ms")
                        val date = java.text.SimpleDateFormat(
                            "d MMM, HH:mm", Locale.getDefault())
                            .format(java.util.Date(uploaded))
                        "☁ $name\n$date"
                    }.toTypedArray()
                    AlertDialog.Builder(this)
                        .setTitle(tr("Mina molnklipp"))
                        .setItems(labels) { _, index ->
                            restoreCloudClip(clips[index])
                        }
                        .setNegativeButton(tr("Stäng"), null)
                        .setNeutralButton(tr("Radera mitt konto och all molndata")) { _, _ ->
                            confirmDeleteCloudAccount()
                        }
                        .show()
                }
            }
        }
    }

    /** Laddar ner ett molnklipp till Download/SpeedCamGPS/Molnvalv. */
    private fun restoreCloudClip(meta: org.json.JSONObject) {
        val name = meta.optString("file_name").ifBlank { "bevis.mp4" }
        Toast.makeText(this, tr("Laddar ner från molnvalvet…"),
            Toast.LENGTH_SHORT).show()
        cloudExecutor.execute {
            val result = runCatching {
                val dir = java.io.File(
                    android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_DOWNLOADS),
                    "SpeedCamGPS/Molnvalv")
                val target = java.io.File(dir, name)
                cloudVault.downloadClip(meta, target)
                target
            }
            runOnUiThread {
                result.onSuccess {
                    Toast.makeText(this,
                        tr("Återställt till Download/SpeedCamGPS/Molnvalv ✓"),
                        Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    queueErrorPopup("CLOUD|" + trf(
                        "Nedladdningen misslyckades. Orsak: %s",
                        error.message ?: tr("okänt fel")))
                }
            }
        }
    }

    /** GDPR: radera konto + all molndata efter tydlig bekräftelse. */
    private fun confirmDeleteCloudAccount() {
        AlertDialog.Builder(this)
            .setTitle(tr("Radera mitt konto och all molndata"))
            .setMessage(tr("Alla klipp i molnvalvet och ditt konto raderas permanent. Filerna på telefonen rörs inte. Det går inte att ångra."))
            .setNegativeButton(tr("Avbryt"), null)
            .setPositiveButton(tr("Radera allt")) { _, _ ->
                cloudExecutor.execute {
                    val result = runCatching { cloudVault.deleteAllCloudData() }
                    runOnUiThread {
                        result.onSuccess {
                            Toast.makeText(this,
                                tr("Konto och molndata raderade ✓"),
                                Toast.LENGTH_LONG).show()
                        }.onFailure { error ->
                            queueErrorPopup("CLOUD|" +
                                (error.message ?: tr("okänt fel")))
                        }
                    }
                }
            }
            .show()
    }

    private fun showVoiceSettings() {
        val prefs = videoPrefs()
        val check = android.widget.CheckBox(this).apply {
            text = tr("Lyssna efter \"spara klipp\" under inspelning")
            isChecked = prefs.getBoolean("voice_control", false)
            textSize = 16f
        }
        val note = TextView(this).apply {
            text = tr("Säg \"spara klipp\" eller \"save clip\" så låses bufferten/segmentet som med SPARA-knappen. Mikrofonen används av både inspelningen och taligenkänningen – på vissa telefoner kan ljudet i filmen påverkas. Av som standard.")
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(12), 0, 0)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
            addView(check)
            addView(note)
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Röststyrning"))
            .setView(layout)
            .setNegativeButton(tr("Avbryt"), null)
            .setPositiveButton(tr("Spara")) { _, _ ->
                prefs.edit().putBoolean("voice_control", check.isChecked).apply()
                if (check.isChecked) {
                    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED) {
                        Toast.makeText(this,
                            tr("Mikrofonbehörighet saknas – röststyrningen kan inte lyssna"),
                            Toast.LENGTH_LONG).show()
                    } else if (recording != null) startVoiceControl()
                } else stopVoiceControl()
                Toast.makeText(this, tr("Inställningar sparade"), Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    /**
     * Startar taligenkänningsloopen (v10.43). Lyssnar bara under
     * inspelning, aldrig under samtal (AudioManager-läge), och
     * startar om efter varje resultat/fel med liten paus så den
     * inte hamrar. Nekad mikrofon eller saknad igenkänningstjänst
     * sägs ärligt i statusraden i stället för att tyst dö.
     */
    private fun startVoiceControl() {
        if (!voiceControlEnabled() || voiceListening) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED) {
            statusText.text = tr("🎙 Mikrofonbehörighet saknas")
            return
        }
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(this)) {
            statusText.text = tr("🎙 Taligenkänning saknas på telefonen")
            return
        }
        val audio = getSystemService(AUDIO_SERVICE) as? AudioManager
        if (audio != null && audio.mode != AudioManager.MODE_NORMAL) return
        voiceListening = true
        val recognizer = android.speech.SpeechRecognizer.createSpeechRecognizer(this)
        speechRecognizer = recognizer
        recognizer.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onResults(results: Bundle?) {
                val candidates = results?.getStringArrayList(
                    android.speech.SpeechRecognizer.RESULTS_RECOGNITION)
                if (VoiceCommandLogic.matchAny(candidates) ==
                    VoiceCommandLogic.Command.SAVE_CLIP) {
                    onVoiceSaveCommand()
                }
                restartVoiceControlSoon()
            }
            override fun onError(error: Int) {
                // Tystnad/timeout är normalt i bil – starta om lugnt.
                // Behörighetsfel stoppar loopen ärligt.
                if (error == android.speech.SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                    stopVoiceControl()
                    statusText.text = tr("🎙 Mikrofonbehörighet saknas")
                } else restartVoiceControlSoon()
            }
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        listenOnce(recognizer)
    }

    private fun listenOnce(recognizer: android.speech.SpeechRecognizer) {
        if (!voiceListening || recording == null) { stopVoiceControl(); return }
        val audio = getSystemService(AUDIO_SERVICE) as? AudioManager
        if (audio != null && audio.mode != AudioManager.MODE_NORMAL) {
            restartVoiceControlSoon()
            return
        }
        val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE,
                if (appLanguage == AppLanguage.ENGLISH) "en-US" else "sv-SE")
            putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        runCatching { recognizer.startListening(intent) }
            .onFailure { restartVoiceControlSoon() }
    }

    private fun restartVoiceControlSoon() {
        if (!voiceListening) return
        voiceHandler.postDelayed({
            val recognizer = speechRecognizer
            if (voiceListening && recognizer != null) listenOnce(recognizer)
        }, 600L)
    }

    private fun stopVoiceControl() {
        voiceListening = false
        voiceHandler.removeCallbacksAndMessages(null)
        runCatching { speechRecognizer?.cancel() }
        runCatching { speechRecognizer?.destroy() }
        speechRecognizer = null
    }

    /** "Spara klipp" hördes: samma väg som SPARA/incidentlås. */
    private fun onVoiceSaveCommand() {
        when {
            sessionBuffer && recording != null -> saveBufferEvent(incident = false)
            recording != null -> {
                // Manuell REC: lås segmentet, stoppa aldrig inspelningen.
                currentSegmentLocked = true
                currentSegmentState?.locked = true
                segmentStore.lock(previousSegmentUri)
                lastBufferLockEventMs = System.currentTimeMillis()
                currentSegmentState?.let { state ->
                    segmentStore.lockWindow(state.startedWallMs - sessionSegmentMs)
                }
                releaseDeferredLockedExports()
                statusText.text = tr("🎙 Klipp låst 🔒")
                Toast.makeText(this, tr("🎙 Klipp låst 🔒"), Toast.LENGTH_SHORT).show()
            }
            else -> Toast.makeText(this,
                tr("SPARA gäller under buffertinspelning"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showEmergencySettings() {
        val prefs = videoPrefs()
        val check = android.widget.CheckBox(this).apply {
            text = tr("Förbered nödlarm vid kraftig incident")
            isChecked = prefs.getBoolean("emergency_alert", false)
            textSize = 16f
        }
        val phone = EditText(this).apply {
            hint = tr("Nödkontaktens telefonnummer")
            inputType = android.text.InputType.TYPE_CLASS_PHONE
            setSingleLine(true)
            setText(prefs.getString("emergency_phone", ""))
        }
        val note = TextView(this).apply {
            text = tr("Pro-funktion. Vid incident förbereds ett SMS med position och kartlänk till nödkontakten – du skickar det själv med ett tryck från notisen. Ingenting skickas automatiskt eller i tysthet. Av som standard.")
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(12), 0, 0)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(4))
            addView(check)
            addView(phone)
            addView(note)
        }
        AlertDialog.Builder(this)
            .setTitle(tr("Olyckslarm (Pro)"))
            .setView(layout)
            .setNegativeButton(tr("Avbryt"), null)
            .setPositiveButton(tr("Spara")) { _, _ ->
                val number = phone.text.toString().trim()
                if (check.isChecked && !EmergencyLogic.isValidPhoneNumber(number)) {
                    Toast.makeText(this,
                        tr("Ange ett giltigt telefonnummer till nödkontakten"),
                        Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                prefs.edit()
                    .putBoolean("emergency_alert", check.isChecked)
                    .putString("emergency_phone", number)
                    .apply()
                if (check.isChecked && !isPro()) showProScreen()
                else Toast.makeText(this, tr("Inställningar sparade"), Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    /**
     * Incident inträffade: förbered nödlarm om Pro + påslaget +
     * giltig kontakt (v10.43). Larmet skickas aldrig automatiskt –
     * en notis med förifyllt SMS (position + kartlänk) visas och
     * användaren trycker själv. Bevisklipp delas separat från
     * filmlistan när exporten är klar.
     */
    private fun maybePrepareEmergencyAlert() {
        val prefs = videoPrefs()
        val alert = EmergencyLogic.prepareAlert(
            isPro = isPro(),
            enabled = prefs.getBoolean("emergency_alert", false),
            emergencyContactPhone = prefs.getString("emergency_phone", null),
            incidentDetected = true,
            latitude = lastLatitude,
            longitude = lastLongitude,
            timeText = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                .format(java.util.Date()),
        ) ?: return
        val smsIntent = Intent(Intent.ACTION_SENDTO).apply {
            data = android.net.Uri.parse("smsto:${alert.phoneNumber}")
            putExtra("sms_body", alert.message)
        }
        val pending = android.app.PendingIntent.getActivity(this, 4301, smsIntent, android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        val manager = getSystemService(android.app.NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            android.app.NotificationChannel(
                "speedcam_emergency",
                tr("Olyckslarm"),
                android.app.NotificationManager.IMPORTANCE_HIGH,
            )
        )
        val notification = androidx.core.app.NotificationCompat.Builder(this, "speedcam_emergency")
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(tr("🆘 Kraftig incident upptäckt"))
            .setContentText(tr("Tryck för att skicka nödlarm till din nödkontakt"))
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(alert.message))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
            .addAction(0, tr("Skicka SMS"), pending)
            .build()
        runCatching { manager.notify(4301, notification) }
        statusText.text = tr("🆘 Nödlarm förberett – se notisen")
    }

    /** Resedagbok: senaste telemetri-CSV:er som körningar + GPX-export. */
    private fun showTripLog() {
        Thread {
            val trips = loadRecentTrips()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (trips.isEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle(tr("Resedagbok och GPX"))
                        .setMessage(tr("Inga körningar med GPS-telemetri ännu. Lås ett buffertklipp eller stoppa en inspelning så sparas telemetrin."))
                        .setNegativeButton(tr("Stäng"), null)
                        .show()
                    return@runOnUiThread
                }
                val labels = trips.map { trip ->
                    val summary = TripLogic.summarizeTelemetry(trip.second)
                    val date = summary.startTimeMs?.let {
                        java.text.SimpleDateFormat("d MMM HH:mm", Locale.getDefault())
                            .format(java.util.Date(it))
                    } ?: trip.first
                    val km = summary.distanceMeters / 1000.0
                    val minutes = summary.durationMs / 60_000L
                    val max = summary.maxSpeedKmh?.let { " · max ${it.toInt()} km/h" } ?: ""
                    "$date · ${String.format(Locale.US, "%.1f", km)} km · $minutes min$max"
                }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle(tr("Resedagbok och GPX"))
                    .setItems(labels) { _, index ->
                        val trip = trips[index]
                        exportGpx(trip.first, trip.second)
                    }
                    .setNegativeButton(tr("Stäng"), null)
                    .show()
            }
        }.start()
    }

    /** Läser senaste telemetri-CSV:er ur Download/SpeedCamGPS. */
    private fun loadRecentTrips(): List<Pair<String, List<TelemetryPoint>>> {
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val rows = mutableListOf<Triple<String, android.net.Uri, Long>>()
        runCatching {
            contentResolver.query(
                collection,
                arrayOf(
                    MediaStore.Downloads._ID,
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.DATE_ADDED,
                ),
                "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?",
                arrayOf("SpeedCam_GPS_%.csv"),
                "${MediaStore.Downloads.DATE_ADDED} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext() && rows.size < 20) {
                    val id = cursor.getLong(0)
                    rows += Triple(
                        cursor.getString(1) ?: "SpeedCam_GPS.csv",
                        android.content.ContentUris.withAppendedId(collection, id),
                        cursor.getLong(2),
                    )
                }
            }
        }
        return rows.mapNotNull { (name, uri, _) ->
            val text = runCatching {
                contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull() ?: return@mapNotNull null
            val points = EvidenceLogic.parseCsv(text)
            if (points.size < 2) null else name to points
        }
    }

    /** Exporterar en körning som GPX till Download/SpeedCamGPS och delar den. */
    private fun exportGpx(sourceName: String, points: List<TelemetryPoint>) {
        val gpx = GpxLogic.buildFromTelemetry("SpeedCam GPS", points)
        val stamp = points.firstOrNull()?.utcMs ?: System.currentTimeMillis()
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "SpeedCam_rutt_$stamp.gpx")
            put(MediaStore.Downloads.MIME_TYPE, "application/gpx+xml")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/SpeedCamGPS")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = runCatching {
            contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        }.getOrNull()
        if (uri == null) {
            Toast.makeText(this, tr("GPX-exporten misslyckades"), Toast.LENGTH_LONG).show()
            return
        }
        val written = runCatching {
            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(gpx) }
            contentResolver.update(uri,
                ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            true
        }.getOrDefault(false)
        if (!written) {
            runCatching { contentResolver.delete(uri, null, null) }
            Toast.makeText(this, tr("GPX-exporten misslyckades"), Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this,
            tr("GPX sparad i Download/SpeedCamGPS"), Toast.LENGTH_LONG).show()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(send, tr("Dela GPX-rutt"))) }
    }

    /** Stores destination configuration only. RTMP encoding and transport are NOT implemented yet. */
    private fun showLiveSettings() {
        val prefs = getSharedPreferences("live_settings", MODE_PRIVATE)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(36, 12, 36, 8) }
        val platform = android.widget.Spinner(this)
        val platforms = arrayOf("Facebook", "TikTok", "Instagram", "Annan RTMPS")
        platform.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, platforms)
        platform.setSelection(platforms.indexOf(prefs.getString("platform", "Facebook")).coerceAtLeast(0))
        val url = EditText(this).apply { hint = tr("RTMPS-serveradress"); setSingleLine(true); setText(prefs.getString("url", "")) }
        val key = EditText(this).apply {
            hint = tr("Streamnyckel (anges vid sändning)")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        layout.addView(TextView(this).apply { text = tr("Plattform (kräver egen åtkomst till live-streamnyckel)") })
        layout.addView(platform)
        layout.addView(url)
        layout.addView(key)
        layout.addView(TextView(this).apply { text = tnote("note_live") })
        AlertDialog.Builder(this).setTitle(tr("Livestreaming – förberedelser"))
            .setView(layout)
            .setNegativeButton(tr("Avbryt"), null)
            .setPositiveButton(tr("Spara inställningar")) { _, _ ->
                prefs.edit().putString("platform", platforms[platform.selectedItemPosition])
                    .putString("url", url.text.toString().trim()).apply()
                key.text.clear()
                Toast.makeText(this, tr("Inställningar sparade. Livesändning kommer i senare version."), Toast.LENGTH_LONG).show()
            }.show()
    }

    private fun stopRecording(manualStop: Boolean = false) {
        // Användarstopp avslutar hela sessionen, även mellan segment.
        // Manuellt stopp = behåll buffertfönstret; autostopp gör det inte.
        sessionStoppedManually = manualStop
        currentSegmentState?.let { state ->
            state.exportOnFinalize = true
            if (manualStop && state.bufferOwned) state.locked = true
        }
        sessionActive = false
        bufferSaveActive = false
        restartAfterFinalize = false
        stopVoiceControl()
        syncGoProRecording(start = false)
        cancelSegmentTimer()
        cancelParkingStopTimer()
        cancelIncidentCountdown()
        sensorManager.unregisterListener(this)
        recording?.stop()
        frontRecording?.stop()
                stopExtraRecordings()
    }

    private fun toggleBlackScreen() {
        if (recording == null) {
            Toast.makeText(this, tr("Starta inspelningen först"), Toast.LENGTH_SHORT).show()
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

    /**
     * Sparar bufferten vid händelse: låser upp till 2 min före, spelar in
     * 10 s till och låser även det, sedan fortsätter bufferten med nya
     * segment. Anropas av incidentdetektorn och SPARA-knappen.
     */
    private fun saveBufferEvent(incident: Boolean) {
        if (!sessionBuffer || recording == null) {
            if (!incident) Toast.makeText(this,
                tr("SPARA gäller under buffertinspelning"), Toast.LENGTH_SHORT).show()
            return
        }
        if (bufferSaveActive) return
        bufferSaveActive = true
        // Sent avslutade front-/extralinsfiler från fönstret ska också
        // låsas och HUD-exporteras när de avslutas (v10.34).
        lastBufferLockEventMs = System.currentTimeMillis()
        val lockedCount = segmentStore.lockBufferWindow(bufferMs = bufferMs())
        // De låsta föregående segmenten får sin HUD-export nu (v10.32);
        // det pågående +10 s-segmentet exporteras när det avslutas låst.
        releaseDeferredLockedExports()
        currentSegmentLocked = true
        currentSegmentState?.let { state ->
            state.locked = true
            if (incident) state.trigger = TriggerLogic.upgradedForIncident(state.trigger)
        }
        statusText.text = tr("🔒 SPARAR BUFFERT +10s")
        Toast.makeText(this,
            trf("Buffert sparad 🔒 (%d segment) – spelar in 10 sekunder till", lockedCount),
            Toast.LENGTH_LONG).show()
        RecordingService.start(this, tr("🔒 Buffert sparad – +10 s"))
        incidentStopAt = SystemClock.elapsedRealtime() + BufferLogic.POST_EVENT_MS
        val tick = object : Runnable {
            override fun run() {
                if (recording == null) { bufferSaveActive = false; cancelIncidentCountdown(); return }
                val remaining = ((incidentStopAt - SystemClock.elapsedRealtime() + 999L) / 1000L).toInt()
                if (remaining <= 0) {
                    incidentCountdown = null
                    incidentStopAt = 0L
                    bufferSaveActive = false
                    // Stäng det låsta efter-segmentet och fortsätt buffra.
                    restartAfterFinalize = true
                    recording?.stop()
                    frontRecording?.stop()
                    stopExtraRecordings()
                    statusText.text = trf("● BUFFERT %d MIN · SPARAT 🔒", bufferMinutes())
                } else {
                    statusText.text = trf("🔒 SPARAR +10s · %ds", remaining)
                    incidentHandler.postDelayed(this, 1000L)
                }
            }
        }
        incidentCountdown = tick
        incidentHandler.post(tick)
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
        // Alla linser + klara HUD-kopior från föregående/aktuellt segment,
        // inte bara huvudlinsens original (v10.34).
        lastBufferLockEventMs = System.currentTimeMillis()
        currentSegmentState?.let { state ->
            segmentStore.lockWindow(state.startedWallMs - sessionSegmentMs)
        }
        releaseDeferredLockedExports()
        incidentStopAt = SystemClock.elapsedRealtime() + 10_000L
        Toast.makeText(this, tr("Kraftigt ryck – segment låst 🔒 Videon avslutas om 10 sekunder"), Toast.LENGTH_LONG).show()
        RecordingService.start(this, tr("🔒 Incident – segment låst, stoppar om 10 s"))
        val tick = object : Runnable {
            override fun run() {
                if (recording == null) { cancelIncidentCountdown(); return }
                val remaining = ((incidentStopAt - SystemClock.elapsedRealtime() + 999L) / 1000L).toInt()
                if (remaining <= 0) {
                    incidentCountdown = null
                    incidentStopAt = 0L
                    stopRecording()
                } else {
                    statusText.text = trf("● REC 🔒 STOPP OM %ds", remaining)
                    incidentHandler.postDelayed(this, 1000L)
                }
            }
        }
        incidentCountdown = tick
        incidentHandler.post(tick)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val now = SystemClock.elapsedRealtime()
        val magnitude = kotlin.math.sqrt(event.values[0] * event.values[0] + event.values[1] * event.values[1] + event.values[2] * event.values[2])
        lastAccelMagnitude = magnitude
        lastAccelAtMs = now
        if (recording == null && !parkingGuardActive) return
        // Samma tröskel i inspelning och parkeringsvakt: ordentligt ryck krävs.
        if (!incidentDetector.onMagnitude(magnitude, now)) return
        if (recording != null) {
            val kind = when {
                sessionParkingEvent -> BufferLogic.SessionKind.PARKING
                sessionBuffer -> BufferLogic.SessionKind.BUFFER
                sessionAutoStarted -> BufferLogic.SessionKind.AUTOSTART
                else -> BufferLogic.SessionKind.MANUAL
            }
            when (BufferLogic.incidentAction(kind)) {
                BufferLogic.IncidentAction.EXTEND_PARKING -> {
                    scheduleParkingStop()
                    statusText.text = tr("🅿 Nytt ryck – förlänger inspelningen")
                }
                BufferLogic.IncidentAction.SAVE_BUFFER_PLUS_10S -> saveBufferEvent(incident = true)
                BufferLogic.IncidentAction.LOCK_AND_STOP_AFTER_10S -> startIncidentCountdown()
                BufferLogic.IncidentAction.LOCK_ONLY -> {
                    // Manuell REC: lås segmentet men stoppa ALDRIG inspelningen.
                    currentSegmentLocked = true
                    currentSegmentState?.let { state ->
                        state.locked = true
                        state.trigger = TriggerLogic.upgradedForIncident(state.trigger)
                    }
                    segmentStore.lock(previousSegmentUri)
                    lastBufferLockEventMs = System.currentTimeMillis()
                    currentSegmentState?.let { state ->
                        segmentStore.lockWindow(state.startedWallMs - sessionSegmentMs)
                    }
                    releaseDeferredLockedExports()
                    statusText.text = tr("● REC 🔒 Incident låst – inspelningen fortsätter")
                    Toast.makeText(this,
                        tr("Kraftigt ryck – segment låst 🔒 Inspelningen fortsätter tills du stoppar den"),
                        Toast.LENGTH_LONG).show()
                }
            }
            // Olyckslarm (v10.43): förbered SMS-notis vid incident.
            maybePrepareEmergencyAlert()
        } else if (parkingGuardActive) {
            startParkingEventRecording()
        }
    }

    /** Parkeringsevent: starta inspelning, lås segmentet, stoppa efter 30 s utan nytt ryck. */
    private fun startParkingEventRecording() {
        val time = java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date())
        lastParkingEventText = trf("Ryck registrerat kl. %s – segment låst 🔒", time)
        Toast.makeText(this, tr("🅿 Kraftigt ryck – spelar in och låser segmentet"), Toast.LENGTH_LONG).show()
        maybePrepareEmergencyAlert()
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

    /** Sparar segmentets telemetri en enda gång, med segmentets sluttid. */
    private fun saveTelemetryOnce(state: SegmentState, segmentEndMs: Long) {
        if (state.telemetrySaved) return
        state.telemetrySaved = true
        saveTelemetry(state.locationSamples, segmentEndMs)
    }

    private fun saveTelemetry(samples: List<String>, segmentEndMs: Long) {
        // GPS sidecar CSV. Filnamnets tid är segmentets sluttid så
        // bevisklipp matchar rätt CSV (v10.36).
        try {
            val values = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, "SpeedCam_GPS_$segmentEndMs.csv"); put(MediaStore.Downloads.MIME_TYPE, "text/csv"); put(MediaStore.Downloads.RELATIVE_PATH, "Download/SpeedCamGPS") }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(samples.joinToString("\n")) }
        } catch (e: Exception) { statusText.text = tr("Video sparad; GPS-logg kunde inte sparas") }
    }
    override fun onDestroy() {
        // Bakgrundsinspelning (v10.43): förstörs aktiviteten medan
        // session/vakt pågår (inte användarens avslut) ska inspelning,
        // segmenttimer, sensorer och GPS fortsätta – tjänsten håller
        // processen vid liv. Bara UI-tickers städas.
        if ((sessionActive || recording != null || parkingGuardActive) && !isFinishing) {
            gpsStatusHandler.removeCallbacks(gpsStatusTicker)
            focusHandler.removeCallbacks(focusTicker)
            focusHandler.removeCallbacks(hideFocusRing)
            super.onDestroy()
            return
        }
        sessionRunning = false
        gpsStatusHandler.removeCallbacks(gpsStatusTicker)
        focusHandler.removeCallbacks(focusTicker)
        focusHandler.removeCallbacks(hideFocusRing)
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
                stopExtraRecordings()
        locationClient.removeLocationUpdates(callback)
        if (::miniMap.isInitialized) miniMap.shutdown()
        thumbnailExecutor.shutdownNow()
        billingManager.close()
        // Låt tjänsten leva tills pågående exporter är klara; exportens
        // callback stänger den sedan via refreshGuardService.
        if (pendingExports == 0) RecordingService.stop(this)
        super.onDestroy()
    }
}

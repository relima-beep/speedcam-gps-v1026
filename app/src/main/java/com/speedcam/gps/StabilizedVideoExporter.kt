package com.speedcam.gps

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.util.Size
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.Executors

/** Sequential export. This class never deletes the source; the caller decides after a verified export. */
@UnstableApi
class StabilizedVideoExporter(private val context: Context) {
    private data class Job(val uri: Uri, val strength: RecordingStabilizer.Strength,
                           val samples: List<SpeedCamHudSample>, val roadMap: android.graphics.Bitmap?,
                           val useHevc: Boolean, val includeHud: Boolean,
                           val triggerLabel: String, val startedWallMs: Long,
                           val outputTag: String,
                           val pipUri: Uri?,
                           val pipRetried: Boolean = false,
                           /** Orsak till PiP-fallback, visas för användaren (v10.45). */
                           val pipFailureReason: String? = null,
                           val result: (Uri?, String, Boolean) -> Unit)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val queue = ArrayDeque<Job>()
    private var running = false
    private var transformer: Transformer? = null

    fun enqueue(
        uri: Uri,
        strength: RecordingStabilizer.Strength,
        samples: List<SpeedCamHudSample> = emptyList(),
        roadMap: android.graphics.Bitmap? = null,
        useHevc: Boolean = false,
        includeHud: Boolean = false,
        triggerLabel: String = RecordingTrigger.MANUAL.label,
        startedWallMs: Long = 0L,
        outputTag: String = RecordingTrigger.MANUAL.fileTag,
        pipUri: Uri? = null,
        result: (Uri?, String, Boolean) -> Unit,
    ) {
        if ((strength == RecordingStabilizer.Strength.OFF && !includeHud) || uri == Uri.EMPTY) {
            // Säg alltid ifrån så anroparen kan räkna ned pågående exporter.
            main.post { result(null, "Ingen omkodning behövs", false) }
            return
        }
        main.post {
            queue.add(Job(uri, strength, samples, roadMap, useHevc, includeHud, triggerLabel, startedWallMs, outputTag, pipUri, result = result))
            next()
        }
    }

    private fun next() {
        if (running || queue.isEmpty()) return
        running = true
        val job = queue.removeFirst()
        worker.execute {
            try {
                val effect = if (job.strength == RecordingStabilizer.Strength.OFF) null
                    else RecordingStabilizer.analyze(context, job.uri, job.strength)
                val stabilizationApplied = effect != null
                val videoEffects = mutableListOf<androidx.media3.common.Effect>()
                effect?.let(videoEffects::add)
                val hudEffect = if (job.includeHud) OverlayEffect(listOf(RecordedHudOverlay(job.samples, job.roadMap, job.triggerLabel, job.startedWallMs, LanguageStore.effective(context)))) else null
                // Utan PiP ligger HUD på själva filmen som förut. Med
                // PiP flyttas HUD till kompositionsnivå (v10.45): den
                // bränns då in EFTER kompositionen, ovanpå både bak
                // och front-ruta, i stället för som effekt på
                // primärsekvensen i en fler-sekvenskomposition.
                if (job.pipUri == null) hudEffect?.let(videoEffects::add)
                val temp = File.createTempFile("speedcam_stab_", ".mp4", context.cacheDir)
                temp.delete()
                main.post {
                    try {
                        val edited = EditedMediaItem.Builder(MediaItem.fromUri(job.uri))
                            .setEffects(Effects(emptyList(), videoEffects)).build()
                        // Bild-i-bild (v10.43, fixad v10.44): frontfilmen
                        // som liten overlay uppe till höger på bakfilmens
                        // HUD-export. Bakfilmen är sekvens 0 – komposi-
                        // tionens primära sekvens med ljud+video som styr
                        // utdatastorlek/längd – och fronten sekvens 1
                        // med ljudet borttaget (setRemoveAudio). I v10.43
                        // låg fronten först och baken sist; på telefonen
                        // blev EDITED-filmen då bara frontkameran.
                        // Media3 1.6.1 (verifierat mot versionens
                        // källkod): sekvenser byggs med
                        // EditedMediaItemSequence.Builder(List).build();
                        // withAudioAndVideoFrom/withVideoFrom kom först
                        // i Media3 1.9.0 och finns inte här.
                        // Originalen behålls separat som förut.
                        val composition = job.pipUri
                            ?.takeIf { it != job.uri }
                            ?.let { pip ->
                                val frontItem = EditedMediaItem.Builder(MediaItem.fromUri(pip))
                                    .setRemoveAudio(true).build()
                                Composition.Builder(
                                    EditedMediaItemSequence.Builder(listOf(edited)).build(),
                                    EditedMediaItemSequence.Builder(listOf(frontItem)).build(),
                                ).setVideoCompositorSettings(pipCompositorSettings())
                                    .setEffects(Effects(emptyList(), listOfNotNull(hudEffect)))
                                    // Utan tvingat ljudspår avbryter Media3
                                    // kompositionsexporten om ljudet inte
                                    // börjar exakt vid timestamp 0
                                    // (Composition.Builder-dokumentationen
                                    // i 1.6.1) – korta klipp träffas lätt.
                                    .experimentalSetForceAudioTrack(true)
                                    .build()
                            }
                        val bitrate = if (job.useHevc) 3_500_000 else 5_500_000
                        val encoder = DefaultEncoderFactory.Builder(context)
                            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                            .build()
                        transformer = Transformer.Builder(context)
                            .setVideoMimeType(if (job.useHevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
                            .setEncoderFactory(encoder)
                            .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                worker.execute {
                                    val saved = runCatching { publish(temp, job.outputTag) }.getOrNull()
                                    temp.delete()
                                    val doneMessage = when {
                                        saved == null -> LanguageStore.tr(context, "Exportfel; originalet finns kvar")
                                        job.includeHud && job.strength != RecordingStabilizer.Strength.OFF && stabilizationApplied ->
                                            LanguageStore.tr(context, "Video klar: HUD inbränd och stabilisering exporterad")
                                        job.includeHud && job.strength != RecordingStabilizer.Strength.OFF ->
                                            LanguageStore.tr(context, "Video klar: HUD inbränd; stabilisering kunde inte appliceras")
                                        job.includeHud -> LanguageStore.tr(context, "Video klar: GPS, hastighet och G-kraft är inbrända")
                                        stabilizationApplied -> LanguageStore.tr(context, "Stabiliserad video sparad")
                                        else -> LanguageStore.tr(context, "Video exporterad; stabilisering kunde inte appliceras")
                                    }
                                    val pipNote = when {
                                        saved == null -> ""
                                        job.pipFailureReason != null ->
                                            " · " + LanguageStore.trf(context, "Bild-i-bild misslyckades: %s", job.pipFailureReason)
                                        job.pipUri != null ->
                                            " · " + LanguageStore.tr(context, "Bild-i-bild ingår")
                                        else -> ""
                                    }
                                    main.post { finish(job, saved, doneMessage + pipNote) }
                                }
                            }
                            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                temp.delete()
                                // PiP-fel får aldrig ge en film med bara
                                // fronten eller ingen HUD-kopia: kör om
                                // samma jobb en gång utan PiP (v10.44).
                                val reason = PipLogic.failureReason(
                                    exportException.errorCode,
                                    exportException.message,
                                    exportException.cause?.javaClass?.name,
                                )
                                Log.e("SpeedCamPip", "PiP-export misslyckades: $reason", exportException)
                                if (!retryWithoutPip(job, reason)) {
                                    val base = LanguageStore.tr(context, "Videoexporten misslyckades; originalet finns kvar")
                                    val note = if (job.pipFailureReason != null) " · " + LanguageStore.trf(context, "Bild-i-bild misslyckades: %s", job.pipFailureReason) else ""
                                    finish(job, null, base + note)
                                }
                            }
                        }).build()
                        if (composition != null) transformer!!.start(composition, temp.absolutePath) else transformer!!.start(edited, temp.absolutePath)
                    } catch (e: Exception) {
                        temp.delete()
                        val reason = PipLogic.failureReason(null, e.message, e.javaClass.name)
                        Log.e("SpeedCamPip", "PiP-export kunde inte starta: $reason", e)
                        if (!retryWithoutPip(job, reason)) {
                            val base = LanguageStore.tr(context, "Export kunde inte starta; originalet finns kvar")
                            val note = if (job.pipFailureReason != null) " · " + LanguageStore.trf(context, "Bild-i-bild misslyckades: %s", job.pipFailureReason) else ""
                            finish(job, null, base + note)
                        }
                    }
                }
            } catch (e: Exception) {
                main.post { finish(job, null, LanguageStore.tr(context, "Videoanalys misslyckades; originalet finns kvar")) }
            }
        }
    }
    /**
     * Kör om ett misslyckat PiP-jobb en gång utan PiP, först i kön.
     * Returnerar false om jobbet redan saknar PiP eller redan körts
     * om – då rapporteras felet som förut. Resultatscallbacken
     * anropas först när omförsöket är klart.
     */
    private fun retryWithoutPip(job: Job, reason: String): Boolean {
        if (job.pipUri == null || job.pipRetried) return false
        queue.addFirst(job.copy(pipUri = null, pipRetried = true, pipFailureReason = reason))
        transformer = null
        running = false
        next()
        return true
    }

    /**
     * PiP-layout (v10.44): sekvens [PipLogic.BACK_SEQUENCE_INDEX] = bak
     * (primär, full bild, skala 1), sekvens
     * [PipLogic.FRONT_SEQUENCE_INDEX] = front (overlay ~30 % bredd
     * uppe till höger med marginal, aspekt bevarad). Utdatastorleken
     * är bakfilmens (inputSizes[0] – baken är första sekvensen).
     * Skala/ankare räknas av [PipLogic.compositorGeometry] ur de
     * verkliga inmatningsmåtten som getOutputSize får; anropas
     * getOverlaySettings före det används en fast 30 %-fallback.
     */
    private fun pipCompositorSettings(): VideoCompositorSettings =
        object : VideoCompositorSettings {
            private var backSize: Size? = null
            private var frontSize: Size? = null

            // Media3 1.6.1: Size är androidx.media3.common.util.Size,
            // inte android.util.Size (Actions #166).
            override fun getOutputSize(inputSizes: MutableList<Size>): Size {
                backSize = inputSizes.getOrNull(PipLogic.BACK_SEQUENCE_INDEX)
                frontSize = inputSizes.getOrNull(PipLogic.FRONT_SEQUENCE_INDEX)
                return backSize ?: inputSizes.first()
            }

            override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings =
                if (inputId == PipLogic.FRONT_SEQUENCE_INDEX) {
                    val geometry = backSize?.let { back ->
                        PipLogic.compositorGeometry(
                            back.width, back.height,
                            frontSize?.width ?: 0, frontSize?.height ?: 0,
                        )
                    }
                    if (geometry != null) {
                        StaticOverlaySettings.Builder()
                            .setScale(geometry.frontScaleX, geometry.frontScaleY)
                            .setOverlayFrameAnchor(0f, 0f)
                            .setBackgroundFrameAnchor(geometry.frontAnchorX, geometry.frontAnchorY)
                            .build()
                    } else {
                        StaticOverlaySettings.Builder()
                            .setScale(0.30f, 0.30f)
                            .setOverlayFrameAnchor(1f, 1f)
                            .setBackgroundFrameAnchor(0.94f, 0.94f)
                            .build()
                    }
                } else {
                    // Bakfilmen: full bild, uttryckligen skala 1 och
                    // centrerade ankare – aldrig nedskalad eller flyttad.
                    StaticOverlaySettings.Builder()
                        .setScale(1f, 1f)
                        .setOverlayFrameAnchor(0f, 0f)
                        .setBackgroundFrameAnchor(0f, 0f)
                        .build()
                }
        }

    private fun finish(job: Job, uri: Uri?, message: String) {
        transformer = null; running = false
        // pipIncluded sant bara när kompositionen verkligen kördes
        // klart med fronten – aldrig vid fallback utan PiP.
        val pipIncluded = uri != null && job.pipUri != null && !job.pipRetried
        try { job.result(uri, message, pipIncluded) } finally { next() }
    }
    private fun publish(file: File, outputTag: String): Uri {
        check(file.length() > 0)
        val resolver = context.contentResolver
        val safeTag = outputTag.filter { it.isLetterOrDigit() || it == '_' }.ifEmpty { "MANUELL" }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "SpeedCam_EDITED_${safeTag}_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SpeedCamGPS")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { output -> file.inputStream().use { it.copyTo(output) } }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) == 1)
            return uri
        } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
    }
}

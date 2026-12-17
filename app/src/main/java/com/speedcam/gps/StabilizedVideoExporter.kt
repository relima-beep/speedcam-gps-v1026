package com.speedcam.gps

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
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
                           val result: (Uri?, String) -> Unit)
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
        result: (Uri?, String) -> Unit,
    ) {
        if ((strength == RecordingStabilizer.Strength.OFF && !includeHud) || uri == Uri.EMPTY) {
            // Säg alltid ifrån så anroparen kan räkna ned pågående exporter.
            main.post { result(null, "Ingen omkodning behövs") }
            return
        }
        main.post {
            queue.add(Job(uri, strength, samples, roadMap, useHevc, includeHud, triggerLabel, startedWallMs, outputTag, pipUri, result))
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
                if (job.includeHud) videoEffects.add(OverlayEffect(listOf(RecordedHudOverlay(job.samples, job.roadMap, job.triggerLabel, job.startedWallMs, LanguageStore.effective(context)))))
                val temp = File.createTempFile("speedcam_stab_", ".mp4", context.cacheDir)
                temp.delete()
                main.post {
                    try {
                        val edited = EditedMediaItem.Builder(MediaItem.fromUri(job.uri))
                            .setEffects(Effects(emptyList(), videoEffects)).build()
                        // Bild-i-bild (v10.43): frontfilmen som overlay
                        // uppe till höger på bakfilmens HUD-export.
                        // Frontsekvensen är ljudlös (ljudet kommer från
                        // bakfilmen) och originalen behålls separat.
                        val composition = job.pipUri?.let { pip ->
                            val frontItem = EditedMediaItem.Builder(MediaItem.fromUri(pip))
                                .setRemoveAudio(true).build()
                            Composition.Builder(
                                EditedMediaItemSequence(listOf(frontItem)),
                                EditedMediaItemSequence(listOf(edited)),
                            ).setVideoCompositorSettings(pipCompositorSettings()).build()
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
                                    main.post { finish(job, saved, doneMessage) }
                                }
                            }
                            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                temp.delete(); finish(job, null, LanguageStore.tr(context, "Videoexporten misslyckades; originalet finns kvar"))
                            }
                        }).build()
                        if (composition != null) transformer!!.start(composition, temp.absolutePath) else transformer!!.start(edited, temp.absolutePath)
                    } catch (e: Exception) {
                        temp.delete(); finish(job, null, LanguageStore.tr(context, "Export kunde inte starta; originalet finns kvar"))
                    }
                }
            } catch (e: Exception) {
                main.post { finish(job, null, LanguageStore.tr(context, "Videoanalys misslyckades; originalet finns kvar")) }
            }
        }
    }
    /**
     * PiP-layout: sekvens 0 = front (overlay, ~30 % bredd, uppe till
     * höger med marginal), sekvens 1 = bak (bakgrund, full bild).
     * Utdatastorleken är bakfilmens. Ankare i NDC (-1..1).
     */
    private fun pipCompositorSettings(): VideoCompositorSettings =
        object : VideoCompositorSettings {
            // Media3 1.6.1: Size är androidx.media3.common.util.Size,
            // inte android.util.Size (Actions #166).
            override fun getOutputSize(inputSizes: MutableList<Size>): Size =
                inputSizes.getOrElse(1) { inputSizes.first() }

            override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings =
                if (inputId == 0) {
                    StaticOverlaySettings.Builder()
                        .setScale(0.30f, 0.30f)
                        .setOverlayFrameAnchor(1f, 1f)
                        .setBackgroundFrameAnchor(0.94f, 0.94f)
                        .build()
                } else {
                    StaticOverlaySettings.Builder().build()
                }
        }

    private fun finish(job: Job, uri: Uri?, message: String) {
        transformer = null; running = false
        try { job.result(uri, message) } finally { next() }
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

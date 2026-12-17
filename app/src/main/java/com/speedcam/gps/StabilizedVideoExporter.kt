package com.speedcam.gps

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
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

/**
 * Sequential export. This class never deletes the source; the caller
 * decides after a verified export.
 *
 * PiP-strategier (v10.47): FULL → SIMPLE → TWO_PASS → NO_PIP, se
 * [PipLogic.PipStrategy]. Alla PiP-försök tvingar H.264. Resultatet
 * bär en [PipLogic.ExportStatus] (utfall, exakt orsak med felkod,
 * strategi, inmatningarnas mått/rotation) som anroparen sparar
 * beständigt och visar i filmlistan + popup vid fel – fallbacken
 * utan PiP är aldrig tyst.
 */
@UnstableApi
class StabilizedVideoExporter(private val context: Context) {
    private data class Job(val uri: Uri, val strength: RecordingStabilizer.Strength,
                           val samples: List<SpeedCamHudSample>, val roadMap: android.graphics.Bitmap?,
                           val useHevc: Boolean, val includeHud: Boolean,
                           val triggerLabel: String, val startedWallMs: Long,
                           val outputTag: String,
                           val pipUri: Uri?,
                           val strategy: PipLogic.PipStrategy =
                               if (pipUri != null) PipLogic.PipStrategy.FULL
                               else PipLogic.PipStrategy.NO_PIP,
                           /** 1 = HUD-andrapass på kombinerad PiP-film (TWO_PASS). */
                           val phase: Int = 0,
                           val combinedTemp: File? = null,
                           /** Första PiP-felet, bevaras genom strategikedjan. */
                           val firstReason: String? = null,
                           val firstErrorCode: Int? = null,
                           val lastPipStrategy: PipLogic.PipStrategy? = null,
                           var backInfo: PipLogic.InputInfo? = null,
                           var frontInfo: PipLogic.InputInfo? = null,
                           var compositorSizes: String? = null,
                           /** Cache-kopior av PiP-inmatningarna (v10.48). */
                           var inputCopies: List<File> = emptyList(),
                           val result: (Uri?, String, Boolean, PipLogic.ExportStatus?) -> Unit)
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
        result: (Uri?, String, Boolean, PipLogic.ExportStatus?) -> Unit,
    ) {
        if ((strength == RecordingStabilizer.Strength.OFF && !includeHud) || uri == Uri.EMPTY) {
            // Säg alltid ifrån så anroparen kan räkna ned pågående exporter.
            main.post { result(null, "Ingen omkodning behövs", false, null) }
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
        val plan = PipLogic.strategyPlan(job.strategy, job.includeHud)
        worker.execute {
            val temp = File.createTempFile("speedcam_stab_", ".mp4", context.cacheDir)
            temp.delete()
            try {
                // Inmatningarnas verkliga mått/rotation för statusen
                // (v10.47) – hämtas en gång, följer med genom kedjan.
                if (job.backInfo == null && job.phase == 0) {
                    job.backInfo = probe(job.uri)
                    job.frontInfo = job.pipUri?.let { probe(it) }
                    Log.i("SpeedCamPip", "PiP-export ${job.strategy}: " +
                        "bak ${job.backInfo?.describe()} front ${job.frontInfo?.describe()}")
                }
                val effect = if (!plan.stabilization ||
                    job.strength == RecordingStabilizer.Strength.OFF || job.phase == 1) null
                    else RecordingStabilizer.analyze(context, job.uri, job.strength)
                val stabilizationApplied = effect != null
                val videoEffects = mutableListOf<androidx.media3.common.Effect>()
                effect?.let(videoEffects::add)
                val hudEffect = if (job.includeHud) OverlayEffect(listOf(RecordedHudOverlay(job.samples, job.roadMap, job.triggerLabel, job.startedWallMs, LanguageStore.effective(context)))) else null
                // HUD-placering: med PiP på kompositionsnivå (bränns
                // efter kompositionen, ovanpå bak + front-ruta), i
                // TWO_PASS först i andrapasset, annars på själva filmen.
                val hudOnItem = job.phase == 1 || !plan.usePip
                if (hudOnItem) hudEffect?.let(videoEffects::add)
                // PiP-inmatningarna kopieras till cache-filer (v10.48):
                // kompositionen läser då vanliga fil-URI:er i stället
                // för MediaStore content-URI:er. Enkelfilmsexporten
                // klarar content-URI, men kompositionens två
                // samtidiga AssetLoaders föll med kod 1001
                // (FAILED_RUNTIME_CHECK, "Asset loader error") på
                // Olegs S23+ i alla strategier. Kopiorna raderas
                // när jobbet avslutas (finish/handleFailure).
                var backInputUri = job.uri
                var frontInputUri = job.pipUri
                if (plan.usePip && job.phase == 0 && job.pipUri != null &&
                    job.pipUri != job.uri) {
                    val backCopy = copyToCache(job.uri, "back")
                    val frontCopy = copyToCache(job.pipUri, "front")
                    if (backCopy != null && frontCopy != null) {
                        job.inputCopies = listOf(backCopy, frontCopy)
                        backInputUri = Uri.fromFile(backCopy)
                        frontInputUri = Uri.fromFile(frontCopy)
                        Log.i("SpeedCamPip", "PiP-inmatningar kopierade till cache: " +
                            "bak ${backCopy.length()} B, front ${frontCopy.length()} B")
                    } else {
                        backCopy?.delete(); frontCopy?.delete()
                        Log.w("SpeedCamPip", "Cache-kopia misslyckades, använder original-URI:er")
                    }
                }
                main.post {
                    try {
                        val edited = EditedMediaItem.Builder(MediaItem.fromUri(backInputUri))
                            .setEffects(Effects(emptyList(), videoEffects)).build()
                        // Bild-i-bild: fronten sekvens 0 (primär, ritas
                        // ÖVERST – Media3 1.6.1 DefaultVideoCompositor),
                        // bakfilmen sekvens 1 (bakgrund, full bild,
                        // ljud). Utdatastorleken sätts uttryckligen till
                        // bakens mått i getOutputSize. Media3 1.6.1
                        // (verifierat mot källkoden): sekvenser byggs med
                        // EditedMediaItemSequence.Builder(List).build();
                        // dekodern roterar bildrutorna (VideoFrame-
                        // ProcessingWrapper.applyDecoderRotation), så
                        // kompositören får visningsmått – geometrin i
                        // PipLogic räknar därför på roterade mått.
                        val composition = if (plan.usePip && job.phase == 0) {
                            frontInputUri?.takeIf { job.pipUri != job.uri }?.let { pip ->
                                // Fronten klipps till bakens längd
                                // (v10.48): sekundärsekvensen får aldrig
                                // vara längre än primären (Olegs test:
                                // bak 27 s, front 28 s).
                                val clipEndMs = PipLogic.frontClipEndMs(
                                    job.backInfo?.durationMs ?: 0L,
                                    job.frontInfo?.durationMs ?: 0L)
                                val frontMedia = if (clipEndMs != null) {
                                    MediaItem.Builder().setUri(pip)
                                        .setClippingConfiguration(
                                            MediaItem.ClippingConfiguration.Builder()
                                                .setEndPositionMs(clipEndMs).build())
                                        .build()
                                } else MediaItem.fromUri(pip)
                                val frontItem = EditedMediaItem.Builder(frontMedia)
                                    .setRemoveAudio(true).build()
                                // Primären (fronten) styr tidsstämplarna:
                                // fyll ut med gap till bakens längd om
                                // fronten är kortare, annars trunkeras
                                // utdata. Gap-rutorna görs osynliga via
                                // alpha 0 efter frontens slut.
                                val frontSeqBuilder =
                                    EditedMediaItemSequence.Builder(listOf(frontItem))
                                val gapMs = PipLogic.frontGapAfterMs(
                                    job.backInfo?.durationMs ?: 0L,
                                    clipEndMs ?: (job.frontInfo?.durationMs ?: 0L))
                                if (gapMs > 0L) frontSeqBuilder.addGap(gapMs * 1000L)
                                Composition.Builder(
                                    frontSeqBuilder.build(),
                                    EditedMediaItemSequence.Builder(listOf(edited)).build(),
                                ).setVideoCompositorSettings(pipCompositorSettings(job))
                                    .setEffects(Effects(emptyList(),
                                        if (plan.hudInComposition) listOfNotNull(hudEffect)
                                        else emptyList()))
                                    // INTE experimentalSetForceAudioTrack
                                    // (v10.48): i Media3 1.6.1 appliceras
                                    // den per sekvens (SequenceAssetLoader)
                                    // – frontsekvensen har 1 spår (video,
                                    // ljud borttaget) och får då ett
                                    // påtvingat tyst ljudspår, alltså ett
                                    // andra ljudspår i kompositionen trots
                                    // att baken redan har ljud. Det är en
                                    // misstänkt källa till kod 1001
                                    // (FAILED_RUNTIME_CHECK) i alla
                                    // strategier på Olegs telefon.
                                    .apply {
                                        // SIMPLE/TWO_PASS: HDR tonmappas till
                                        // SDR via OpenGL (1.6.1-API, verifierat
                                        // i Composition.java) i stället för
                                        // standardvalet KEEP_HDR.
                                        if (plan.toneMapHdrToSdr) setHdrMode(
                                            Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                                    }
                                    .build()
                            }
                        } else null
                        // PiP tvingar H.264 (v10.47): H.265 är standard-
                        // valet i appen och komposition + H.265-kodare
                        // är en misstänkt felkälla på S23+.
                        val useHevc = job.useHevc && !plan.forceH264 && job.pipUri == null
                        val bitrate = if (useHevc) 3_500_000 else 5_500_000
                        val encoder = DefaultEncoderFactory.Builder(context)
                            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                            .build()
                        transformer = Transformer.Builder(context)
                            .setVideoMimeType(if (useHevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
                            .setEncoderFactory(encoder)
                            .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                if (plan.hudSecondPass && job.phase == 0 && job.includeHud) {
                                    // TWO_PASS: kombinerad film klar, bränn
                                    // HUD i andra passet innan publicering.
                                    queue.addFirst(job.copy(
                                        uri = Uri.fromFile(temp), phase = 1,
                                        combinedTemp = temp))
                                    transformer = null
                                    running = false
                                    next()
                                    return
                                }
                                worker.execute {
                                    val saved = runCatching { publish(temp, job.outputTag) }.getOrNull()
                                    temp.delete()
                                    job.combinedTemp?.delete()
                                    val doneMessage = when {
                                        saved == null -> LanguageStore.tr(context, "Exportfel; originalet finns kvar")
                                        job.includeHud && job.strength != RecordingStabilizer.Strength.OFF && stabilizationApplied ->
                                            LanguageStore.tr(context, "Video klar: HUD inbränd och stabilisering exporterad")
                                        job.includeHud && job.strength != RecordingStabilizer.Strength.OFF && job.phase == 0 ->
                                            LanguageStore.tr(context, "Video klar: HUD inbränd; stabilisering kunde inte appliceras")
                                        job.includeHud -> LanguageStore.tr(context, "Video klar: GPS, hastighet och G-kraft är inbrända")
                                        stabilizationApplied -> LanguageStore.tr(context, "Stabiliserad video sparad")
                                        else -> LanguageStore.tr(context, "Video exporterad; stabilisering kunde inte appliceras")
                                    }
                                    val pipIncluded = saved != null && job.pipUri != null &&
                                        job.pipUri != job.uri &&
                                        job.strategy != PipLogic.PipStrategy.NO_PIP
                                    val pipNote = when {
                                        saved == null -> ""
                                        pipIncluded ->
                                            " · " + LanguageStore.tr(context, "Bild-i-bild ingår")
                                        job.pipUri != null && job.firstReason != null ->
                                            " · " + LanguageStore.trf(context, "Bild-i-bild misslyckades: %s", job.firstReason)
                                        else -> ""
                                    }
                                    val status = statusFor(job, saved != null, pipIncluded)
                                    main.post { finish(job, saved, doneMessage + pipNote, pipIncluded, status) }
                                }
                            }
                            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                // Hela orsakskedjan (v10.48): Media3:s
                                // meddelande är ofta bara "Asset loader
                                // error", den verkliga orsaken ligger
                                // i cause (och dess cause).
                                val causeChain = generateSequence(exportException.cause) { it.cause }
                                    .take(3).toList()
                                val reason = PipLogic.failureReason(
                                    exportException.errorCode,
                                    exportException.message,
                                    causeChain.firstOrNull()?.javaClass?.name,
                                    causeChain.joinToString(" <- ") {
                                        it.message ?: it.javaClass.simpleName
                                    }.takeIf { it.isNotBlank() },
                                )
                                Log.e("SpeedCamPip", "Export ${job.strategy} fas ${job.phase} " +
                                    "misslyckades: $reason", exportException)
                                handleFailure(job, temp, reason, exportException.errorCode)
                            }
                        }).build()
                        if (composition != null) transformer!!.start(composition, temp.absolutePath) else transformer!!.start(edited, temp.absolutePath)
                    } catch (e: Exception) {
                        val reason = PipLogic.failureReason(null, e.message, e.cause?.javaClass?.name ?: e.javaClass.name, e.cause?.message)
                        Log.e("SpeedCamPip", "Export ${job.strategy} kunde inte starta: $reason", e)
                        handleFailure(job, temp, reason, null)
                    }
                }
            } catch (e: Exception) {
                // Analys/probe-fel: gå vidare i strategikedjan (SIMPLE
                // kör utan stabiliseringsanalys) i stället för att ge upp.
                val reason = PipLogic.failureReason(null, e.message, e.cause?.javaClass?.name ?: e.javaClass.name, e.cause?.message)
                Log.e("SpeedCamPip", "Exportförberedelse ${job.strategy} misslyckades: $reason", e)
                main.post { handleFailure(job, temp, reason, null) }
            }
        }
    }

    /**
     * Ett försök misslyckades: nästa strategi i kedjan, eller slut.
     * TWO_PASS-andrapassets fel publicerar den kombinerade filmen
     * utan HUD (NOHUD-tagg, ärligt meddelande) – en film med båda
     * kamerorna är målet, originalen rörs aldrig här.
     */
    private fun handleFailure(job: Job, temp: File, reason: String, errorCode: Int?) {
        if (job.phase == 1 && job.combinedTemp != null) {
            temp.delete()
            worker.execute {
                val saved = runCatching {
                    publish(job.combinedTemp, job.outputTag + "_NOHUD")
                }.getOrNull()
                job.combinedTemp.delete()
                val message = if (saved != null)
                    LanguageStore.tr(context, "Bild-i-bild ingår, men HUD kunde inte brännas in")
                else LanguageStore.tr(context, "Videoexporten misslyckades; originalet finns kvar")
                val status = PipLogic.ExportStatus(
                    outcome = if (saved != null) PipLogic.PipOutcome.SUCCESS
                        else PipLogic.PipOutcome.FAILED,
                    reason = reason, errorCode = errorCode,
                    timeMs = System.currentTimeMillis(),
                    strategy = PipLogic.PipStrategy.TWO_PASS,
                    back = job.backInfo, front = job.frontInfo)
                main.post { finish(job, saved, message, saved != null, status) }
            }
            return
        }
        temp.delete()
        val firstReason = job.firstReason ?: reason
        val firstCode = job.firstErrorCode ?: errorCode
        val lastPip = if (job.strategy != PipLogic.PipStrategy.NO_PIP) job.strategy
            else job.lastPipStrategy
        val next = PipLogic.nextStrategy(job.strategy, job.pipUri != null, job.includeHud)
        if (next != null) {
            deleteInputCopies(job)
            queue.addFirst(job.copy(
                strategy = next, firstReason = firstReason,
                firstErrorCode = firstCode, lastPipStrategy = lastPip))
            transformer = null
            running = false
            next()
            return
        }
        val base = LanguageStore.tr(context, "Videoexporten misslyckades; originalet finns kvar")
        val note = if (job.pipUri != null)
            " · " + LanguageStore.trf(context, "Bild-i-bild misslyckades: %s", firstReason)
            else ""
        val status = PipLogic.ExportStatus(
            outcome = PipLogic.PipOutcome.FAILED,
            reason = withCompositor(job, firstReason), errorCode = firstCode,
            timeMs = System.currentTimeMillis(),
            strategy = lastPip ?: job.strategy,
            back = job.backInfo, front = job.frontInfo)
        finish(job, null, base + note, false, status)
    }

    /** Status för ett avslutat jobb; null när PiP inte var inblandad. */
    private fun statusFor(job: Job, saved: Boolean, pipIncluded: Boolean): PipLogic.ExportStatus? {
        if (job.pipUri == null) return null
        return when {
            pipIncluded -> PipLogic.ExportStatus(
                outcome = PipLogic.PipOutcome.SUCCESS,
                reason = job.firstReason?.let {
                    "lyckades med ${job.strategy} efter: $it"
                } ?: "",
                errorCode = job.firstErrorCode,
                timeMs = System.currentTimeMillis(),
                strategy = job.strategy,
                back = job.backInfo, front = job.frontInfo)
            saved -> PipLogic.ExportStatus(
                outcome = PipLogic.PipOutcome.FAILED,
                reason = withCompositor(job, job.firstReason ?: "okänt fel"),
                errorCode = job.firstErrorCode,
                timeMs = System.currentTimeMillis(),
                strategy = job.lastPipStrategy ?: job.strategy,
                back = job.backInfo, front = job.frontInfo)
            else -> PipLogic.ExportStatus(
                outcome = PipLogic.PipOutcome.FAILED,
                reason = withCompositor(job, job.firstReason ?: "exporten kunde inte sparas"),
                errorCode = job.firstErrorCode,
                timeMs = System.currentTimeMillis(),
                strategy = job.lastPipStrategy ?: job.strategy,
                back = job.backInfo, front = job.frontInfo)
        }
    }

    private fun withCompositor(job: Job, reason: String): String =
        job.compositorSizes?.let { "$reason [kompositor: $it]" } ?: reason

    /** Läser mått/rotation/längd/mime ur en filmfil (arbetstråd). */
    private fun probe(uri: Uri): PipLogic.InputInfo? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            fun meta(key: Int) = retriever.extractMetadata(key)
            PipLogic.InputInfo(
                width = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0,
                height = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0,
                rotationDeg = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0,
                durationMs = meta(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                mime = meta(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) ?: "",
            )
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()

    /**
     * PiP-layout: sekvens [PipLogic.BACK_SEQUENCE_INDEX] = bak
     * (primär, full bild, skala 1), sekvens
     * [PipLogic.FRONT_SEQUENCE_INDEX] = front (overlay ~30 % bredd
     * uppe till höger med marginal, aspekt bevarad). Utdatastorleken
     * är bakfilmens. De verkliga kompositörmåtten sparas i jobbet
     * för statusraden (v10.47).
     */
    private fun pipCompositorSettings(job: Job): VideoCompositorSettings =
        object : VideoCompositorSettings {
            private var backSize: Size? = null
            private var frontSize: Size? = null

            // Media3 1.6.1: Size är androidx.media3.common.util.Size,
            // inte android.util.Size (Actions #166).
            override fun getOutputSize(inputSizes: MutableList<Size>): Size {
                backSize = inputSizes.getOrNull(PipLogic.BACK_SEQUENCE_INDEX)
                frontSize = inputSizes.getOrNull(PipLogic.FRONT_SEQUENCE_INDEX)
                job.compositorSizes =
                    "bak ${backSize?.width}×${backSize?.height} " +
                    "front ${frontSize?.width}×${frontSize?.height}"
                Log.i("SpeedCamPip", "Kompositörmått: ${job.compositorSizes}")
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
                        val frontDurMs = job.frontInfo?.durationMs ?: 0L
                        val pastFront = frontDurMs > 0L &&
                            presentationTimeUs > frontDurMs * 1000L
                        StaticOverlaySettings.Builder()
                            .setAlphaScale(if (pastFront) 0f else 1f)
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

    /** Kopierar en inmatningsfilm till cache (arbetstråd). */
    private fun copyToCache(uri: Uri, tag: String): File? = runCatching {
        val copy = File.createTempFile("speedcam_pip_${tag}_", ".mp4", context.cacheDir)
        val input = checkNotNull(context.contentResolver.openInputStream(uri))
        input.use { stream -> copy.outputStream().use { stream.copyTo(it) } }
        check(copy.length() > 0)
        copy
    }.getOrNull()

    private fun deleteInputCopies(job: Job) {
        job.inputCopies.forEach { runCatching { it.delete() } }
        job.inputCopies = emptyList()
    }

    private fun finish(
        job: Job, uri: Uri?, message: String, pipIncluded: Boolean,
        status: PipLogic.ExportStatus?,
    ) {
        deleteInputCopies(job)
        transformer = null; running = false
        try { job.result(uri, message, pipIncluded, status) } finally { next() }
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

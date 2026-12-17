package com.speedcam.gps

import java.util.Locale

/**
 * Ren, testbar logik som tidigare låg inline i MainActivity/fetchers:
 * exportbeslut, CSV-formatering, inställningars standardvärden och
 * återhållsam hämtning från Overpass. Ingen beteendeändring avsedd,
 * utom där ogiltiga värden (NaN/negativt/oändligt) nu hanteras säkert.
 */

/** Ett GPS-sampel för HUD/CSV. speedKmh = NaN betyder okänd hastighet. */
data class SpeedCamHudSample(
    val elapsedMs: Long,
    val latitude: Double,
    val longitude: Double,
    val speedKmh: Double,
    val gForce: Float,
)

/**
 * Vad som startade en inspelning. Märks i den inbrända HUD:n och i filnamnet
 * så automatiska/sensorstartade filmer går att känna igen i efterhand.
 */
enum class RecordingTrigger(val label: String, val fileTag: String) {
    MANUAL("MANUELL", "MANUELL"),
    AUTOSTART("AUTOSTART", "AUTOSTART"),
    PARKING("PARKERING", "PARKERING"),
    INCIDENT("INCIDENT", "INCIDENT"),
}

object TriggerLogic {
    /** Startorsak utifrån sessionens flaggor; parkering väger tyngst. */
    fun fromFlags(autoStarted: Boolean, parkingEvent: Boolean): RecordingTrigger = when {
        parkingEvent -> RecordingTrigger.PARKING
        autoStarted -> RecordingTrigger.AUTOSTART
        else -> RecordingTrigger.MANUAL
    }

    /**
     * Ett kraftigt ryck under inspelning uppgraderar segmentets märkning till
     * INCIDENT – utom parkeringsevent, som redan är sensorstartade och låsta.
     */
    fun upgradedForIncident(current: RecordingTrigger): RecordingTrigger =
        if (current == RecordingTrigger.PARKING) current else RecordingTrigger.INCIDENT
}

object ExportLogic {
    /** Omkodning behövs bara om HUD ska brännas in eller stabilisering är på. */
    fun shouldExport(burnHud: Boolean, stabilizationOff: Boolean): Boolean =
        burnHud || !stabilizationOff

    /**
     * Samma exportbeslut oavsett startorsak: automatiskt och sensorstartade
     * inspelningar (autostart, parkering, incident) får exakt samma inbränning
     * som manuella, enligt användarens inställningar. Ingen startorsak får
     * tyst hoppa över exporten.
     */
    fun shouldExport(burnHud: Boolean, stabilizationOff: Boolean, trigger: RecordingTrigger): Boolean =
        shouldExport(burnHud, stabilizationOff)

    /**
     * Originalet får bara tas bort när användaren uttryckligen stängt av
     * "behåll original" OCH exporten lyckats OCH exportfilen verifierats
     * läsbar och icke-tom.
     */
    fun shouldDeleteOriginal(
        keepOriginal: Boolean,
        exportSucceeded: Boolean,
        exportReadableNonEmpty: Boolean,
    ): Boolean = !keepOriginal && exportSucceeded && exportReadableNonEmpty
}

object CsvLogic {
    // g_force tillkom i v10.35 så bevisklipp kan redovisa G-kraftstopp
    // även i efterhand. Äldre CSV utan kolumnen parsas med gForce = null.
    const val HEADER = "elapsed_ms,utc_ms,latitude,longitude,speed_kmh,accuracy_m,g_force"

    /** Hastighet i m/s till km/h; null för saknad/ogiltig hastighet. */
    fun speedKmh(metersPerSecond: Float?): Double? {
        if (metersPerSecond == null || !metersPerSecond.isFinite() || metersPerSecond < 0f) return null
        return metersPerSecond * 3.6
    }

    /**
     * En CSV-rad. Hastighetsfältet lämnas tomt när hastigheten saknas eller
     * är ogiltig – aldrig "NaN" och aldrig falsk 0.
     */
    fun formatRow(
        elapsedMs: Long,
        utcMs: Long,
        latitude: Double,
        longitude: Double,
        speedKmh: Double?,
        accuracyMeters: Float,
        gForce: Float? = null,
    ): String {
        val speedField = speedKmh
            ?.takeIf { it.isFinite() && it >= 0.0 }
            ?.let { String.format(Locale.US, "%.2f", it) } ?: ""
        val gField = gForce
            ?.takeIf { it.isFinite() && it >= 0f }
            ?.let { String.format(Locale.US, "%.2f", it) } ?: ""
        return "$elapsedMs,$utcMs,$latitude,$longitude,$speedField,$accuracyMeters,$gField"
    }
}

/**
 * Håller högsta G-värdet sedan senaste avläsning. Telemetrin samplas
 * bara vid GPS-uppdateringar (~1 gång/s), så ett ryck mellan samplen
 * missades helt i CSV/bevisklipp om bara ögonblicksvärdet skrevs.
 * Sensorn matar [offer] löpande; [consumePeak] returnerar toppen och
 * börjar om från aktuellt värde.
 */
class PeakTracker {
    private var current = 0f
    private var peak = 0f

    fun offer(value: Float) {
        if (!value.isFinite() || value < 0f) return
        current = value
        if (value > peak) peak = value
    }

    /** Toppen sedan förra avläsningen; nollställer till aktuellt värde. */
    fun consumePeak(): Float {
        val result = maxOf(peak, current)
        peak = current
        return result
    }
}

/** Nycklar och standardvärden för inställningarna, samlade på ett ställe. */
object SettingsLogic {
    const val PREFS_NAME = "video_settings"

    const val KEY_KEEP_ORIGINAL = "keep_original"
    const val DEFAULT_KEEP_ORIGINAL = true

    const val KEY_BURN_HUD = "burn_hud"
    const val DEFAULT_BURN_HUD = true

    const val KEY_USE_HEVC = "use_hevc"
    const val DEFAULT_USE_HEVC = true

    const val KEY_RECORDING_QUALITY = "recording_quality"
    const val DEFAULT_RECORDING_QUALITY = "fhd"

    const val KEY_SEGMENT_MINUTES = "segment_minutes"
    const val DEFAULT_SEGMENT_MINUTES = 3
    val SEGMENT_CHOICES = listOf(0, 1, 3, 5)

    const val KEY_LOOP_LIMIT_GB = "loop_limit_gb"
    const val DEFAULT_LOOP_LIMIT_GB = 10
    val LOOP_CHOICES_GB = listOf(2, 5, 10, 20)

    const val KEY_SPEED_WARNING = "speed_warning"
    const val DEFAULT_SPEED_WARNING = true

    const val KEY_AUTOSTART_DRIVE = "autostart_drive"
    const val DEFAULT_AUTOSTART_DRIVE = false

    const val KEY_AUTOSTART_CHARGE = "autostart_charge"
    const val DEFAULT_AUTOSTART_CHARGE = false

    const val KEY_PARKING_MODE = "parking_mode"
    const val DEFAULT_PARKING_MODE = false

    const val KEY_CAMERA_WARNING = "camera_warning"
    const val DEFAULT_CAMERA_WARNING = true

    /** Loop-gräns i byte; ogiltiga värden faller tillbaka på standard. */
    fun loopLimitBytes(gigabytes: Int): Long {
        val gb = if (gigabytes in LOOP_CHOICES_GB) gigabytes else DEFAULT_LOOP_LIMIT_GB
        return gb.toLong() * 1024L * 1024L * 1024L
    }

    /** Segmentlängd i minuter; ogiltiga värden faller tillbaka på standard. */
    fun segmentMinutes(value: Int): Int =
        if (value in SEGMENT_CHOICES) value else DEFAULT_SEGMENT_MINUTES
}

/**
 * Återhållsam Overpass-hämtning: första hämtningen direkt, därefter bara
 * efter minsta intervall och verklig förflyttning, eller efter längre tid
 * med viss förflyttning. Delas av hastighetsgräns- och kamerahämtaren.
 */
object FetchGateLogic {
    fun shouldFetch(
        hasFetched: Boolean,
        ageMs: Long,
        movedMeters: Double,
        minIntervalMs: Long,
        moveThresholdMeters: Double,
        refreshAfterMs: Long,
        refreshMoveMeters: Double,
    ): Boolean {
        if (!hasFetched) return true
        if (!movedMeters.isFinite()) return false
        if (ageMs < minIntervalMs) return false
        if (movedMeters > moveThresholdMeters) return true
        return ageMs > refreshAfterMs && movedMeters > refreshMoveMeters
    }
}

/** Ren logik för miniatyrbilder i filmlistan. */
object ThumbnailLogic {
    /** Cache-nyckel per film och storlek; olika storlekar cachas separat. */
    fun cacheKey(uri: String, widthPx: Int, heightPx: Int): String =
        "$uri@${widthPx.coerceAtLeast(1)}x${heightPx.coerceAtLeast(1)}"

    /**
     * Tidpunkt för miniatyrbildrutan: en sekund in i filmen, men aldrig förbi
     * mitten på korta klipp. Okänd längd ger första bildrutan.
     */
    fun frameTimeUs(durationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        val targetMs = minOf(1_000L, durationMs / 2L)
        return targetMs * 1_000L
    }
}

/**
 * Beslutslogik för HUD-exporten (v10.34): varje avslutat segment ska
 * antingen exporteras med inbränd HUD direkt, vänta som olåst
 * buffertsegment (kastas oomkodat efter 2 min om inget händer), eller –
 * bara när användaren själv stängt av både HUD och stabilisering – inte
 * omkodas alls. Ingen väg får tyst ge en film utan HUD: sent avslutade
 * front-/extralinsfiler (segmentbyte/sessionsslut hann före) ska fångas
 * av samma lås-/stoppbeslut som huvudlinsen.
 */
object HudExportLogic {
    enum class Decision { EXPORT_NOW, DEFER_BUFFER, NO_EXPORT }

    /** HUD-status för en originalfilm i filmlistan. */
    enum class HudState { NONE, EXPORTING, DEFERRED_BUFFER, FAILED }

    fun decide(
        burnHud: Boolean,
        stabilizationOff: Boolean,
        bufferOwned: Boolean,
        locked: Boolean,
        exportOnFinalize: Boolean,
        sessionEndedForSegment: Boolean,
    ): Decision = when {
        !ExportLogic.shouldExport(burnHud, stabilizationOff) -> Decision.NO_EXPORT
        // Olåst buffert väntar på lås – men aldrig om sessionen redan
        // slutat för segmentet (sent avslutad front/extralins): då finns
        // ingen kvar som släpper den, så exportera direkt i stället för
        // att låta den gå ut och raderas utan HUD.
        bufferOwned && !locked && !exportOnFinalize && !sessionEndedForSegment ->
            Decision.DEFER_BUFFER
        else -> Decision.EXPORT_NOW
    }

    /**
     * Sant när ett segment som avslutades sent (front/extralins efter
     * segmentbyte) hör till buffertfönstret som låstes vid en händelse:
     * segmentet startade inom fönstret före händelsen. Utan detta missar
     * sent avslutade filer låset, väntar förgäves och raderas efter
     * 2 minuter trots att händelsen sparades.
     */
    fun lateSegmentInLockWindow(
        bufferOwned: Boolean,
        segmentStartedMs: Long,
        lockEventMs: Long,
        bufferMs: Long = BufferLogic.BUFFER_MS,
        segmentMs: Long = BufferLogic.SEGMENT_MS,
    ): Boolean {
        if (!bufferOwned || segmentStartedMs <= 0L || lockEventMs <= 0L) return false
        return segmentStartedMs <= lockEventMs &&
            segmentStartedMs >= lockEventMs - bufferMs - segmentMs
    }

    /**
     * Filnamnstagg för exportkopian som ärligt säger om HUD brändes in,
     * så filmlistan aldrig påstår HUD för en ren stabiliseringsexport.
     */
    fun outputTag(baseTag: String, burnHud: Boolean): String =
        baseTag + if (burnHud) "_HUD" else "_NOHUD"

    /**
     * Steg för stabiliseringsanalysen: högst ~450 bildrutor analyseras
     * oavsett segmentlängd. Tidigare analyserades en bildruta var 33 ms
     * sekventiellt per lins, så HUD-exporten kunde ligga långt efter
     * inspelningen och filmer såg ut att sakna HUD fast exporten bara
     * inte hunnit fram.
     */
    fun analysisStepUs(durationUs: Long): Long {
        if (durationUs <= 0L) return 33_333L
        return maxOf(33_333L, durationUs / 450L)
    }

    /** Sant när en misslyckad HUD-export ska försökas igen enklare. */
    fun shouldRetryExport(burnHud: Boolean, attempt: Int): Boolean =
        burnHud && attempt == 0
}

/** Märkning som visas på/bredvid miniatyren i filmlistan. */
object VideoLabelLogic {
    /**
     * Bygger en kort märkning utifrån filnamn, låsstatus och HUD-status,
     * t.ex. "🔒 LÅST · PARKERING · ✓ HUD INBRÄND". Originalfilmer märks
     * alltid som utan HUD (exportkopian heter EDITED), så det aldrig är
     * tyst vilken film som har inbränd HUD. Null bara för tomt filnamn.
     */
    fun badge(
        fileName: String,
        locked: Boolean,
        hudState: HudExportLogic.HudState = HudExportLogic.HudState.NONE,
        pipMark: PipLogic.PipMark = PipLogic.PipMark.UNKNOWN,
        translate: (String) -> String = { it },
    ): String? {
        if (fileName.isBlank()) return null
        val name = fileName.uppercase(Locale.US)
        val parts = mutableListOf<String>()
        if (locked) parts += "🔒 LÅST"
        when {
            "PARKERING" in name -> parts += "🅿 PARKERING"
            "INCIDENT" in name -> parts += "⚠ INCIDENT"
            "AUTOSTART" in name -> parts += "▶ AUTOSTART"
        }
        if ("BUFFERT" in name) parts += "⏺ BUFFERT"
        if ("SELFIE" in name) parts += "🤳 FRONT"
        when {
            "ULTRAVID" in name -> parts += "🔭 ULTRAVID"
            "TELE" in name -> parts += "🔭 TELE"
            "LINS" in name -> parts += "📷 EXTRA LINS"
        }
        when {
            "NOHUD" in name -> parts += "UTAN HUD"
            // EDITED utan NOHUD: HUD-export (äldre filer saknar _HUD-taggen
            // men exporterades med HUD som standard).
            "EDITED" in name -> parts += "✓ HUD INBRÄND"
            hudState == HudExportLogic.HudState.EXPORTING ->
                parts += "ORIGINAL · ⏳ HUD EXPORTERAS"
            hudState == HudExportLogic.HudState.DEFERRED_BUFFER ->
                parts += "ORIGINAL · HUD VID LÅS/SPARA"
            hudState == HudExportLogic.HudState.FAILED ->
                parts += "ORIGINAL · ⚠ HUD-EXPORT MISSLYCKADES"
            else -> parts += "ORIGINAL · UTAN HUD"
        }
        // PiP-märkning (v10.47): ärligt om fronten ingår eller saknas
        // trots dubbelinspelning. Okänd (äldre fil) märks inte.
        when (pipMark) {
            PipLogic.PipMark.INCLUDED -> parts += "✓ PiP"
            PipLogic.PipMark.MISSING -> parts += "⚠ UTAN PiP"
            PipLogic.PipMark.UNKNOWN -> Unit
        }
        return parts.map(translate).joinToString(" · ")
    }
}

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
    const val HEADER = "elapsed_ms,utc_ms,latitude,longitude,speed_kmh,accuracy_m"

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
    ): String {
        val speedField = speedKmh
            ?.takeIf { it.isFinite() && it >= 0.0 }
            ?.let { String.format(Locale.US, "%.2f", it) } ?: ""
        return "$elapsedMs,$utcMs,$latitude,$longitude,$speedField,$accuracyMeters"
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

/** Märkning som visas på/bredvid miniatyren i filmlistan. */
object VideoLabelLogic {
    /**
     * Bygger en kort märkning utifrån filnamn och låsstatus, t.ex.
     * "🔒 LÅST · PARKERING · HUD". Null när inget särskilt gäller.
     */
    fun badge(fileName: String, locked: Boolean): String? {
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
        if ("EDITED" in name) parts += "HUD"
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }
}

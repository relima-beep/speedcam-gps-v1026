package com.speedcam.gps

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Ren, testbar logik för v10.28: autostart, parkeringsvakt,
 * incidentdetektering och fartkameravarningar.
 */

/** Beslut för autostart/autostopp utifrån GPS-hastighet över tid. */
object AutoStartLogic {
    const val DRIVE_SPEED_KMH = 15.0
    const val DRIVE_CONFIRM_MS = 5_000L
    const val STILL_SPEED_KMH = 3.0
    const val STILL_CONFIRM_MS = 180_000L

    enum class Action { NONE, START, STOP }

    /**
     * @param drivingSinceElapsedMs när hastigheten först gick över tröskeln, 0 = inte körande.
     * @param stillSinceElapsedMs när hastigheten först gick under stillatröskeln, 0 = inte stilla.
     * @return åtgärd samt uppdaterade tidsstämplar (drivingSince to stillSince).
     */
    fun evaluate(
        speedKmh: Double?,
        nowElapsedMs: Long,
        recording: Boolean,
        autoStarted: Boolean,
        autostartDriveEnabled: Boolean,
        drivingSinceElapsedMs: Long,
        stillSinceElapsedMs: Long,
    ): Triple<Action, Long, Long> {
        if (speedKmh == null || !speedKmh.isFinite() || speedKmh < 0.0) {
            // Okänd hastighet nollställer körbekräftelsen men inte stillatiden:
            // GPS-bortfall i tunnel ska inte autostoppa, och inte heller autostarta.
            return Triple(Action.NONE, 0L, stillSinceElapsedMs)
        }
        var drivingSince = drivingSinceElapsedMs
        var stillSince = stillSinceElapsedMs
        if (speedKmh >= DRIVE_SPEED_KMH) {
            if (drivingSince <= 0L) drivingSince = nowElapsedMs
            stillSince = 0L
        } else if (speedKmh < STILL_SPEED_KMH) {
            if (stillSince <= 0L) stillSince = nowElapsedMs
            drivingSince = 0L
        } else {
            // Mellan trösklarna: varken körbekräftelse eller stillatid byggs upp.
            drivingSince = 0L
            stillSince = 0L
        }
        val action = when {
            !recording && autostartDriveEnabled && drivingSince > 0L &&
                nowElapsedMs - drivingSince >= DRIVE_CONFIRM_MS -> Action.START
            recording && autoStarted && stillSince > 0L &&
                nowElapsedMs - stillSince >= STILL_CONFIRM_MS -> Action.STOP
            else -> Action.NONE
        }
        return Triple(action, drivingSince, stillSince)
    }
}

/** Beslut för parkeringsvaktens lägen. */
object ParkingLogic {
    /** Stillastående så här länge innan vakten går in automatiskt. */
    const val AUTO_GUARD_STILL_MS = 120_000L
    /** Inspelning efter parkeringsevent stoppar efter så här lång tid utan nytt ryck. */
    const val EVENT_RECORD_MS = 30_000L

    fun shouldAutoGuard(
        parkingEnabled: Boolean,
        recording: Boolean,
        guardActive: Boolean,
        stillSinceElapsedMs: Long,
        nowElapsedMs: Long,
    ): Boolean = parkingEnabled && !recording && !guardActive &&
        stillSinceElapsedMs > 0L && nowElapsedMs - stillSinceElapsedMs >= AUTO_GUARD_STILL_MS

    /** Körning igen avslutar vakten (autostart kan ta över om den är på). */
    fun shouldLeaveGuard(speedKmh: Double?): Boolean =
        speedKmh != null && speedKmh.isFinite() && speedKmh >= AutoStartLogic.DRIVE_SPEED_KMH
}

/**
 * Incidentdetektor: ett ordentligt ryck krävs, cirka 3,5 g med snabb
 * förändring bekräftat av ännu ett högt värde inom 250 ms, eller cirka
 * 4,6 g direkt. Samma trösklar i inspelning och parkeringsvakt.
 */
class IncidentDetector {
    private var lastMagnitude = 9.8f
    private var freeFallTimestamp = 0L
    private var candidateTimestamp = 0L
    private var lastTriggerTimestamp = 0L

    /** Mata in ett accelerometervärde (m/s², total magnitud). Sant = incident. */
    fun onMagnitude(magnitude: Float, nowElapsedMs: Long): Boolean {
        // Ogiltiga sensorvärden (NaN/oändligt/negativt) får varken utlösa
        // incident eller förgifta nästa jämförelse.
        if (!magnitude.isFinite() || magnitude < 0f) return false
        if (magnitude < 3.0f) freeFallTimestamp = nowElapsedMs
        val change = kotlin.math.abs(magnitude - lastMagnitude)
        lastMagnitude = magnitude
        val severeImpact = magnitude >= 45f && change >= 30f
        val strongJerk = magnitude >= 34f && change >= 24f
        val impactAfterFall = freeFallTimestamp > 0L &&
            nowElapsedMs - freeFallTimestamp in 0L..1800L && magnitude >= 38f
        val candidateAge = nowElapsedMs - candidateTimestamp
        val confirmed = candidateTimestamp > 0L && candidateAge in 1L..250L && magnitude >= 28f
        if (strongJerk || impactAfterFall) {
            if (candidateTimestamp == 0L || candidateAge > 250L) candidateTimestamp = nowElapsedMs
        } else if (candidateAge > 250L) {
            candidateTimestamp = 0L
        }
        if ((severeImpact || confirmed) &&
            (lastTriggerTimestamp == 0L || nowElapsedMs - lastTriggerTimestamp > 20_000L)
        ) {
            lastTriggerTimestamp = nowElapsedMs
            candidateTimestamp = 0L
            return true
        }
        return false
    }

    fun reset() {
        lastMagnitude = 9.8f
        freeFallTimestamp = 0L
        candidateTimestamp = 0L
        lastTriggerTimestamp = 0L
    }
}

/** En fartkamera från OpenStreetMap. */
data class SpeedCamera(
    val id: Long,
    val latitude: Double,
    val longitude: Double,
    val maxspeedKmh: Int?,
)

object SpeedCameraLogic {
    const val WARN_FAR_METERS = 500.0
    const val WARN_NEAR_METERS = 200.0
    /** Kameradata äldre än så här visas aldrig som aktuell. */
    const val DATA_MAX_AGE_MS = 600_000L
    /** Största vinkelavvikelse för att kameran ska räknas ligga framför. */
    const val MAX_BEARING_DIFF_DEGREES = 60.0

    fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val earthRadius = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        val clamped = a.coerceIn(0.0, 1.0)
        return earthRadius * 2 * atan2(sqrt(clamped), sqrt(1 - clamped))
    }

    /** Bäring från punkt 1 till punkt 2 i grader 0–360, 0 = norr. */
    fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLon = Math.toRadians(lon2 - lon1)
        val y = sin(dLon) * cos(Math.toRadians(lat2))
        val x = cos(Math.toRadians(lat1)) * sin(Math.toRadians(lat2)) -
            sin(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    fun bearingDifference(a: Double, b: Double): Double {
        val diff = kotlin.math.abs((a - b) % 360.0)
        return if (diff > 180.0) 360.0 - diff else diff
    }

    /**
     * Ligger kameran framför i färdriktningen? Utan GPS-kurs (null) kan vi
     * inte veta; då räknas den som framför bara på kort avstånd, för att
     * minska falsklarm för kameror bakom.
     */
    fun isAhead(
        userLat: Double,
        userLon: Double,
        courseDegrees: Double?,
        camera: SpeedCamera,
        distanceMeters: Double,
    ): Boolean {
        if (courseDegrees == null || courseDegrees.isNaN()) return distanceMeters <= WARN_NEAR_METERS
        val toCamera = bearingDegrees(userLat, userLon, camera.latitude, camera.longitude)
        return bearingDifference(courseDegrees, toCamera) <= MAX_BEARING_DIFF_DEGREES
    }

    data class Nearest(val camera: SpeedCamera, val distanceMeters: Double)

    /** Närmaste kamera framför inom varningsavstånd, eller null. */
    fun nearestAhead(
        userLat: Double,
        userLon: Double,
        courseDegrees: Double?,
        cameras: List<SpeedCamera>,
    ): Nearest? = cameras
        .map { Nearest(it, distanceMeters(userLat, userLon, it.latitude, it.longitude)) }
        .filter { it.distanceMeters <= WARN_FAR_METERS }
        .filter { isAhead(userLat, userLon, courseDegrees, it.camera, it.distanceMeters) }
        .minByOrNull { it.distanceMeters }

    /**
     * Varningssteg: 2 = nära (≤200 m), 1 = långt (≤500 m), 0 = ingen varning.
     * Varna bara när steget ökar jämfört med [alreadyWarnedStage] för kameran.
     */
    fun warningStage(distanceMeters: Double): Int = when {
        !distanceMeters.isFinite() || distanceMeters < 0.0 -> 0
        distanceMeters <= WARN_NEAR_METERS -> 2
        distanceMeters <= WARN_FAR_METERS -> 1
        else -> 0
    }

    fun shouldWarn(distanceMeters: Double, alreadyWarnedStage: Int, enabled: Boolean): Boolean =
        enabled && warningStage(distanceMeters) > alreadyWarnedStage

    fun isDataFresh(fetchedElapsedMs: Long, nowElapsedMs: Long, gpsFresh: Boolean): Boolean {
        if (!gpsFresh || fetchedElapsedMs <= 0L) return false
        return nowElapsedMs - fetchedElapsedMs in 0..DATA_MAX_AGE_MS
    }

    /** Bygger kamera från OSM-taggar defensivt; null om position saknas/ogiltig. */
    fun cameraFromTags(id: Long, latitude: Double?, longitude: Double?, tags: Map<String, String>): SpeedCamera? {
        if (id <= 0L) return null
        if (latitude == null || longitude == null) return null
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        val isCamera = tags["highway"] == "speed_camera" ||
            tags["enforcement"] == "maxspeed" ||
            tags["type"] == "enforcement"
        if (!isCamera) return null
        return SpeedCamera(
            id = id,
            latitude = latitude,
            longitude = longitude,
            maxspeedKmh = SpeedLimitLogic.parseMaxspeed(tags["maxspeed"]),
        )
    }
}

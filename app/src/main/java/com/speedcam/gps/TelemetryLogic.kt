package com.speedcam.gps

/** Pure GPS/HUD decisions kept separate from Android views so they can be unit-tested. */
object GpsStatusLogic {
    enum class State { SEARCHING, STALE, NO_SPEED, LIVE }

    const val STALE_AFTER_MS = 5_000L

    fun state(lastLocationElapsedMs: Long, nowElapsedMs: Long, hasSpeed: Boolean): State {
        if (lastLocationElapsedMs <= 0L) return State.SEARCHING
        val age = nowElapsedMs - lastLocationElapsedMs
        if (age < 0L || age > STALE_AFTER_MS) return State.STALE
        return if (hasSpeed) State.LIVE else State.NO_SPEED
    }
}

object HudSampleLookup {
    /** Senaste sample vid eller före [timeMs]; före första samplet returneras det första
     *  (HUD:n visar då första kända position i stället för tomt). Null bara vid tom lista. */
    fun sampleAt(samples: List<SpeedCamHudSample>, timeMs: Long): SpeedCamHudSample? {
        if (samples.isEmpty()) return null
        var low = 0
        var high = samples.lastIndex
        var result = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (samples[mid].elapsedMs <= timeMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return samples[result]
    }
}

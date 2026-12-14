package com.speedcam.gps

/**
 * Ren, testbar logik för dashcam-bufferten (v10.31): appen spelar in
 * kontinuerligt i korta segment och raderar buffertsegment äldre än
 * 2 minuter om inget hänt. Vid incident eller manuell "Spara" låses
 * bufferten (upp till 2 min före) plus 10 sekunder efter händelsen.
 *
 * Manuell REC stoppas ALDRIG av 10-sekundersregeln – den hör bara till
 * incidentstoppet för autostartad inspelning och till buffertens
 * "+10 sekunder efter händelsen".
 */
object BufferLogic {
    /** Så länge bufferten behålls bakåt i tiden. */
    const val BUFFER_MS = 120_000L

    /** Extra inspelning efter en händelse innan klippet stängs/låses. */
    const val POST_EVENT_MS = 10_000L

    /** Buffertsegmentens längd. */
    const val SEGMENT_MS = 30_000L

    enum class SessionKind { MANUAL, AUTOSTART, PARKING, BUFFER }

    /**
     * Vad ett ordentligt ryck ska göra med pågående inspelning:
     * - MANUAL: lås segmentet, men stoppa aldrig inspelningen (Olegs regel).
     * - BUFFER: lås bufferten + spela in 10 s till, fortsätt sedan buffra.
     * - AUTOSTART: lås och stoppa efter 10 s (som förut).
     * - PARKING: förläng parkeringseventet (egen 30 s-regel).
     */
    enum class IncidentAction { LOCK_ONLY, SAVE_BUFFER_PLUS_10S, LOCK_AND_STOP_AFTER_10S, EXTEND_PARKING }

    fun incidentAction(kind: SessionKind): IncidentAction = when (kind) {
        SessionKind.MANUAL -> IncidentAction.LOCK_ONLY
        SessionKind.BUFFER -> IncidentAction.SAVE_BUFFER_PLUS_10S
        SessionKind.AUTOSTART -> IncidentAction.LOCK_AND_STOP_AFTER_10S
        SessionKind.PARKING -> IncidentAction.EXTEND_PARKING
    }

    /** Sant bara för sessioner som incidenten får stoppa automatiskt. */
    fun incidentMayStopRecording(kind: SessionKind): Boolean =
        incidentAction(kind) == IncidentAction.LOCK_AND_STOP_AFTER_10S

    /**
     * Buffertsegment som ska raderas nu: bara buffertens egna, olåsta
     * segment vars slut (registreringstid) är äldre än buffertfönstret.
     * Låsta, manuellt sparade och oregistrerade filer rörs aldrig –
     * oregistrerade finns inte ens i listan.
     */
    fun expiredBufferUris(
        records: List<SegmentRecord>,
        nowMs: Long,
        bufferMs: Long = BUFFER_MS,
    ): List<String> {
        if (bufferMs <= 0L) return emptyList()
        val cutoff = nowMs - bufferMs
        return records
            .filter { it.bufferOwned && !it.locked && it.createdAtMs in 1..cutoff }
            .map { it.uri }
    }

    /**
     * Buffertsegment som ska låsas vid en händelse: buffertens egna
     * segment som slutade inom buffertfönstret före händelsen
     * (upp till 2 min före). Redan låsta behöver inte låsas igen.
     */
    fun bufferUrisToLock(
        records: List<SegmentRecord>,
        eventMs: Long,
        bufferMs: Long = BUFFER_MS,
    ): List<String> {
        if (bufferMs <= 0L) return emptyList()
        val from = eventMs - bufferMs
        return records
            .filter { it.bufferOwned && !it.locked && it.createdAtMs >= from }
            .map { it.uri }
    }
}

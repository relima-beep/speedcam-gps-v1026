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

    /** Buffertsegmentens längd (60 s sedan v10.41, var 30 s: färre filer). */
    const val SEGMENT_MS = 60_000L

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
        protectedUris: Set<String> = emptySet(),
    ): List<String> {
        if (bufferMs <= 0L) return emptyList()
        return records
            .filter { record ->
                // Segmentets eget sessionsfönster gäller som golv
                // (v10.38): ett kortare aktuellt fönster (profilbyte,
                // Pro av) raderar aldrig i efterhand. Skyddade uris –
                // källor som väntar på/pågår i HUD-export – rörs aldrig.
                val windowMs = maxOf(bufferMs, record.bufferWindowMs)
                record.bufferOwned && !record.locked &&
                    record.uri !in protectedUris &&
                    record.createdAtMs in 1..(nowMs - windowMs)
            }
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

    /**
     * Poster som ska låsas vid en incident utanför buffertläget: allt som
     * registrerats från [fromMs] (föregående + aktuellt segment) – alla
     * linser och redan klara HUD-exportkopior, inte bara huvudlinsens
     * original. Annars kan loop-rensningen ta HUD-kopian av en låst
     * incident medan originalet ligger kvar låst.
     */
    fun urisToLockInWindow(records: List<SegmentRecord>, fromMs: Long): List<String> {
        if (fromMs <= 0L) return emptyList()
        return records.filter { !it.locked && it.createdAtMs >= fromMs }.map { it.uri }
    }

    // ---- Uppskjuten HUD-export (v10.32) ----
    // Olåsta buffertsegment omkodas INTE direkt: de ska ändå raderas efter
    // 2 minuter om inget händer. Original + HUD-sampel väntar i en lista
    // och exporteras först när segmentet låses (SPARA/ryck) eller sessionen
    // stoppas med avsikt att behålla. Låsta klipp får alltså fortfarande
    // allt inbränt, men lång buffertkörning bygger ingen exportkö.

    /** Ett buffertsegment som väntar på eventuellt lås innan HUD-export. */
    data class PendingBufferSegment(
        val uri: String,
        /** Segmentets sluttid – samma tid som registreras i SegmentStore. */
        val createdAtMs: Long,
        /** Sessionens buffertfönster (v10.38), 0 = okänt. Se [expiredBufferUris]. */
        val bufferWindowMs: Long = 0L,
    )

    /**
     * Sant när exporten ska skjutas upp: bara buffertens egna, olåsta
     * segment. Låsta segment och alla icke-buffertinspelningar (manuell,
     * autostart utan buffert, parkering, incident) exporteras direkt.
     */
    fun shouldDeferExport(bufferOwned: Boolean, locked: Boolean): Boolean =
        bufferOwned && !locked

    /**
     * Väntande segment vars låsning nu ska utlösa HUD-export – exakt de
     * som låstes, en gång var. Samma regel för huvudlins, front och
     * extralinser (Alla linser): varje linsfil har sin egen väntande post.
     */
    fun pendingToExportOnLock(
        pending: List<PendingBufferSegment>,
        lockedUris: Set<String>,
    ): List<PendingBufferSegment> =
        pending.filter { it.uri in lockedUris }.distinctBy { it.uri }

    /**
     * Väntande segment som passerat buffertfönstret olåsta: de ska kastas
     * (sampel + post) utan att någonsin ha omkodats, samtidigt som
     * originalfilerna raderas av [expiredBufferUris].
     */
    fun pendingExpired(
        pending: List<PendingBufferSegment>,
        nowMs: Long,
        bufferMs: Long = BUFFER_MS,
    ): List<PendingBufferSegment> {
        if (bufferMs <= 0L) return emptyList()
        return pending.filter { segment ->
            // Samma golv som för registrerade segment (v10.38).
            val windowMs = maxOf(bufferMs, segment.bufferWindowMs)
            segment.createdAtMs in 1..(nowMs - windowMs)
        }
    }

    /**
     * Väntande segment som fortfarande är inom fönstret när sessionen
     * stoppas: de exporteras då (användaren stoppade med avsikt att
     * behålla, eller autostopp). Utgångna segment ingår inte – de kastas.
     * Okänd tid (0) behålls hellre än kastas, som i [expiredBufferUris].
     */
    fun pendingToKeepOnSessionStop(
        pending: List<PendingBufferSegment>,
        nowMs: Long,
        bufferMs: Long = BUFFER_MS,
    ): List<PendingBufferSegment> {
        val expired = pendingExpired(pending, nowMs, bufferMs).map { it.uri }.toSet()
        return pending.filter { it.uri !in expired }.distinctBy { it.uri }
    }

    /**
     * Registreringspost för en exportkopia: ärver segmentets ursprungliga
     * tid och buffertägande (fångat vid segmentstart/slut), inte exportens
     * sluttid. En fördröjd export får alltså inget nytt 2-minutersfönster,
     * och en kopia som blir klar efter buffertstopp raderas/låses ändå
     * tillsammans med originalet.
     */
    fun exportCopyRecord(
        copyUri: String,
        sizeBytes: Long,
        sourceCreatedAtMs: Long,
        locked: Boolean,
        bufferOwned: Boolean,
        bufferWindowMs: Long = 0L,
    ): SegmentRecord = SegmentRecord(
        uri = copyUri,
        sizeBytes = sizeBytes.coerceAtLeast(0L),
        createdAtMs = sourceCreatedAtMs,
        locked = locked,
        bufferOwned = bufferOwned,
        // Kopian ärver även sessionens fönster (v10.38), annars kan
        // städningen i exportcallbacken radera den direkt om aktuellt
        // fönster hunnit bli kortare än sessionens.
        bufferWindowMs = bufferWindowMs.coerceAtLeast(0L),
    )
}

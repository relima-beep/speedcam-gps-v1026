package com.speedcam.gps

/**
 * Dubblettskydd (v10.42) efter Olegs telefontest 2026-12-16: en liten
 * parkeringsinspelning syntes som fyra filer i telefonens filhanterare –
 * samma original tre gånger (samma namn, exakt samma storlek) plus
 * EDITED-kopian. En inspelning ska bli max original + HUD-kopia.
 *
 * Ren, testbar logik. Två delar:
 * 1. [duplicatesToDelete] väljer exakta dubbletter i appens egen
 *    filmmapp (Movies/SpeedCamGPS) som får städas bort. Bevisklipps-
 *    kopior i Download/SpeedCamGPS/Bevis rörs ALDRIG – de är avsiktliga
 *    kopior med samma namn/storlek som originalet, och filhanterarens
 *    "Videor"-vy räknar in dem. Låsta filer raderas aldrig och en
 *    grupp med flera låsta poster lämnas helt orörd.
 * 2. [dedupeRecords] slår ihop dubbla poster för samma URI i
 *    segmentindexet så lås/buffertägande aldrig tappas vid dubbel
 *    registrering.
 */
object DuplicateLogic {

    /** En rad ur MediaStore för en videofil. */
    data class MediaVideoRow(
        val uri: String,
        val displayName: String,
        val sizeBytes: Long,
        val durationMs: Long,
        val dateAddedSeconds: Long,
        val relativePath: String,
    )

    /** Appens egen filmmapp – enda mappen städningen får röra. */
    const val MOVIES_PATH = "Movies/SpeedCamGPS"

    /**
     * URI:er till exakta dubbletter som säkert kan raderas: samma
     * filnamn (innehåller starttid på millisekunden), samma storlek
     * och samma längd, i appens egen filmmapp. En post behålls alltid
     * per grupp – låst i första hand, annars registrerad, annars
     * äldst. Låsta poster raderas aldrig; finns flera låsta i samma
     * grupp rörs ingen av dem (konservativt: hellre en dubblett kvar
     * än en låst film borta). Okänd storlek (0) städas aldrig.
     */
    fun duplicatesToDelete(
        rows: List<MediaVideoRow>,
        registeredUris: Set<String>,
        lockedUris: Set<String>,
    ): List<String> {
        val own = rows.filter { row ->
            row.relativePath.trimEnd('/') == MOVIES_PATH &&
                row.displayName.startsWith("SpeedCam_") &&
                row.displayName.endsWith(".mp4") &&
                row.sizeBytes > 0L
        }
        val toDelete = mutableListOf<String>()
        own.groupBy { Triple(it.displayName, it.sizeBytes, it.durationMs) }
            .values
            .filter { it.size > 1 }
            .forEach { group ->
                val locked = group.filter { it.uri in lockedUris }
                if (locked.size > 1) return@forEach
                val keeper = locked.firstOrNull()
                    ?: group.filter { it.uri in registeredUris }
                        .minByOrNull { it.dateAddedSeconds }
                    ?: group.minByOrNull { it.dateAddedSeconds }
                    ?: return@forEach
                group.filter { it.uri != keeper.uri && it.uri !in lockedUris }
                    .forEach { toDelete += it.uri }
            }
        return toDelete
    }

    /**
     * Slår ihop dubbla indexposter för samma URI: lås och
     * buffertägande ärvs (OR), storleken tar max, skapandetiden tar
     * äldsta kända och buffertfönstret tar max – samma regler som
     * SegmentStore.register redan tillämpar vid omregistrering.
     * Ordningen på första förekomsten behålls.
     */
    fun dedupeRecords(records: List<SegmentRecord>): List<SegmentRecord> {
        val byUri = LinkedHashMap<String, SegmentRecord>()
        records.forEach { record ->
            val previous = byUri[record.uri]
            byUri[record.uri] = if (previous == null) record else SegmentRecord(
                uri = record.uri,
                sizeBytes = maxOf(previous.sizeBytes, record.sizeBytes),
                createdAtMs = listOf(previous.createdAtMs, record.createdAtMs)
                    .filter { it > 0L }.minOrNull() ?: 0L,
                locked = previous.locked || record.locked,
                bufferOwned = previous.bufferOwned || record.bufferOwned,
                bufferWindowMs = maxOf(previous.bufferWindowMs, record.bufferWindowMs),
                pipMark = PipLogic.mergeMark(previous.pipMark, record.pipMark),
            )
        }
        return byUri.values.toList()
    }
}

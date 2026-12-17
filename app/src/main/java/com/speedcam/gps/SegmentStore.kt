package com.speedcam.gps

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject

/**
 * Index över filer appen själv spelat in. Loop-radering rör bara filer som
 * finns i indexet, aldrig låsta filer och aldrig skyddade URI:er.
 */
class SegmentStore(context: Context, prefsName: String = "segment_index") {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    @Synchronized
    fun records(): List<SegmentRecord> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        // Dubblettvakt (v10.42): dubbla poster för samma URI slås ihop
        // vid läsning så lås/buffertägande aldrig tappas eller räknas
        // dubbelt i loop-/buffertstädningen.
        return DuplicateLogic.dedupeRecords(runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val uri = item.optString("uri")
                    if (uri.isEmpty()) continue
                    add(
                        SegmentRecord(
                            uri = uri,
                            sizeBytes = item.optLong("size", 0L),
                            createdAtMs = item.optLong("created", 0L),
                            locked = item.optBoolean("locked", false),
                            bufferOwned = item.optBoolean("buffer", false),
                            bufferWindowMs = item.optLong("window", 0L),
                            pipMark = PipLogic.PipMark.fromStorage(item.optString("pip")),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList()))
    }

    @Synchronized
    private fun save(records: List<SegmentRecord>) {
        val array = JSONArray()
        records.forEach { record ->
            array.put(
                JSONObject()
                    .put("uri", record.uri)
                    .put("size", record.sizeBytes)
                    .put("created", record.createdAtMs)
                    .put("locked", record.locked)
                    .put("buffer", record.bufferOwned)
                    .put("window", record.bufferWindowMs)
                    .put("pip", record.pipMark.storage)
            )
        }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    /**
     * Registrerar en inspelad fil. Storleken läses från MediaStore om den
     * inte anges. [createdAtMs] är segmentets egen tid: exportkopior ärver
     * originalsegmentets tid (v10.32) så en fördröjd export inte får ett
     * nytt 2-minuters buffertfönster. En redan registrerad fil behåller
     * alltid sin ursprungliga tid.
     */
    @Synchronized
    fun register(
        uri: Uri,
        locked: Boolean = false,
        sizeBytes: Long? = null,
        bufferOwned: Boolean = false,
        createdAtMs: Long? = null,
        bufferWindowMs: Long = 0L,
        pipMark: PipLogic.PipMark = PipLogic.PipMark.UNKNOWN,
    ) {
        if (uri == Uri.EMPTY) return
        val size = sizeBytes ?: querySize(uri)
        val existing = records()
        val previous = existing.firstOrNull { it.uri == uri.toString() }
        val updated = existing.filterNot { it.uri == uri.toString() } + SegmentRecord(
            uri = uri.toString(),
            sizeBytes = if (size > 0L) size else previous?.sizeBytes ?: 0L,
            createdAtMs = previous?.createdAtMs?.takeIf { it > 0L }
                ?: createdAtMs?.takeIf { it > 0L }
                ?: System.currentTimeMillis(),
            locked = locked || (previous?.locked == true),
            bufferOwned = bufferOwned || (previous?.bufferOwned == true),
            // Sessionens fönster (v10.38) tappas aldrig vid omregistrering.
            bufferWindowMs = maxOf(bufferWindowMs, previous?.bufferWindowMs ?: 0L),
            // PiP-märkningen (v10.47) tappas aldrig vid omregistrering.
            pipMark = PipLogic.mergeMark(previous?.pipMark ?: PipLogic.PipMark.UNKNOWN, pipMark),
        )
        save(updated)
    }

    @Synchronized
    fun lock(uri: Uri?) {
        if (uri == null || uri == Uri.EMPTY) return
        val all = records()
        if (all.none { it.uri == uri.toString() }) {
            // Filen hann inte registreras (t.ex. export pågår): registrera låst direkt.
            register(uri, locked = true)
            return
        }
        save(all.map { if (it.uri == uri.toString()) it.copy(locked = true) else it })
    }

    @Synchronized
    fun isLocked(uri: Uri): Boolean =
        records().any { it.uri == uri.toString() && it.locked }

    @Synchronized
    fun remove(uri: Uri) {
        save(records().filterNot { it.uri == uri.toString() })
    }

    /**
     * Låser buffertsegmenten inom fönstret före en händelse (2 min gratis,
     * 5 min med Pro – fönstret skickas in av anroparen, v10.35).
     */
    @Synchronized
    fun lockBufferWindow(
        eventMs: Long = System.currentTimeMillis(),
        bufferMs: Long = BufferLogic.BUFFER_MS,
    ): Int {
        val toLock = BufferLogic.bufferUrisToLock(records(), eventMs, bufferMs).toSet()
        if (toLock.isEmpty()) return 0
        save(records().map { if (it.uri in toLock) it.copy(locked = true) else it })
        return toLock.size
    }

    /**
     * Låser allt registrerat från [fromMs] (föregående + aktuellt segment,
     * alla linser och klara exportkopior) vid en incident (v10.34).
     */
    @Synchronized
    fun lockWindow(fromMs: Long): Int {
        val toLock = BufferLogic.urisToLockInWindow(records(), fromMs).toSet()
        if (toLock.isEmpty()) return 0
        save(records().map { if (it.uri in toLock) it.copy(locked = true) else it })
        return toLock.size
    }

    /**
     * Raderar buffertens egna olåsta segment äldre än buffertfönstret
     * (2 min gratis, 5 min med Pro, v10.35). Segmentets eget
     * sessionsfönster är golv och skyddade uris (väntande export)
     * rörs aldrig (v10.38).
     * Låsta/manuellt sparade/oregisterade filer rörs aldrig.
     */
    @Synchronized
    fun deleteExpiredBuffer(
        nowMs: Long = System.currentTimeMillis(),
        bufferMs: Long = BufferLogic.BUFFER_MS,
        protectedUris: Set<String> = emptySet(),
    ): Int {
        val expired = BufferLogic.expiredBufferUris(
            records(), nowMs, bufferMs, protectedUris).toSet()
        if (expired.isEmpty()) return 0
        var deleted = 0
        for (uri in expired) {
            val removed = runCatching {
                appContext.contentResolver.delete(Uri.parse(uri), null, null) > 0
            }.getOrDefault(false)
            if (removed) deleted++
        }
        save(records().filterNot { it.uri in expired })
        return deleted
    }

    /**
     * Raderar äldsta olåsta registrerade filer tills totalen ryms inom gränsen.
     * Returnerar antal raderade filer.
     */
    @Synchronized
    fun enforceLoop(limitBytes: Long, protectedUris: Set<String> = emptySet()): Int {
        if (limitBytes <= 0L) return 0
        // Uppdatera storlekar för filer vars storlek var okänd vid registrering.
        var all = records().map { record ->
            if (record.sizeBytes > 0L) record
            else record.copy(sizeBytes = querySize(Uri.parse(record.uri)))
        }
        val toDelete = LoopLogic.selectForDeletion(all, limitBytes, protectedUris)
        if (toDelete.isEmpty()) {
            save(all)
            return 0
        }
        var deleted = 0
        val deletedUris = mutableSetOf<String>()
        for (record in toDelete) {
            val removed = runCatching {
                appContext.contentResolver.delete(Uri.parse(record.uri), null, null) > 0
            }.getOrDefault(false)
            // Även om filen redan är borta tas den ur indexet.
            deletedUris += record.uri
            if (removed) deleted++
        }
        all = all.filterNot { it.uri in deletedUris }
        save(all)
        return deleted
    }

    private fun querySize(uri: Uri): Long = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else 0L
            } else 0L
        } ?: 0L
    }.getOrDefault(0L)

    private companion object {
        const val KEY = "records_v1"
    }
}

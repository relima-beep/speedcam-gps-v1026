package com.speedcam.gps

import java.net.URLEncoder

/**
 * Ren, testbar logik för molnvalvet (v10.51, Pro): uppladdningskö,
 * status, omförsök, nätverksval, retention och objektvägar.
 *
 * Design: låsta bevisklipp (film + rapport + telemetri) laddas upp
 * automatiskt till användarens privata molnutrymme (Supabase Storage,
 * se docs/CLOUD.md). Allt är AV som standard och kräver Pro +
 * inloggning + konfigurerad server – utan det fungerar appen exakt
 * som förut och ingenting lämnar telefonen.
 *
 * Ärlighet: status säger alltid vad som faktiskt hänt. "Uppladdat"
 * sätts först efter att servern bekräftat och storlek/SHA-256
 * stämmer; slutgiltigt fel visas med orsak (popup + status i
 * filmlistan), aldrig tyst.
 */
object CloudLogic {
    /** Standard: molnvalvet av tills användaren slår på det. */
    const val DEFAULT_ENABLED = false

    /** Standard: bara Wi-Fi (stora filer ska inte äta mobildata). */
    const val DEFAULT_WIFI_ONLY = true

    /** Dagar ett klipp behålls i molnet innan det raderas. */
    const val RETENTION_DAYS = 90L
    const val RETENTION_MS = RETENTION_DAYS * 24L * 60L * 60L * 1000L

    /** Max omförsök innan felet är slutgiltigt och popup visas. */
    const val MAX_ATTEMPTS = 5

    /** Bucket-namn i Supabase Storage (privat, RLS per användare). */
    const val BUCKET = "evidence"

    enum class CloudStatus { QUEUED, UPLOADING, UPLOADED, FAILED }

    enum class NetworkKind { NONE, WIFI, MOBILE, OTHER }

    /**
     * En fil i uppladdningskön. [id] är stabil (filnamn + storlek) så
     * samma klipp aldrig köas två gånger. [sourceUri] är content-URI:n
     * på telefonen; [objectPath] är vägen i molnet under användarens
     * egen mapp. [sha256] räknas före uppladdning och verifieras mot
     * serverns metadata efteråt.
     */
    data class QueueItem(
        val id: String,
        val sourceUri: String,
        val fileName: String,
        val mimeType: String,
        val sizeBytes: Long,
        val sha256: String,
        val objectPath: String,
        val status: CloudStatus = CloudStatus.QUEUED,
        val attempts: Int = 0,
        val lastError: String? = null,
        val enqueuedAtMs: Long = 0L,
        val uploadedAtMs: Long = 0L,
        val nextAttemptAtMs: Long = 0L,
    ) {
        /** När klippet raderas ur molnet (0 om inte uppladdat). */
        val expiresAtMs: Long
            get() = if (uploadedAtMs > 0L) uploadedAtMs + RETENTION_MS else 0L

        fun isExpired(nowMs: Long): Boolean =
            expiresAtMs > 0L && nowMs >= expiresAtMs
    }

    /** Stabilt kö-id: samma fil köas aldrig två gånger. */
    fun itemId(fileName: String, sizeBytes: Long): String =
        "${fileName.trim().lowercase()}|$sizeBytes"

    /**
     * Objektväg i molnet: <användar-id>/<år-månad>/<filnamn>.
     * Användarmappen krävs av RLS-policyn (varje användare ser bara
     * sin egen mapp). Filnamnet saneras så inga sökvägsdelar kan
     * smita in.
     */
    fun objectPath(userId: String, fileName: String, createdAtMs: Long): String {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = createdAtMs
        val ym = "%04d-%02d".format(
            cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1)
        return "${sanitizeSegment(userId)}/$ym/${sanitizeSegment(fileName)}"
    }

    fun sanitizeSegment(raw: String): String =
        raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', '_').ifBlank { "fil" }

    /** URL-kodar en objektväg segment för segment (behåller /). */
    fun encodePath(path: String): String =
        path.split('/').joinToString("/") {
            URLEncoder.encode(it, "UTF-8").replace("+", "%20")
        }

    /**
     * Får uppladdning ske nu? Kräver påslaget molnvalv, Pro,
     * inloggning, konfigurerad server och tillåtet nätverk.
     */
    fun mayUpload(
        enabled: Boolean,
        isPro: Boolean,
        signedIn: Boolean,
        configured: Boolean,
        wifiOnly: Boolean,
        network: NetworkKind,
    ): Boolean {
        if (!enabled || !isPro || !signedIn || !configured) return false
        return when (network) {
            NetworkKind.NONE -> false
            NetworkKind.WIFI -> true
            NetworkKind.MOBILE, NetworkKind.OTHER -> !wifiOnly
        }
    }

    /**
     * Återställer poster som fastnat i UPLOADING (appen dödades mitt
     * i en uppladdning): de köas om direkt, annars försöks de aldrig
     * igen eftersom [nextDue] bara tar QUEUED.
     */
    fun recoverStuck(items: List<QueueItem>): List<QueueItem> =
        items.map {
            if (it.status == CloudStatus.UPLOADING)
                it.copy(status = CloudStatus.QUEUED, nextAttemptAtMs = 0L)
            else it
        }

    /** Nästa köpost som ska försökas nu (äldst först, backoff respekteras). */
    fun nextDue(items: List<QueueItem>, nowMs: Long): QueueItem? =
        items.filter {
            it.status == CloudStatus.QUEUED && it.nextAttemptAtMs <= nowMs
        }.minByOrNull { it.enqueuedAtMs }

    /**
     * Backoff före nästa omförsök: 1, 5, 15, 60 minuter. Efter
     * [MAX_ATTEMPTS] är felet slutgiltigt (null = ge upp, visa popup).
     */
    fun retryDelayMs(attemptsSoFar: Int): Long? = when (attemptsSoFar) {
        0 -> 60_000L
        1 -> 5 * 60_000L
        2 -> 15 * 60_000L
        3 -> 60 * 60_000L
        else -> null
    }

    /** Tillstånd efter ett misslyckat försök. */
    fun afterFailure(item: QueueItem, error: String, nowMs: Long): QueueItem {
        val attempts = item.attempts + 1
        val delay = retryDelayMs(attempts - 1)
        return if (attempts >= MAX_ATTEMPTS || delay == null) {
            item.copy(status = CloudStatus.FAILED, attempts = attempts,
                lastError = error, nextAttemptAtMs = 0L)
        } else {
            item.copy(status = CloudStatus.QUEUED, attempts = attempts,
                lastError = error, nextAttemptAtMs = nowMs + delay)
        }
    }

    /** Tillstånd efter verifierad uppladdning. */
    fun afterSuccess(item: QueueItem, nowMs: Long): QueueItem =
        item.copy(status = CloudStatus.UPLOADED, lastError = null,
            uploadedAtMs = nowMs, nextAttemptAtMs = 0L)

    /**
     * Verifiering efter uppladdning: serverns storlek och SHA-256
     * (ur metadata) måste stämma med lokala värden. Saknas serverns
     * hash räcker storleken, men då sägs det i statusen via
     * [Verification.SIZE_ONLY] – aldrig falskt "verifierat".
     */
    enum class Verification { FULL, SIZE_ONLY, MISMATCH }

    fun verify(
        localSize: Long, localSha256: String,
        remoteSize: Long?, remoteSha256: String?,
    ): Verification {
        if (remoteSize == null || remoteSize != localSize) return Verification.MISMATCH
        if (remoteSha256.isNullOrBlank()) return Verification.SIZE_ONLY
        return if (remoteSha256.equals(localSha256, ignoreCase = true)) {
            Verification.FULL
        } else Verification.MISMATCH
    }

    /** Klipp vars retention gått ut och ska raderas ur molnet. */
    fun expiredItems(items: List<QueueItem>, nowMs: Long): List<QueueItem> =
        items.filter { it.status == CloudStatus.UPLOADED && it.isExpired(nowMs) }

    /** Statusmärkning i filmlistan (svensk källa, översätts via tr). */
    fun badgeKey(item: QueueItem?): String? = when (item?.status) {
        null -> null
        CloudStatus.UPLOADED -> "☁ uppladdat"
        CloudStatus.UPLOADING -> "☁ laddar upp…"
        CloudStatus.QUEUED -> "☁ väntar på uppladdning"
        CloudStatus.FAILED -> "☁ uppladdning misslyckades"
    }

    // ---- Persistens: en rad per köpost, |-separerad med %-escapes ----

    private fun esc(s: String): String = s
        .replace("%", "%25").replace("|", "%7C")
        .replace("\n", "%0A").replace("\r", "%0D")

    private fun unesc(s: String): String = s
        .replace("%0D", "\r").replace("%0A", "\n")
        .replace("%7C", "|").replace("%25", "%")

    fun encodeQueue(items: List<QueueItem>): String = items.joinToString("\n") { i ->
        listOf(
            esc(i.id), esc(i.sourceUri), esc(i.fileName), esc(i.mimeType),
            i.sizeBytes.toString(), esc(i.sha256), esc(i.objectPath),
            i.status.name, i.attempts.toString(), esc(i.lastError ?: ""),
            i.enqueuedAtMs.toString(), i.uploadedAtMs.toString(),
            i.nextAttemptAtMs.toString(),
        ).joinToString("|")
    }

    /** Trasiga rader hoppas över – kön kraschar aldrig appen. */
    fun decodeQueue(text: String?): List<QueueItem> {
        if (text.isNullOrBlank()) return emptyList()
        return text.lineSequence().mapNotNull { line ->
            val f = line.split("|")
            if (f.size < 13) return@mapNotNull null
            runCatching {
                QueueItem(
                    id = unesc(f[0]), sourceUri = unesc(f[1]),
                    fileName = unesc(f[2]), mimeType = unesc(f[3]),
                    sizeBytes = f[4].toLong(), sha256 = unesc(f[5]),
                    objectPath = unesc(f[6]),
                    status = CloudStatus.valueOf(f[7]),
                    attempts = f[8].toInt(),
                    lastError = unesc(f[9]).ifBlank { null },
                    enqueuedAtMs = f[10].toLong(),
                    uploadedAtMs = f[11].toLong(),
                    nextAttemptAtMs = f[12].toLong(),
                )
            }.getOrNull()
        }.toList()
    }

    /** Lägger till i kön utan dubbletter (samma id = redan köad/uppladdad). */
    fun enqueue(items: List<QueueItem>, item: QueueItem): List<QueueItem> =
        if (items.any { it.id == item.id }) items else items + item

    /** Giltig server-URL? Kräver https och supabase-domän eller egen https. */
    fun isValidServerUrl(url: String): Boolean {
        val u = url.trim().trimEnd('/')
        return u.startsWith("https://") && u.length > "https://".length + 3 &&
            !u.contains(' ') && u.contains('.')
    }

    /** Normaliserar server-URL (trim, ingen avslutande slash). */
    fun normalizeServerUrl(url: String): String = url.trim().trimEnd('/')

    /** Enkel e-postkontroll för inloggningsformuläret. */
    fun isValidEmail(email: String): Boolean {
        val e = email.trim()
        val at = e.indexOf('@')
        return at > 0 && e.indexOf('.', at) > at + 1 && !e.contains(' ')
    }
}

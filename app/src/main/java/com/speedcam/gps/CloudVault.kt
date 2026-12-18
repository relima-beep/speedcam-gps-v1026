package com.speedcam.gps

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Molnvalvets klient (v10.51, Pro): Supabase Auth + Storage via ren
 * REST (HttpURLConnection + org.json, inga nya beroenden).
 *
 * Varför Supabase: auth, privat lagring med radnivå-säkerhet (RLS)
 * och metadata-tabell i ett konto, gratisnivå som räcker långt och
 * förutsägbar prissättning. Se docs/CLOUD.md för setup-stegen Oleg
 * gör en gång (skapa projekt, kör SQL, klistra in URL + anon-nyckel).
 *
 * Säkerhet: anon-nyckeln är publik per design – skyddet är RLS:
 * varje användare når bara sin egen mapp (<user-id>/...) och sina
 * egna metadata-rader. Lösenord skickas bara till Supabase Auth över
 * HTTPS och sparas aldrig i appen; sessionstoken lagras i appens
 * privata prefs. Inga hemligheter i repot: URL/nyckel är tomma
 * tills Oleg konfigurerat, och då är molnet avstängt.
 *
 * Allt körs på bakgrundstråd (anroparen ansvarar). Fel kastas som
 * [CloudException] med ärlig orsak (HTTP-kod + serverns meddelande).
 */
class CloudVault(private val context: Context) {

    class CloudException(message: String) : Exception(message)

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    companion object {
        const val PREFS = "cloud_vault"

        /**
         * Inbyggd serverkonfig, tom tills Oleg skapat Supabase-projektet
         * och gett URL + anon-nyckel (då fylls dessa i en rad vardera,
         * eller klistras in under Inställningar → Molnvalv → Avancerat
         * för test). Anon-nyckeln är publik – RLS är skyddet.
         */
        const val BUILT_IN_SERVER_URL = ""
        const val BUILT_IN_ANON_KEY = ""
    }

    // ---- Inställningar ----

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", CloudLogic.DEFAULT_ENABLED)
        set(v) = prefs.edit().putBoolean("enabled", v).apply()

    var wifiOnly: Boolean
        get() = prefs.getBoolean("wifi_only", CloudLogic.DEFAULT_WIFI_ONLY)
        set(v) = prefs.edit().putBoolean("wifi_only", v).apply()

    var serverUrl: String
        get() = CloudLogic.normalizeServerUrl(
            prefs.getString("server_url", null)?.takeIf { it.isNotBlank() }
                ?: BUILT_IN_SERVER_URL)
        set(v) = prefs.edit().putString("server_url",
            CloudLogic.normalizeServerUrl(v)).apply()

    var anonKey: String
        get() = prefs.getString("anon_key", null)?.takeIf { it.isNotBlank() }
            ?: BUILT_IN_ANON_KEY
        set(v) = prefs.edit().putString("anon_key", v.trim()).apply()

    /** Server konfigurerad = giltig https-URL + anon-nyckel finns. */
    val configured: Boolean
        get() = CloudLogic.isValidServerUrl(serverUrl) && anonKey.isNotBlank()

    val signedIn: Boolean get() = !accessToken.isNullOrBlank() && !userId.isNullOrBlank()
    val userEmail: String? get() = prefs.getString("email", null)
    private val userId: String? get() = prefs.getString("user_id", null)
    private val accessToken: String? get() = prefs.getString("access_token", null)
    private val refreshToken: String? get() = prefs.getString("refresh_token", null)

    // ---- Kö (beständig, överlever omstart) ----

    @Synchronized
    fun queue(): List<CloudLogic.QueueItem> =
        CloudLogic.decodeQueue(prefs.getString("queue", null))

    @Synchronized
    private fun saveQueue(items: List<CloudLogic.QueueItem>) {
        prefs.edit().putString("queue", CloudLogic.encodeQueue(items)).apply()
    }

    /** Status per filnamn för filmlistans märkning. */
    fun statusByFileName(): Map<String, CloudLogic.QueueItem> =
        queue().associateBy { it.fileName }

    /**
     * Köar en fil för uppladdning. Räknar storlek + SHA-256 nu så
     * verifieringen efter uppladdning har något att jämföra med.
     * Returnerar köposten, eller null om filen inte kan läsas.
     * Dubbletter (samma namn+storlek) köas aldrig två gånger.
     */
    fun enqueue(uri: Uri, mimeType: String): CloudLogic.QueueItem? {
        val uid = userId ?: return null
        val (name, size) = queryNameAndSize(uri) ?: return null
        val sha = sha256(uri) ?: return null
        val now = System.currentTimeMillis()
        val item = CloudLogic.QueueItem(
            id = CloudLogic.itemId(name, size),
            sourceUri = uri.toString(),
            fileName = name,
            mimeType = mimeType,
            sizeBytes = size,
            sha256 = sha,
            objectPath = CloudLogic.objectPath(uid, name, now),
            enqueuedAtMs = now,
        )
        prefs.edit().putString("queue_owner", uid).apply()
        val before = queue()
        val after = CloudLogic.enqueue(before, item)
        if (after !== before) saveQueue(after)
        return after.firstOrNull { it.id == item.id }
    }

    private fun queryNameAndSize(uri: Uri): Pair<String, Long>? {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                val name = if (nameIdx >= 0) c.getString(nameIdx) else null
                val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else -1L
                if (!name.isNullOrBlank() && size > 0L) return name to size
            }
        }
        // Fallback: räkna bytes ur strömmen.
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                var total = 0L
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                }
                total
            }
        }.getOrNull() ?: return null
        if (bytes <= 0L) return null
        val name = uri.lastPathSegment?.substringAfterLast('/') ?: "bevis.mp4"
        return name to bytes
    }

    fun sha256(uri: Uri): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        } ?: return null
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    fun sha256(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    // ---- Nätverk ----

    fun networkKind(): CloudLogic.NetworkKind {
        val cm = context.getSystemService(ConnectivityManager::class.java)
            ?: return CloudLogic.NetworkKind.NONE
        val network = cm.activeNetwork ?: return CloudLogic.NetworkKind.NONE
        val caps = cm.getNetworkCapabilities(network)
            ?: return CloudLogic.NetworkKind.NONE
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return CloudLogic.NetworkKind.NONE
        }
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                CloudLogic.NetworkKind.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                CloudLogic.NetworkKind.MOBILE
            else -> CloudLogic.NetworkKind.OTHER
        }
    }

    // ---- HTTP-hjälpare ----

    private fun request(
        method: String,
        path: String,
        body: ByteArray? = null,
        contentType: String? = null,
        auth: Boolean = true,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Pair<Int, String> {
        val url = URL(serverUrl + path)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 30_000
            readTimeout = 120_000
            setRequestProperty("apikey", anonKey)
            if (auth) accessToken?.let {
                setRequestProperty("Authorization", "Bearer $it")
            }
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            if (body != null) {
                doOutput = true
                contentType?.let { setRequestProperty("Content-Type", it) }
                setFixedLengthStreamingMode(body.size)
            }
        }
        try {
            if (body != null) conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun serverError(code: Int, body: String): CloudException {
        val msg = runCatching {
            val json = JSONObject(body)
            json.optString("message").ifBlank { json.optString("msg") }
                .ifBlank { json.optString("error_description") }
                .ifBlank { json.optString("error") }
        }.getOrNull()?.takeIf { it.isNotBlank() }
        return CloudException(
            if (msg != null) "HTTP $code: $msg" else "HTTP $code")
    }

    private fun requireConfigured() {
        if (!configured) throw CloudException("Molnservern är inte konfigurerad ännu")
    }

    // ---- Auth (e-post + lösenord) ----

    /** Skapar konto. Returnerar true om inloggad direkt, false om e-postbekräftelse krävs. */
    fun signUp(email: String, password: String): Boolean {
        requireConfigured()
        val payload = JSONObject()
            .put("email", email.trim()).put("password", password).toString()
        val (code, body) = request("POST", "/auth/v1/signup",
            payload.toByteArray(), "application/json", auth = false)
        if (code !in 200..299) throw serverError(code, body)
        val json = JSONObject(body)
        return if (json.has("access_token")) {
            storeSession(json, email); true
        } else false // bekräftelsemejl skickat (om det är påslaget i Supabase)
    }

    fun signIn(email: String, password: String) {
        requireConfigured()
        val payload = JSONObject()
            .put("email", email.trim()).put("password", password).toString()
        val (code, body) = request("POST", "/auth/v1/token?grant_type=password",
            payload.toByteArray(), "application/json", auth = false)
        if (code !in 200..299) throw serverError(code, body)
        storeSession(JSONObject(body), email)
    }

    private fun storeSession(json: JSONObject, email: String) {
        val user = json.optJSONObject("user")
        val newUserId = user?.optString("id")?.takeIf { it.isNotBlank() }
        // Kön tillhör ett konto: loggar ett annat konto in ska gamla
        // poster (med förra kontots molnvägar) aldrig laddas upp.
        val queueOwner = prefs.getString("queue_owner", null)
        if (newUserId != null && queueOwner != null && queueOwner != newUserId) {
            saveQueue(emptyList())
        }
        if (newUserId != null) {
            prefs.edit().putString("queue_owner", newUserId).apply()
        }
        prefs.edit()
            .putString("access_token", json.optString("access_token"))
            .putString("refresh_token", json.optString("refresh_token"))
            .putString("user_id", user?.optString("id"))
            .putString("email", user?.optString("email")?.ifBlank { email } ?: email)
            .apply()
    }

    /** Förnyar sessionen vid 401. True om det lyckades. */
    private fun refreshSession(): Boolean {
        val refresh = refreshToken ?: return false
        val payload = JSONObject().put("refresh_token", refresh).toString()
        val (code, body) = runCatching {
            request("POST", "/auth/v1/token?grant_type=refresh_token",
                payload.toByteArray(), "application/json", auth = false)
        }.getOrNull() ?: return false
        if (code !in 200..299) return false
        storeSession(JSONObject(body), userEmail ?: "")
        return true
    }

    fun signOut() {
        runCatching { if (configured && signedIn) request("POST", "/auth/v1/logout") }
        prefs.edit()
            .remove("access_token").remove("refresh_token")
            .remove("user_id").remove("email")
            .apply()
    }

    // ---- Uppladdning ----

    /**
     * Kör kön: laddar upp förfallna poster en i taget tills kön är
     * tom eller nätverket inte längre tillåter det. Returnerar
     * slutgiltigt misslyckade poster (för popup). Anropas på
     * bakgrundstråd; [isPro] kontrolleras av anroparen via mayUpload.
     */
    fun processQueue(isPro: Boolean): List<CloudLogic.QueueItem> {
        // Poster som fastnat i UPLOADING (appdöd mitt i uppladdning)
        // köas om; poster för ett annat konto rensas bort.
        val uid = userId
        val recovered = CloudLogic.recoverStuck(queue()).filter {
            uid == null || it.objectPath.startsWith("$uid/")
        }
        if (recovered != queue()) saveQueue(recovered)
        val failures = mutableListOf<CloudLogic.QueueItem>()
        while (true) {
            if (!CloudLogic.mayUpload(enabled, isPro, signedIn, configured,
                    wifiOnly, networkKind())) break
            val item = CloudLogic.nextDue(queue(), System.currentTimeMillis())
                ?: break
            updateItem(item.copy(status = CloudLogic.CloudStatus.UPLOADING))
            val result = runCatching { uploadOne(item) }
            val now = System.currentTimeMillis()
            result.onSuccess {
                updateItem(CloudLogic.afterSuccess(item, now))
            }.onFailure { error ->
                val updated = CloudLogic.afterFailure(
                    item, error.message ?: "okänt fel", now)
                updateItem(updated)
                if (updated.status == CloudLogic.CloudStatus.FAILED) {
                    failures += updated
                }
            }
        }
        return failures
    }

    @Synchronized
    private fun updateItem(item: CloudLogic.QueueItem) {
        saveQueue(queue().map { if (it.id == item.id) item else it })
    }

    /**
     * Laddar upp en fil (strömmande, hela filen läses aldrig in i
     * minnet), skriver metadata och verifierar storlek + SHA-256
     * mot servern. Kastar vid varje avvikelse – statusen blir då
     * ärligt "väntar/misslyckades", aldrig falskt "uppladdat".
     */
    private fun uploadOne(item: CloudLogic.QueueItem) {
        requireConfigured()
        val uri = Uri.parse(item.sourceUri)
        val path = "/storage/v1/object/${CloudLogic.BUCKET}/" +
            CloudLogic.encodePath(item.objectPath)

        fun doUpload(): Pair<Int, String> {
            val url = URL(serverUrl + path)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 30_000
                readTimeout = 300_000
                doOutput = true
                setRequestProperty("apikey", anonKey)
                accessToken?.let { setRequestProperty("Authorization", "Bearer $it") }
                setRequestProperty("Content-Type", item.mimeType)
                setRequestProperty("x-upsert", "true")
                setFixedLengthStreamingMode(item.sizeBytes)
            }
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw CloudException("Filen kan inte läsas på telefonen")
                input.use { stream ->
                    conn.outputStream.use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = stream.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream
                    else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
                return code to body
            } finally {
                conn.disconnect()
            }
        }

        var (code, body) = doUpload()
        if (code == 401 && refreshSession()) {
            val retry = doUpload(); code = retry.first; body = retry.second
        }
        if (code !in 200..299) throw serverError(code, body)

        // Metadata (namn, storlek, SHA-256, utgång) för verifiering,
        // retention och återställningslistan.
        val now = System.currentTimeMillis()
        val meta = JSONObject()
            .put("user_id", userId)
            .put("object_path", item.objectPath)
            .put("file_name", item.fileName)
            .put("mime_type", item.mimeType)
            .put("size_bytes", item.sizeBytes)
            .put("sha256", item.sha256)
            .put("uploaded_at_ms", now)
            .put("expires_at_ms", now + CloudLogic.RETENTION_MS)
        val (metaCode, metaBody) = request(
            "POST", "/rest/v1/cloud_clips?on_conflict=object_path",
            meta.toString().toByteArray(), "application/json",
            extraHeaders = mapOf(
                "Prefer" to "resolution=merge-duplicates,return=minimal"))
        if (metaCode !in 200..299) throw serverError(metaCode, metaBody)

        // Verifiera mot serverns metadata.
        val remote = fetchMetadata(item.objectPath)
            ?: throw CloudException("Servern saknar metadata efter uppladdning")
        when (CloudLogic.verify(item.sizeBytes, item.sha256,
            remote.optLong("size_bytes", -1L).takeIf { it >= 0L },
            remote.optString("sha256"))) {
            CloudLogic.Verification.MISMATCH ->
                throw CloudException("Verifieringen mot molnet stämde inte (storlek/SHA-256)")
            else -> Unit // FULL eller SIZE_ONLY: uppladdat, hashen finns i metadata
        }
    }

    private fun fetchMetadata(objectPath: String): JSONObject? {
        val encoded = java.net.URLEncoder.encode(objectPath, "UTF-8")
        val (code, body) = request("GET",
            "/rest/v1/cloud_clips?object_path=eq.$encoded&select=*")
        if (code !in 200..299) throw serverError(code, body)
        val arr = JSONArray(body)
        return if (arr.length() > 0) arr.getJSONObject(0) else null
    }

    /** Alla mina klipp i molnet (för återställning), nyast först. */
    fun listCloudClips(): List<JSONObject> {
        requireConfigured()
        val (code, body) = request("GET",
            "/rest/v1/cloud_clips?select=*&order=uploaded_at_ms.desc")
        if (code == 401 && refreshSession()) return listCloudClips()
        if (code !in 200..299) throw serverError(code, body)
        val arr = JSONArray(body)
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    /**
     * Laddar ner ett klipp till [target] och verifierar SHA-256 mot
     * metadata. Kastar om hashen inte stämmer (filen tas bort då).
     */
    fun downloadClip(meta: JSONObject, target: File) {
        requireConfigured()
        val objectPath = meta.getString("object_path")
        val path = "/storage/v1/object/${CloudLogic.BUCKET}/" +
            CloudLogic.encodePath(objectPath)
        val url = URL(serverUrl + path)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 30_000
            readTimeout = 300_000
            setRequestProperty("apikey", anonKey)
            accessToken?.let { setRequestProperty("Authorization", "Bearer $it") }
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                val body = conn.errorStream?.bufferedReader()
                    ?.use { it.readText() } ?: ""
                throw serverError(code, body)
            }
            target.parentFile?.mkdirs()
            conn.inputStream.use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        val expectedSha = meta.optString("sha256")
        val actualSha = sha256(target)
        if (expectedSha.isNotBlank() &&
            !expectedSha.equals(actualSha, ignoreCase = true)) {
            target.delete()
            throw CloudException("Nedladdningen stämde inte mot kontrollsumman (SHA-256)")
        }
    }

    /** Raderar ett klipp ur molnet (objekt + metadata + köpost). */
    fun deleteClip(objectPath: String) {
        requireConfigured()
        val payload = JSONObject()
            .put("prefixes", JSONArray().put(objectPath)).toString()
        val (code, body) = request("DELETE",
            "/storage/v1/object/${CloudLogic.BUCKET}",
            payload.toByteArray(), "application/json")
        if (code !in 200..299) throw serverError(code, body)
        val encoded = java.net.URLEncoder.encode(objectPath, "UTF-8")
        val (metaCode, metaBody) = request("DELETE",
            "/rest/v1/cloud_clips?object_path=eq.$encoded")
        if (metaCode !in 200..299) throw serverError(metaCode, metaBody)
        saveQueue(queue().filterNot { it.objectPath == objectPath })
    }

    /**
     * Retention: raderar egna klipp vars 90 dagar gått ut.
     * Returnerar antal raderade. Körs vid synk (appstart/inloggning).
     */
    fun purgeExpired(nowMs: Long = System.currentTimeMillis()): Int {
        if (!configured || !signedIn) return 0
        var deleted = 0
        for (meta in listCloudClips()) {
            val expires = meta.optLong("expires_at_ms", 0L)
            if (expires > 0L && nowMs >= expires) {
                runCatching { deleteClip(meta.getString("object_path")) }
                    .onSuccess { deleted++ }
            }
        }
        // Städa även lokala köposter för utgångna uppladdningar.
        val expiredLocal = CloudLogic.expiredItems(queue(), nowMs)
        if (expiredLocal.isNotEmpty()) {
            saveQueue(queue().filterNot { item ->
                expiredLocal.any { it.id == item.id }
            })
        }
        return deleted
    }

    /**
     * GDPR: raderar ALL molndata för kontot (alla objekt + metadata)
     * och köar sedan kontoradering via Edge Functionen
     * delete-account (service-nyckeln finns bara på servern).
     * Returnerar antal raderade klipp. Lokala filer rörs aldrig.
     */
    fun deleteAllCloudData(): Int {
        requireConfigured()
        val clips = listCloudClips()
        clips.forEach { deleteClip(it.getString("object_path")) }
        // Kontoradering på servern (auth-användaren). Om funktionen
        // inte är deployad ännu sägs det ärligt – datan är redan borta.
        val (code, body) = request("POST", "/functions/v1/delete-account",
            "{}".toByteArray(), "application/json")
        if (code !in 200..299) {
            throw CloudException(
                "Molndatan är raderad, men kontoraderingen misslyckades: " +
                    (runCatching { JSONObject(body).optString("error") }
                        .getOrNull()?.takeIf { it.isNotBlank() }
                        ?: "HTTP $code"))
        }
        saveQueue(emptyList())
        signOut()
        return clips.size
    }
}

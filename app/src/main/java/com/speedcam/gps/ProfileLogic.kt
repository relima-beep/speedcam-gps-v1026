package com.speedcam.gps

/**
 * Profiler och första-start-guide (v10.37).
 *
 * En profil sparar användarens inställningar (kamera/lins, kvalitet,
 * buffert, autostart, parkering, fartkameror, fokus, stabilisering,
 * HUD m.m.) så man kan växla mellan t.ex. Bil, Motorcykel och
 * Parkering med ett tryck. Språk och Pro/testupplåsning är globala
 * och ingår aldrig i en profil.
 *
 * Den här filen är ren logik utan Android-beroenden: serialisering,
 * migrering, förvalda profiler och onboarding-beslut testas i
 * enhetstester. Själva läsningen/skrivningen mot SharedPreferences
 * görs i MainActivity.
 */

/** En användarprofil: namn + inställningar som typade strängvärden. */
data class UserProfile(
    val id: String,
    val name: String,
    /** Nyckel "fil:nyckel" -> "b:true" / "i:3" / "s:fhd". */
    val settings: Map<String, String> = emptyMap(),
)

object ProfileLogic {
    /** Inställningsfiler (SharedPreferences-namn) som ingår i profiler. */
    val PROFILE_FILES = listOf(
        SettingsLogic.PREFS_NAME, "speedcam_camera", "recording_stabilizer", "live_settings",
    )

    /**
     * Nycklar per fil som sparas i profilen. Allt annat (t.ex.
     * pro_test_unlock, segmentindex, HUD-exportfel) är globalt eller
     * tillstånd, aldrig profilinställning.
     */
    val PROFILE_KEYS: Map<String, Set<String>> = mapOf(
        SettingsLogic.PREFS_NAME to setOf(
            SettingsLogic.KEY_KEEP_ORIGINAL, SettingsLogic.KEY_BURN_HUD,
            SettingsLogic.KEY_USE_HEVC, SettingsLogic.KEY_RECORDING_QUALITY,
            SettingsLogic.KEY_SEGMENT_MINUTES, SettingsLogic.KEY_LOOP_LIMIT_GB,
            SettingsLogic.KEY_SPEED_WARNING, SettingsLogic.KEY_AUTOSTART_DRIVE,
            SettingsLogic.KEY_AUTOSTART_CHARGE, SettingsLogic.KEY_PARKING_MODE,
            SettingsLogic.KEY_CAMERA_WARNING,
            "buffer_mode", "buffer_minutes", "stabilization_mode", "lens_mode",
            "quality_level", "focus_mode", "dual_enabled",
        ),
        "speedcam_camera" to setOf("camera_id", "lens_facing", "is_physical"),
        "recording_stabilizer" to setOf("strength"),
        "live_settings" to setOf("platform", "url"),
    )

    /** Globala nycklar som aldrig får hamna i en profil. */
    val GLOBAL_KEYS = setOf("pro_test_unlock", "language", "onboarding_done")

    /** Sant om "fil:nyckel" är en profilinställning. */
    fun isProfileKey(fileKey: String): Boolean {
        val file = fileKey.substringBefore(':', "")
        val key = fileKey.substringAfter(':', "")
        return key !in GLOBAL_KEYS && PROFILE_KEYS[file]?.contains(key) == true
    }

    /** Behåller bara profilnycklar (globala val följer aldrig med). */
    fun filterProfileSettings(settings: Map<String, String>): Map<String, String> =
        settings.filterKeys { isProfileKey(it) }

    /** Typat värde -> sträng: Boolean "b:true", Int "i:3", String "s:fhd". */
    fun encodeValue(value: Any?): String? = when (value) {
        is Boolean -> "b:$value"
        is Int -> "i:$value"
        is Long -> "i:$value"
        is String -> "s:$value"
        else -> null
    }

    /** Sträng -> typat värde; okänd/trasig typ ger null. */
    fun decodeValue(raw: String): Any? = when {
        raw.startsWith("b:") -> raw.substring(2).toBooleanStrictOrNull()
        raw.startsWith("i:") -> raw.substring(2).toIntOrNull()
        raw.startsWith("s:") -> raw.substring(2)
        else -> null
    }

    // ---- Serialisering (enkel, testbar, utan JSON-beroende) ----

    private fun escape(raw: String): String = raw
        .replace("%", "%25").replace("|", "%7C").replace("\n", "%0A")
        .replace("=", "%3D").replace(";", "%3B")

    private fun unescape(raw: String): String = raw
        .replace("%3B", ";").replace("%3D", "=").replace("%0A", "\n")
        .replace("%7C", "|").replace("%25", "%")

    fun encodeSettings(settings: Map<String, String>): String =
        filterProfileSettings(settings).entries.sortedBy { it.key }
            .joinToString(";") { "${escape(it.key)}=${escape(it.value)}" }

    fun decodeSettings(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.split(';').mapNotNull { part ->
            val key = unescape(part.substringBefore('=', ""))
            val value = unescape(part.substringAfter('=', ""))
            if (key.isEmpty() || value.isEmpty() || !isProfileKey(key)) null
            else key to value
        }.toMap()
    }

    fun encodeProfiles(profiles: List<UserProfile>): String =
        profiles.joinToString("\n") { profile ->
            "${escape(profile.id)}|${escape(profile.name)}|${encodeSettings(profile.settings)}"
        }

    fun decodeProfiles(raw: String?): List<UserProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split('\n').mapNotNull { line ->
            val parts = line.split('|')
            if (parts.size < 2) return@mapNotNull null
            val id = unescape(parts[0]).trim()
            val name = unescape(parts[1]).trim()
            if (id.isEmpty() || name.isEmpty()) null
            else UserProfile(id, name, decodeSettings(parts.getOrNull(2)))
        }.distinctBy { it.id }
    }

    // ---- Namn ----

    fun sanitizeName(raw: String?): String =
        raw.orEmpty().replace(Regex("\\s+"), " ").trim().take(40)

    /** Sant om namnet redan används av en annan profil (skiftlägesokänsligt). */
    fun nameTaken(profiles: List<UserProfile>, name: String, exceptId: String? = null): Boolean =
        profiles.any { it.id != exceptId && it.name.equals(name.trim(), ignoreCase = true) }

    /** Nytt unikt id utifrån befintliga ("p1", "p2", …). */
    fun nextId(profiles: List<UserProfile>): String {
        val used = profiles.map { it.id }.toSet()
        var n = profiles.size + 1
        while ("p$n" in used) n++
        return "p$n"
    }

    // ---- Förvalda profiler ----

    private fun settings(vararg pairs: Pair<String, Any>): Map<String, String> =
        pairs.mapNotNull { (key, value) -> encodeValue(value)?.let { key to it } }.toMap()

    /**
     * Förslag som skapas första gången: Bil (rimliga standardval),
     * Motorcykel (buffert + stabilisering + mittfokus) och Parkering
     * (parkeringsvakt + autostart vid laddning). Namnen översätts i
     * UI:t vid skapandet; sparade namn ändras inte av språkbyte.
     */
    fun presetProfiles(names: Triple<String, String, String>): List<UserProfile> = listOf(
        UserProfile(
            "preset_car", names.first,
            settings(
                "${SettingsLogic.PREFS_NAME}:buffer_mode" to true,
                "${SettingsLogic.PREFS_NAME}:buffer_minutes" to 2,
                "${SettingsLogic.PREFS_NAME}:${SettingsLogic.KEY_SEGMENT_MINUTES}" to 3,
                "${SettingsLogic.PREFS_NAME}:${SettingsLogic.KEY_CAMERA_WARNING}" to true,
                "${SettingsLogic.PREFS_NAME}:${SettingsLogic.KEY_SPEED_WARNING}" to true,
                "${SettingsLogic.PREFS_NAME}:quality_level" to 1,
                "${SettingsLogic.PREFS_NAME}:lens_mode" to 0,
                "${SettingsLogic.PREFS_NAME}:focus_mode" to 0,
                "${SettingsLogic.PREFS_NAME}:stabilization_mode" to 2,
                "${SettingsLogic.PREFS_NAME}:dual_enabled" to true,
            ),
        ),
        UserProfile(
            "preset_motorcycle", names.second,
            settings(
                "${SettingsLogic.PREFS_NAME}:buffer_mode" to true,
                "${SettingsLogic.PREFS_NAME}:buffer_minutes" to 2,
                "${SettingsLogic.PREFS_NAME}:${SettingsLogic.KEY_SEGMENT_MINUTES}" to 3,
                "${SettingsLogic.PREFS_NAME}:${SettingsLogic.KEY_CAMERA_WARNING}" to true,
                "${SettingsLogic.PREFS_NAME}:${SettingsLogic.KEY_SPEED_WARNING}" to true,
                "${SettingsLogic.PREFS_NAME}:quality_level" to 1,
                "${SettingsLogic.PREFS_NAME}:lens_mode" to 2,
                "${SettingsLogic.PREFS_NAME}:focus_mode" to 0,
                "${SettingsLogic.PREFS_NAME}:stabilization_mode" to 2,
                "${SettingsLogic.PREFS_NAME}:dual_enabled" to false,
            ),
        ),
        UserProfile(
            "preset_parking", names.third,
            settings(
                "${SettingsLogic.PREFS_NAME}:buffer_mode" to true,
                "${SettingsLogic.PREFS_NAME}:buffer_minutes" to 2,
                "${SettingsLogic.PREFS_NAME}:${SettingsLogic.KEY_PARKING_MODE}" to true,
                "${SettingsLogic.PREFS_NAME}:${SettingsLogic.KEY_AUTOSTART_CHARGE}" to true,
                "${SettingsLogic.PREFS_NAME}:${SettingsLogic.KEY_CAMERA_WARNING}" to false,
                "${SettingsLogic.PREFS_NAME}:quality_level" to 1,
                "${SettingsLogic.PREFS_NAME}:lens_mode" to 0,
                "${SettingsLogic.PREFS_NAME}:focus_mode" to 0,
                "${SettingsLogic.PREFS_NAME}:stabilization_mode" to 1,
                "${SettingsLogic.PREFS_NAME}:dual_enabled" to true,
            ),
        ),
    )

    /**
     * Migrering: befintliga inställningar blir en aktiv standardprofil
     * utan att något tappas, plus förvalda förslag. Finns redan
     * profiler behålls de exakt som de är.
     */
    fun ensureProfiles(
        existingRaw: String?,
        activeId: String?,
        currentSettings: Map<String, String>,
        standardName: String,
        presetNames: Triple<String, String, String>,
    ): Pair<List<UserProfile>, String> {
        val existing = decodeProfiles(existingRaw)
        if (existing.isNotEmpty()) {
            val active = existing.firstOrNull { it.id == activeId } ?: existing.first()
            return existing to active.id
        }
        val standard = UserProfile(
            "standard", sanitizeName(standardName).ifEmpty { "Standard" },
            filterProfileSettings(currentSettings),
        )
        val presets = presetProfiles(presetNames)
            .filter { preset -> !nameTaken(listOf(standard), preset.name) }
        return (listOf(standard) + presets) to standard.id
    }

    /**
     * Profilbyte: spara nuvarande inställningar i den gamla profilen
     * och returnera den nya profilens inställningar att tillämpa.
     * Globala val (språk/Pro) rörs aldrig.
     */
    fun switchProfile(
        profiles: List<UserProfile>,
        fromId: String,
        toId: String,
        currentSettings: Map<String, String>,
    ): Pair<List<UserProfile>, Map<String, String>> {
        val updated = profiles.map { profile ->
            if (profile.id == fromId) {
                profile.copy(settings = filterProfileSettings(currentSettings))
            } else profile
        }
        val target = updated.firstOrNull { it.id == toId }
            ?: return updated to filterProfileSettings(currentSettings)
        return updated to target.settings
    }
}

/** Första-start-guiden (onboarding): beslut utan Android-beroenden. */
object OnboardingLogic {
    const val STEP_LANGUAGE = 0
    const val STEP_PROFILE = 1
    const val STEP_SETTINGS = 2
    const val STEP_DONE = 3
    const val LAST_STEP = STEP_DONE

    /**
     * Guiden visas bara vid verklig nyinstallation: aldrig slutförd
     * och inga befintliga appdata. Uppgradering (Oleg) har data och
     * tvingas därför aldrig genom guiden.
     */
    fun shouldShow(onboardingDone: Boolean, hasExistingData: Boolean): Boolean =
        !onboardingDone && !hasExistingData

    fun nextStep(step: Int): Int = (step + 1).coerceAtMost(LAST_STEP)
    fun previousStep(step: Int): Int = (step - 1).coerceAtLeast(STEP_LANGUAGE)
    fun isLastStep(step: Int): Boolean = step >= LAST_STEP

    /**
     * Räknas som befintliga användardata (uppgradering) inför guiden
     * (v10.38). Billing-cachen (pro_entitlement) ingår medvetet INTE:
     * den skrivs vid varje start även utan köp, så en nyinstallation
     * som avbröts mitt i guiden (rotation, processdöd) räknades som
     * uppgradering och guiden försvann för alltid.
     */
    fun hasExistingData(
        hasVideoSettings: Boolean,
        hasCameraSettings: Boolean,
        hasSegmentIndex: Boolean,
    ): Boolean = hasVideoSettings || hasCameraSettings || hasSegmentIndex

    /** Guidens steg-3-val, staged tills användaren trycker Klart. */
    data class Settings(
        val lensMode: Int,
        val quality: Int,
        val bufferOn: Boolean,
        val bufferMinutes: Int,
        val autostartDrive: Boolean,
        val cameraWarning: Boolean,
        val speedWarning: Boolean,
    )

    /**
     * Steg 3:s förval ur den valda profilens sparade inställningar
     * (v10.38): profilen tillämpas inte i förväg, så "Hoppa över"
     * verkligen avbryter. Nycklar som saknas eller är trasiga i
     * profilen faller tillbaka på [fallback] (nuvarande inställningar).
     */
    fun settingsFromProfile(
        profileSettings: Map<String, String>,
        fallback: Settings,
    ): Settings {
        fun int(key: String, default: Int): Int =
            (ProfileLogic.decodeValue(
                profileSettings["${SettingsLogic.PREFS_NAME}:$key"] ?: "",
            ) as? Int) ?: default
        fun bool(key: String, default: Boolean): Boolean =
            (ProfileLogic.decodeValue(
                profileSettings["${SettingsLogic.PREFS_NAME}:$key"] ?: "",
            ) as? Boolean) ?: default
        return Settings(
            lensMode = int("lens_mode", fallback.lensMode),
            quality = int("quality_level", fallback.quality),
            bufferOn = bool("buffer_mode", fallback.bufferOn),
            bufferMinutes = int("buffer_minutes", fallback.bufferMinutes),
            autostartDrive = bool(
                SettingsLogic.KEY_AUTOSTART_DRIVE, fallback.autostartDrive),
            cameraWarning = bool(
                SettingsLogic.KEY_CAMERA_WARNING, fallback.cameraWarning),
            speedWarning = bool(
                SettingsLogic.KEY_SPEED_WARNING, fallback.speedWarning),
        )
    }
}

/**
 * När språk-/profilbyte och startguiden måste blockeras (v10.38).
 *
 * Ett byte binder om kameran (profil) eller återskapar aktiviteten
 * (språk/guide med språkbyte). Det får aldrig ske medan inspelning
 * pågår, medan front-/extralinsfilen fortfarande avslutas efter
 * huvudlinsens stopp, eller – för språk/guide – medan
 * parkeringsvakten är armerad eller en HUD-export pågår: vakten och
 * exportskyddet lever i aktivitetens minne och skulle tyst försvinna
 * vid recreate. Profilbyte med aktiv vakt är däremot tillåtet, men
 * vakten synkas mot nya profilen (se [guardActionAfterProfileApply]).
 */
object ChangeGuardLogic {
    enum class Block { NONE, RECORDING, FINALIZING, PARKING_GUARD, EXPORTING }

    /** Tillstånd som avgör om ett byte är säkert just nu. */
    data class State(
        val recording: Boolean,
        val sessionActive: Boolean,
        /** Frontfilen avslutas fortfarande efter huvudlinsens stopp. */
        val frontFinalizing: Boolean,
        /** Någon extralinsfil (Alla linser) avslutas fortfarande. */
        val extraFinalizing: Boolean,
        val parkingGuardActive: Boolean,
        val pendingExports: Int,
    )

    private fun recordingBlock(state: State): Block = when {
        state.recording || state.sessionActive -> Block.RECORDING
        state.frontFinalizing || state.extraFinalizing -> Block.FINALIZING
        else -> Block.NONE
    }

    /** Profilbyte binder om kameran: blockeras av inspelning/avslut. */
    fun profileSwitchBlock(state: State): Block = recordingBlock(state)

    /**
     * Radering av aktiv profil tillämpar nästa profil direkt och
     * blockeras som ett profilbyte; radering av inaktiv profil rör
     * varken kamera eller inställningar och är alltid tillåten.
     */
    fun deleteProfileBlock(isActive: Boolean, state: State): Block =
        if (isActive) recordingBlock(state) else Block.NONE

    /** Språkbyte återskapar aktiviteten: blockeras även av vakt/export. */
    fun languageSwitchBlock(state: State): Block {
        val recording = recordingBlock(state)
        if (recording != Block.NONE) return recording
        return when {
            state.parkingGuardActive -> Block.PARKING_GUARD
            state.pendingExports > 0 -> Block.EXPORTING
            else -> Block.NONE
        }
    }

    /** Startguiden kan byta både språk och profil: samma blockering. */
    fun onboardingBlock(state: State): Block = languageSwitchBlock(state)

    enum class GuardAction { KEEP, STOP_GUARD }

    /**
     * Vaktsynk vid profilbyte (v10.38): har nya profilen parkeringsläge
     * av och vakten är armerad utan inspelning ska vakten stängas av –
     * samma regel som när parkeringsläget stängs av i vaktinställningarna.
     * Annars förblir sensorn armerad, ett ryck startar parkeringsevent
     * trots att profilen säger av, och autostart blockeras av den
     * kvarglömda vakten. Profil med parkeringsläge på armerar inte
     * vakten direkt; auto-vakten efter stillastående sköter det.
     */
    fun guardActionAfterProfileApply(
        parkingModeEnabled: Boolean,
        parkingGuardActive: Boolean,
        recordingOrSession: Boolean,
    ): GuardAction =
        if (!parkingModeEnabled && parkingGuardActive && !recordingOrSession) {
            GuardAction.STOP_GUARD
        } else {
            GuardAction.KEEP
        }
}

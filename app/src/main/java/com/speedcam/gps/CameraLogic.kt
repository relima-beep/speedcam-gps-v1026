package com.speedcam.gps

/**
 * Ren, testbar kameralogik för v10.31-kamera: hårdvarustabilisering
 * (OIS + elektronisk videostabilisering), linsval (auto = bästa lins),
 * "alla linser samtidigt" via concurrent cameras och bildkvalitet.
 *
 * Ärligt om begränsningen: Android kan INTE smälta flera linser till en
 * enda bättre bild i realtid. "Alla linser" betyder att varje lins spelar
 * in parallellt till sin egen fil (när telefonen stöder kombinationen),
 * så man i efterhand kan välja vinkel – ultravid för överblick, huvudlins
 * för skärpa, tele för detaljer.
 */

/** Stabiliseringsläge valt av användaren. */
enum class StabilizationMode {
    OFF, HARDWARE, HARDWARE_DIGITAL;

    companion object {
        fun fromPref(value: Int): StabilizationMode =
            entries.getOrElse(value) { HARDWARE_DIGITAL }
    }
}

/** Hur linserna används. */
enum class LensMode {
    SELECTED, ALL, AUTO_BEST;

    companion object {
        fun fromPref(value: Int): LensMode = entries.getOrElse(value) { SELECTED }
    }
}

/** Bildkvalitet för inspelning. */
enum class RecordingQualityLevel {
    STANDARD, HIGH, MAX;

    companion object {
        fun fromPref(value: Int): RecordingQualityLevel =
            entries.getOrElse(value) { HIGH }
    }
}

/** Vad hårdvarustabiliseringen faktiskt blev för en lins. */
data class HardwareStabilization(
    val eisOn: Boolean,
    val oisOn: Boolean,
) {
    val anyOn: Boolean get() = eisOn || oisOn

    /** Kort svensk etikett för UI, t.ex. "OIS+EIS", "OIS", "EIS", "av". */
    val label: String
        get() = when {
            eisOn && oisOn -> "OIS+EIS"
            oisOn -> "OIS"
            eisOn -> "EIS"
            else -> "av"
        }
}

object StabilizationLogic {
    // CaptureRequest-konstanter som rena heltal, så logiken kan testas
    // utan Android: CONTROL_VIDEO_STABILIZATION_MODE_OFF/ON och
    // LENS_OPTICAL_STABILIZATION_MODE_OFF/ON.
    const val MODE_OFF = 0
    const val MODE_ON = 1

    /**
     * Beslutar hårdvarustabilisering utifrån användarens läge och linsens
     * stöd. OFF stänger båda; annars slås det på som linsen stöder.
     * Saknas stöd förblir det av – aldrig ett påstående om aktiv
     * stabilisering som telefonen inte levererar.
     */
    fun decide(
        mode: StabilizationMode,
        availableEisModes: Collection<Int>,
        availableOisModes: Collection<Int>,
    ): HardwareStabilization {
        if (mode == StabilizationMode.OFF) return HardwareStabilization(false, false)
        return HardwareStabilization(
            eisOn = MODE_ON in availableEisModes,
            oisOn = MODE_ON in availableOisModes,
        )
    }

    /**
     * Digital exportstabilisering används bara i läget
     * HARDWARE_DIGITAL. Är den digitala styrkan av där används ändå en
     * medelstyrka, så läget alltid betyder något. I övriga lägen är den
     * digitala exportstabiliseringen av (hårdvaran räcker / allt av).
     */
    fun digitalExportEnabled(mode: StabilizationMode): Boolean =
        mode == StabilizationMode.HARDWARE_DIGITAL
}

/** En lins sedd av den rena logiken (utan Android-typer). */
data class LensCandidate(
    val cameraId: String,
    val logicalCameraId: String,
    val isBack: Boolean,
    val physical: Boolean,
    val focalEquivalentMm: Float,
    val hasOis: Boolean,
    val hasEis: Boolean,
)

object LensLogic {
    /**
     * Poäng för "bästa inspelningslins": huvudlinsens brännvidd
     * (cirka 20–35 mm ekv.) väger tyngst, därefter OIS och EIS.
     * Ultravid/tele får lägre poäng eftersom de typiskt har mindre
     * sensor/sämre ljuskänslighet.
     */
    fun score(lens: LensCandidate): Int {
        var score = 0
        val mm = lens.focalEquivalentMm
        score += when {
            mm in 20f..35f -> 100
            mm in 16f..45f -> 60
            mm > 0f && mm < 16f -> 25
            mm > 45f -> 35
            else -> 40 // okänd brännvidd: neutralt
        }
        if (lens.hasOis) score += 30
        if (lens.hasEis) score += 15
        if (!lens.physical) score += 5 // logisk kamera är säkrast att binda
        return score
    }

    /** Bästa baklinsen för inspelning, eller null om ingen baklins finns. */
    fun bestBackLens(lenses: List<LensCandidate>): LensCandidate? =
        lenses.filter { it.isBack }
            .maxWithOrNull(compareBy<LensCandidate> { score(it) }.thenBy { it.cameraId })

    /**
     * Extralinser för "alla linser samtidigt": baklinser vars logiska
     * kamera kan köras samtidigt med huvudlinsens logiska kamera enligt
     * telefonens concurrent-kombinationer.
     *
     * Viktigt: fysiska underlinser under samma logiska kamera kan inte
     * bindas var för sig samtidigt – de delar logisk kamera. Därför
     * krävs olika logiska kameror i samma concurrent-kombination.
     * Returnerar tom lista när telefonen inte stöder det (fallback till
     * vald lins), aldrig en kombination som inte finns i listan.
     */
    fun extraLenses(
        main: LensCandidate,
        lenses: List<LensCandidate>,
        concurrentLogicalSets: List<Set<String>>,
        maxExtras: Int = 2,
    ): List<LensCandidate> {
        if (!main.isBack || maxExtras <= 0) return emptyList()
        val usableSets = concurrentLogicalSets.filter { main.logicalCameraId in it }
        if (usableSets.isEmpty()) return emptyList()
        // Största kombinationen ger flest linser samtidigt.
        val bestSet = usableSets.maxByOrNull { it.size } ?: return emptyList()
        val seenLogical = mutableSetOf(main.logicalCameraId)
        return lenses
            .filter { it.isBack && it.logicalCameraId in bestSet }
            .sortedWith(compareByDescending<LensCandidate> { score(it) }.thenBy { it.cameraId })
            .filter { seenLogical.add(it.logicalCameraId) }
            .take(maxExtras)
    }

    /** Kort filnamnstagg för en extralins, t.ex. ULTRAVID/TELE/LINS2. */
    fun fileTag(lens: LensCandidate, index: Int): String {
        val mm = lens.focalEquivalentMm
        return when {
            mm > 0f && mm < 22f -> "ULTRAVID"
            mm >= 45f -> "TELE"
            else -> "LINS${index + 2}"
        }
    }
}

object QualityLogic {
    /**
     * Önskad inspelningskvalitet som ren nivå: 0=720p, 1=1080p, 2=4K.
     * STANDARD följer den gamla inställningen (hd/fhd), HIGH är alltid
     * 1080p och MAX försöker 4K med fallback nedåt i CameraX.
     */
    fun targetLevel(level: RecordingQualityLevel, legacyHd: Boolean): Int = when (level) {
        RecordingQualityLevel.STANDARD -> if (legacyHd) 0 else 1
        RecordingQualityLevel.HIGH -> 1
        RecordingQualityLevel.MAX -> 2
    }

    /**
     * Kvalitetsnivåer att försöka i ordning, aldrig över målnivån.
     * CameraX FallbackStrategy.lowerQualityOrHigherThan kan annars gå
     * ÖVER vald kvalitet om den saknas (t.ex. 4K i stället för 1080p på
     * en telefon utan FHD-stöd för linsen) – det skulle kringgå
     * Pro-låset på Max och ge oväntat stora filer. Nivå -1 = SD.
     */
    fun orderedLevels(level: RecordingQualityLevel, legacyHd: Boolean): List<Int> =
        when (targetLevel(level, legacyHd)) {
            2 -> listOf(2, 1)
            1 -> listOf(1, 0, -1)
            else -> listOf(0, -1)
        }
}

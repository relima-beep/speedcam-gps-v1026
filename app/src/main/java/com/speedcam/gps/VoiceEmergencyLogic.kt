package com.speedcam.gps

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Ren, testbar logik för v10.43: röstkommando för att spara/låsa
 * klipp handsfree samt förberedelse av nödlarm (Pro) vid incident.
 *
 * Inga Android-importer: MainActivity matar in taligenkänningens text
 * respektive inställningar/GPS och utför själva åtgärden (låsa
 * segment, öppna SMS). Den här logiken skickar aldrig något själv –
 * ett förberett larm är bara text + mottagare, så användaren (eller
 * ett uttryckligt bekräftelsesteg i UI:t) avgör om det sänds.
 */

/**
 * Matchar taligenkänningstext mot röstkommandon, på svenska och
 * engelska: "spara klipp", "spara", "lås klipp", "save clip",
 * "save video", "lock clip" med flera varianter.
 *
 * Avvägning precision/triggervilja:
 * - Verb + objekt ("spara klippet", "lock the video") triggar var
 *   det än står i yttrandet, med upp till två utfyllnadsord emellan
 *   ("spara det här klippet", "save this clip"). Extra ord före och
 *   efter tolereras alltså ("kan du spara klippet nu tack"), liksom
 *   versaler och skiljetecken. Priset är att en mening som råkar
 *   innehålla frasen ("jag ska spara klipp från resan") också
 *   triggar – därför ska integratören bara lyssna i ett avgränsat
 *   kommando-fönster (knapptryck/väckord), inte på samtal i bilen.
 *   En falsk låsning är dessutom billig: den sparar ett segment i
 *   onödan, medan ett missat kommando får föraren att upprepa sig.
 * - Ensamt verb triggar bara för "spara"/"save" (med utfyllnad som
 *   "nu", "det", "please", "tack") och bara när verbet kommer först
 *   efter inledande utfyllnad. "Spara pengar" triggar alltså INTE:
 *   följer ett annat substantiv än klipp/video/film/inspelning/
 *   segment avbryts matchningen. Ensamt "lås"/"lock" triggar aldrig,
 *   eftersom det i en bil minst lika gärna gäller dörrarna – det
 *   kräver objekt ("lås klipp").
 * - Negation stoppar kommandot: "spara inte klippet", "inte spara",
 *   "don't save the clip" och "lås upp klippet" (låsa upp!) triggar
 *   inte.
 * - Bara imperativ/infinitiv räknas ("spara", "låsa", "save",
 *   "lock"), inte presens ("sparar klipp" är ett påstående, inte
 *   ett kommando). ASCII-varianter utan diakriter accepteras
 *   ("las klipp" för "lås klipp"), men "läs klipp" triggar inte.
 */
object VoiceCommandLogic {

    enum class Command { SAVE_CLIP }

    /** Exempelfraser att visa i UI:t så användaren vet vad som funkar. */
    val EXAMPLE_PHRASES = listOf(
        "Spara klipp",
        "Lås klipp",
        "Spara",
        "Save clip",
        "Lock clip",
    )

    /** Verb som även ensamma (utan objekt) räknas som kommando. */
    private val BARE_VERBS = setOf("spara", "save")

    /** Verb som kräver ett objektord för att trigga. */
    private val OBJECT_VERBS = setOf(
        "spara", "save",
        "lås", "las", "låsa", "lasa", "lock",
        "behåll", "behall", "behålla", "behalla", "keep",
        "markera", "mark",
        "skydda", "protect",
    )

    /** Ord som pekar ut det som ska sparas/låsas. */
    private val OBJECTS = setOf(
        "klipp", "klippet", "klippen", "clip", "clips",
        "video", "videon", "videos",
        "film", "filmen",
        "inspelning", "inspelningen", "recording", "recordings",
        "segment", "segmentet",
        "footage",
    )

    /** Utfyllnad som får stå mellan verb och objekt (max två ord). */
    private val BETWEEN_FILLERS = setOf(
        "the", "this", "that", "my",
        "det", "den", "detta", "här", "mitt", "min", "mina",
        "nu", "now", "please", "snälla", "snalla", "ner",
    )

    /** Inledande utfyllnad som får stå före ett ensamt verb. */
    private val LEADING_FILLERS = setOf(
        "snälla", "snalla", "please", "okej", "ok", "hey", "hej",
        "nu", "now", "just", "bara", "speedcam",
        "kan", "skulle", "vill", "du",
    )

    /** Ord som får följa ett ensamt verb utan att det blir ett annat kommando. */
    private val TRAILING_FILLERS = setOf(
        "nu", "now", "please", "snälla", "snalla",
        "tack", "thanks", "då",
        "det", "den", "detta", "it", "that", "this",
    )

    /** Negationer som upphäver ett kommando de står intill. */
    private val NEGATIONS = setOf("inte", "ej", "aldrig", "dont", "not", "never")

    /** Ihopskrivna varianter som taligenkänning ibland levererar. */
    private val JOINED_PHRASES = setOf(
        "sparaklipp", "sparaklippet", "sparavideo", "sparafilmen",
        "låsklipp", "lasklipp", "låsklippet", "lasklippet",
        "saveclip", "savevideo", "lockclip", "lockvideo",
    )

    /**
     * Normaliserar taligenkänningstext: gemener, skiljetecken blir
     * mellanslag (apostrof tas bort helt så "don't" blir "dont"),
     * diakriter behålls så "läs" inte förväxlas med "lås".
     */
    fun normalize(text: String?): String {
        if (text.isNullOrBlank()) return ""
        return text
            .lowercase(Locale.ROOT)
            .replace("'", "")
            .replace("’", "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .replace(Regex(" +"), " ")
    }

    /**
     * Matchar ett yttrande mot ett kommando, eller null om det inte
     * är ett kommando. Se klassdokumentationen för avvägningen.
     */
    fun match(text: String?): Command? {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return null
        val tokens = normalized.split(" ")

        if (tokens.any { it in JOINED_PHRASES }) return Command.SAVE_CLIP

        // Verb + objekt var som helst i yttrandet.
        for ((index, token) in tokens.withIndex()) {
            if (token !in OBJECT_VERBS) continue
            if (isNegated(tokens, index)) continue
            var next = index + 1
            var fillers = 0
            while (next < tokens.size && fillers < 2 && tokens[next] in BETWEEN_FILLERS) {
                next++
                fillers++
            }
            if (next < tokens.size && tokens[next] in OBJECTS) {
                return Command.SAVE_CLIP
            }
        }

        // Ensamt "spara"/"save": verbet ska komma först (efter
        // inledande utfyllnad) och bara utfyllnad/pronomen får följa.
        // "Spara pengar" och "jag vill spara" faller därmed bort.
        var first = 0
        while (first < tokens.size && tokens[first] in LEADING_FILLERS) first++
        if (first < tokens.size && tokens[first] in BARE_VERBS) {
            val rest = tokens.drop(first + 1)
            if (rest.size <= 3 && rest.all { it in TRAILING_FILLERS }) {
                return Command.SAVE_CLIP
            }
        }
        return null
    }

    /**
     * Matchar taligenkänningens alternativlista (bästa gissning
     * först): första alternativ som är ett kommando vinner.
     */
    fun matchAny(candidates: List<String>?): Command? {
        if (candidates.isNullOrEmpty()) return null
        for (candidate in candidates) {
            match(candidate)?.let { return it }
        }
        return null
    }

    /** Negation strax före verbet eller mellan verb och objekt upphäver. */
    private fun isNegated(tokens: List<String>, verbIndex: Int): Boolean {
        val before = tokens.subList(maxOf(0, verbIndex - 2), verbIndex)
        if (before.any { it in NEGATIONS }) return true
        // "spara inte klippet": negationen står direkt efter verbet.
        return verbIndex + 1 < tokens.size && tokens[verbIndex + 1] in NEGATIONS
    }
}

/**
 * Nödlarm vid incident (Pro): avgör om ett larm ska förberedas och
 * bygger larmtexten från en svensk mall. Skickar ingenting själv.
 *
 * Ärlighet: texten påstår aldrig att en olycka är bekräftad, bara
 * att en kraftig incident upptäckts. Saknas GPS-fix sägs det rakt
 * ut i stället för att en påhittad position (t.ex. 0,0) skickas.
 */
object EmergencyLogic {

    /**
     * Standardmall för larmtexten. Platshållare: {tid},
     * {koordinater} och {maps} (engelska alias {time},
     * {coordinates}, {mapsLink} och {karta} accepteras också).
     * Okända platshållare lämnas orörda så ett skrivfel syns i
     * stället för att tyst försvinna.
     */
    const val DEFAULT_TEMPLATE =
        "Automatiskt nödlarm från SpeedCam GPS: en kraftig incident " +
            "(möjlig olycka) har upptäckts.\n" +
            "Tid: {tid}\n" +
            "Position: {koordinater}\n" +
            "Karta: {maps}\n" +
            "Försök kontakta mig. Får du inte tag på mig, ring 112."

    const val UNKNOWN_POSITION_TEXT = "okänd position (GPS saknas)"
    const val UNKNOWN_MAPS_TEXT = "ingen kartlänk (GPS saknas)"
    const val UNKNOWN_TIME_TEXT = "okänd tid"

    /** Ett förberett larm: normaliserat nummer + färdig text. */
    data class PreparedAlert(
        val phoneNumber: String,
        val message: String,
        /** Kartlänk om GPS-position fanns, annars null. */
        val mapsLink: String?,
    )

    /**
     * Ska ett nödlarm förberedas? Bara när ALLA villkor gäller:
     * Pro aktivt, funktionen påslagen i inställningarna, en giltig
     * nödkontakt angiven och en incident detekterad. Ett ogiltigt
     * nummer räknas som ingen kontakt – det går ändå inte att
     * skicka till, och ett halvfärdigt larm ska aldrig låtsas vara
     * redo.
     */
    fun shouldPrepareAlert(
        isPro: Boolean,
        enabled: Boolean,
        emergencyContactPhone: String?,
        incidentDetected: Boolean,
    ): Boolean =
        isPro && enabled && incidentDetected && isValidPhoneNumber(emergencyContactPhone)

    /**
     * Enkel telefonnummervalidering: mellanslag, bindestreck,
     * parenteser och punkter ignoreras, "00" räknas som "+", och
     * resten ska vara 7–15 siffror (E.164-max). Bokstäver, interna
     * plus och kortnummer som 112 avvisas – nödkontakten ska vara
     * en person, inte larmnumret självt.
     */
    fun isValidPhoneNumber(phone: String?): Boolean = normalizePhoneNumber(phone) != null

    /**
     * Normaliserar ett telefonnummer för SMS-intent: behåller
     * inledande "+", gör om "00" till "+", tar bort formatering
     * (inklusive trunk-nollan i "+46 (0)70 …"). Nationella nummer
     * lämnas som de är – landet gissas aldrig. Null om ogiltigt.
     */
    fun normalizePhoneNumber(phone: String?): String? {
        if (phone.isNullOrBlank()) return null
        var cleaned = phone.trim().replace("(0)", "")
        cleaned = cleaned.filterNot { it == ' ' || it == '-' || it == '(' || it == ')' || it == '.' }
        if (cleaned.startsWith("00")) cleaned = "+" + cleaned.drop(2)
        val digits = cleaned.removePrefix("+")
        if (digits.isEmpty() || !digits.all { it.isDigit() }) return null
        if (digits.length !in 7..15) return null
        return cleaned
    }

    /** Giltig GPS-position? 0,0 räknas som saknad fix, inte Guineabukten. */
    fun hasValidPosition(latitude: Double?, longitude: Double?): Boolean {
        if (latitude == null || longitude == null) return false
        if (!latitude.isFinite() || !longitude.isFinite()) return false
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return false
        return !(latitude == 0.0 && longitude == 0.0)
    }

    /** "59.329300, 18.068600" eller null om position saknas/ogiltig. */
    fun formatCoordinates(latitude: Double?, longitude: Double?): String? {
        if (!hasValidPosition(latitude, longitude)) return null
        return "${formatDegrees(latitude!!)}, ${formatDegrees(longitude!!)}"
    }

    /** Google Maps-länk till positionen, eller null om den saknas. */
    fun mapsLink(latitude: Double?, longitude: Double?): String? {
        if (!hasValidPosition(latitude, longitude)) return null
        return "https://maps.google.com/?q=" +
            "${formatDegrees(latitude!!)},${formatDegrees(longitude!!)}"
    }

    /**
     * Bygger larmtext från [template] (null/tom = standardmallen).
     * [timeText] är färdigformaterad tid från anroparen; saknas
     * tid/position ersätts platshållarna med ärlig okänd-text.
     * Texten kapas aldrig – en avklippt kartlänk vore värre än ett
     * SMS i flera delar.
     */
    fun buildAlertText(
        template: String? = null,
        latitude: Double?,
        longitude: Double?,
        timeText: String?,
    ): String {
        val base = if (template.isNullOrBlank()) DEFAULT_TEMPLATE else template
        val time = if (timeText.isNullOrBlank()) UNKNOWN_TIME_TEXT else timeText.trim()
        val coordinates = formatCoordinates(latitude, longitude) ?: UNKNOWN_POSITION_TEXT
        val maps = mapsLink(latitude, longitude) ?: UNKNOWN_MAPS_TEXT
        return base
            .replace("{tid}", time)
            .replace("{time}", time)
            .replace("{koordinater}", coordinates)
            .replace("{coordinates}", coordinates)
            .replace("{maps}", maps)
            .replace("{mapsLink}", maps)
            .replace("{karta}", maps)
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    /**
     * Som [buildAlertText] men med epoch-millisekunder som
     * formateras "yyyy-MM-dd HH:mm:ss" i [timeZone] (standard:
     * enhetens zon). Null eller ≤ 0 räknas som okänd tid.
     */
    fun buildAlertText(
        template: String? = null,
        latitude: Double?,
        longitude: Double?,
        epochMs: Long?,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): String {
        val timeText = if (epochMs == null || epochMs <= 0L) {
            null
        } else {
            val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale("sv", "SE"))
            format.timeZone = timeZone
            format.format(Date(epochMs))
        }
        return buildAlertText(template, latitude, longitude, timeText)
    }

    /**
     * Hela kedjan i ett anrop för MainActivity: null om larmet inte
     * ska förberedas (se [shouldPrepareAlert]), annars mottagare
     * (normaliserat nummer) + färdig text. Sänder ingenting.
     */
    fun prepareAlert(
        isPro: Boolean,
        enabled: Boolean,
        emergencyContactPhone: String?,
        incidentDetected: Boolean,
        template: String? = null,
        latitude: Double?,
        longitude: Double?,
        timeText: String?,
    ): PreparedAlert? {
        if (!shouldPrepareAlert(isPro, enabled, emergencyContactPhone, incidentDetected)) {
            return null
        }
        return PreparedAlert(
            phoneNumber = normalizePhoneNumber(emergencyContactPhone)!!,
            message = buildAlertText(template, latitude, longitude, timeText),
            mapsLink = mapsLink(latitude, longitude),
        )
    }

    /** Sex decimaler med punkt, aldrig "-0.000000". */
    private fun formatDegrees(value: Double): String {
        val formatted = String.format(Locale.US, "%.6f", value)
        return if (formatted == "-0.000000") "0.000000" else formatted
    }
}

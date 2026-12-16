package com.speedcam.gps

/**
 * GoPro-stöd via Open GoPro (v10.43): en extern GoPro-kamera som
 * synkas med appens inspelning över Bluetooth Low Energy.
 *
 * Ren, testbar logik utan Android-importer – samma mönster som
 * [PipLogic] och övriga *Logic-filer. Själva BLE-arbetet (skanning,
 * GATT-anslutning, skrivningar) bor i Android-lagret och använder
 * konstanterna och besluten härifrån. Se docs/GOPRO.md för plan,
 * begränsningar och vad som är overifierat utan fysisk kamera.
 *
 * Viktigt att förstå: en GoPro kan INTE bli en CameraX-lins i appen.
 * Telefonen ser bara sina egna kameror; GoPro:n är en separat enhet
 * som styrs på distans (start/stopp/läge) och vars filer hämtas
 * efteråt. HUD kan därför aldrig brännas in i GoPro-filmen i
 * realtid, bara i efterhand vid import med telefonens telemetri.
 *
 * UUID:er och kommandobytes följer GoPro:s officiella Open GoPro-
 * specifikation (github.com/gopro/OpenGoPro). De är ännu inte
 * verifierade mot en fysisk kamera.
 */
object GoProLogic {

    // ---------- Open GoPro BLE: tjänst och karakteristiker ----------

    /**
     * GoPro:s BLE-tjänst (16-bitars UUID FEA6 i 128-bitars form).
     * Det här är den primära signalen vid skanning: filtrera på den
     * här tjänsten, inte på enhetsnamnet (se [isGoProAdvertisement]).
     */
    const val SERVICE_UUID = "0000fea6-0000-1000-8000-00805f9b34fb"

    /** Tjänstens korta 16-bitars form, som den ibland annonseras. */
    const val SERVICE_UUID_SHORT = "fea6"

    /** Skriv kommandon hit (t.ex. [shutterStartCommand]). */
    const val COMMAND_CHARACTERISTIC_UUID = "b5f90072-aa8d-11e3-9046-0002a5d5c51b"

    /** Notiser med svar/status på kommandon. */
    const val COMMAND_RESPONSE_CHARACTERISTIC_UUID = "b5f90073-aa8d-11e3-9046-0002a5d5c51b"

    /** Skriv inställningsändringar hit. */
    const val SETTINGS_CHARACTERISTIC_UUID = "b5f90074-aa8d-11e3-9046-0002a5d5c51b"

    /** Notiser med svar/status på inställningsändringar. */
    const val SETTINGS_RESPONSE_CHARACTERISTIC_UUID = "b5f90075-aa8d-11e3-9046-0002a5d5c51b"

    /** Skriv statusförfrågningar (query) hit. */
    const val QUERY_CHARACTERISTIC_UUID = "b5f90076-aa8d-11e3-9046-0002a5d5c51b"

    /** Notiser med svar på statusförfrågningar. */
    const val QUERY_RESPONSE_CHARACTERISTIC_UUID = "b5f90077-aa8d-11e3-9046-0002a5d5c51b"

    /**
     * Vilka modeller som stöds, för visning i UI/dokumentation.
     * Open GoPro omfattar officiellt HERO9 Black och nyare; äldre
     * modeller (HERO5–8 m.fl.) talar delvis samma BLE-språk men är
     * inte en del av specifikationen och kan bete sig annorlunda.
     */
    const val SUPPORTED_MODELS =
        "HERO9 Black och nyare (Open GoPro). Äldre modeller kan delvis " +
            "fungera men stöds inte officiellt."

    // ---------- Kommandobytes ----------
    //
    // Open GoPro-paketformat för kommandon: [längd][kommando-id]
    // [parameterlängd][värde...], där längd är antalet byte som
    // följer. Varje funktion returnerar en NY ByteArray varje gång,
    // så anroparen kan mutera/skicka den utan att påverka nästa
    // anrop. Skrivs till [COMMAND_CHARACTERISTIC_UUID]; kameran
    // svarar med status på [COMMAND_RESPONSE_CHARACTERISTIC_UUID].

    /** Starta inspelning (shutter på): kommando 0x01, värde 1. */
    fun shutterStartCommand(): ByteArray = byteArrayOf(0x03, 0x01, 0x01, 0x01)

    /** Stoppa inspelning (shutter av): kommando 0x01, värde 0. */
    fun shutterStopCommand(): ByteArray = byteArrayOf(0x03, 0x01, 0x01, 0x00)

    /**
     * Sätt kameran i videoläge (preset-grupp video):
     * kommando 0x02 (load preset group), värde 0 = video.
     * Skickas lämpligen efter anslutning, före första start, så att
     * shutter inte råkar ta ett foto i fotoläge.
     */
    fun videoModeCommand(): ByteArray = byteArrayOf(0x03, 0x02, 0x01, 0x00)

    // ---------- Igenkänning vid skanning ----------

    // GoPro-namn över BLE ser typiskt ut som "GoPro 1234" (nyare) eller
    // "GP" + serienummer-siffror (äldre), och i parningsläge kan
    // modellnamnet synas ("HERO9 Black", "HERO 11 Black").
    private val GP_SERIAL_NAME = Regex("""^GP\d{4,}.*$""", RegexOption.IGNORE_CASE)
    private val HERO_MODEL_NAME =
        Regex("""\bHERO\s?\d+\b|\bHERO\s+(BLACK|MAX|SESSION)\b""", RegexOption.IGNORE_CASE)

    /**
     * Ser en BLE-annons ut att komma från en GoPro?
     *
     * Primär signal är tjänsten [SERVICE_UUID] (FEA6) i annonsen –
     * den är GoPro-specifik och ska användas som skanningsfilter.
     * Namnet är bara en reservsignal: det kan vara omdöpt, saknas i
     * annonsen eller (i teorin) efterliknas av en annan enhet, så ett
     * namnträff ska alltid bekräftas av att FEA6-tjänsten faktiskt
     * finns vid GATT-anslutning innan kommandon skickas.
     *
     * @param deviceName annonserat enhetsnamn, eller null om okänt.
     * @param advertisedServiceUuids annonserade tjänste-UUID:er som
     *   strängar (128-bitars eller kort form, valfri versalisering),
     *   eller null om okänt.
     */
    fun isGoProAdvertisement(
        deviceName: String?,
        advertisedServiceUuids: Collection<String>?,
    ): Boolean {
        if (advertisedServiceUuids != null) {
            for (uuid in advertisedServiceUuids) {
                val normalized = uuid.trim().lowercase()
                if (normalized == SERVICE_UUID ||
                    normalized == SERVICE_UUID_SHORT ||
                    normalized == "0000${SERVICE_UUID_SHORT}"
                ) {
                    return true
                }
            }
        }
        val name = deviceName?.trim().orEmpty()
        if (name.isEmpty()) return false
        if (name.contains("gopro", ignoreCase = true)) return true
        if (GP_SERIAL_NAME.matches(name)) return true
        if (HERO_MODEL_NAME.containsMatchIn(name)) return true
        return false
    }

    // ---------- Tillståndsmaskin för anslutningen ----------

    /**
     * Anslutningens tillstånd. RECORDING betyder ansluten OCH att
     * kameran spelar in (enligt senaste shutter-svar/status).
     */
    enum class GoProState { OFF, SCANNING, CONNECTING, CONNECTED, RECORDING, ERROR }

    /** Händelser som kan flytta tillståndsmaskinen. */
    enum class GoProEvent {
        /** Användaren slår på GoPro-stödet. */
        ENABLE,

        /** Användaren slår av GoPro-stödet. Giltig från alla tillstånd. */
        DISABLE,

        /** En GoPro hittades vid skanning; anslutning påbörjas. */
        DEVICE_FOUND,

        /** GATT-anslutningen är uppe och tjänsterna upptäckta. */
        CONNECTED,

        /** Anslutningen bröts (räckvidd, kameran somnade/stängdes av). */
        DISCONNECTED,

        /** Kameran bekräftade inspelningsstart. */
        RECORDING_STARTED,

        /** Kameran bekräftade inspelningsstopp. */
        RECORDING_STOPPED,

        /** Något gick fel (behörighet nekad, Bluetooth av, GATT-fel). */
        ERROR_OCCURRED,

        /** Användaren vill försöka igen efter ett fel. */
        RETRY,
    }

    /**
     * Ren övergångsfunktion: givet tillstånd + händelse, nästa
     * tillstånd. Ogiltiga övergångar lämnar tillståndet oförändrat i
     * stället för att kasta – BLE-händelser kan komma sent, dubbelt
     * eller i oväntad ordning och ska aldrig krascha appen.
     *
     * Valda beteenden värda att känna till:
     * - DISABLE går alltid till OFF, även mitt i inspelning (kameran
     *   fortsätter då spela in på egen hand tills den stoppas på
     *   kameran eller batteriet/minnet tar slut – säg det i UI:t).
     * - DISCONNECTED från CONNECTING/CONNECTED/RECORDING går till
     *   SCANNING, inte ERROR: stödet är fortfarande påslaget och ska
     *   försöka återansluta automatiskt när kameran syns igen.
     * - ERROR nås bara via ERROR_OCCURRED och lämnas via RETRY,
     *   ENABLE (båda → SCANNING) eller DISABLE (→ OFF).
     */
    fun nextState(state: GoProState, event: GoProEvent): GoProState {
        if (event == GoProEvent.DISABLE) return GoProState.OFF
        return when (state) {
            GoProState.OFF -> when (event) {
                GoProEvent.ENABLE -> GoProState.SCANNING
                else -> state
            }
            GoProState.SCANNING -> when (event) {
                GoProEvent.DEVICE_FOUND -> GoProState.CONNECTING
                GoProEvent.ERROR_OCCURRED -> GoProState.ERROR
                else -> state
            }
            GoProState.CONNECTING -> when (event) {
                GoProEvent.CONNECTED -> GoProState.CONNECTED
                GoProEvent.DISCONNECTED -> GoProState.SCANNING
                GoProEvent.ERROR_OCCURRED -> GoProState.ERROR
                else -> state
            }
            GoProState.CONNECTED -> when (event) {
                GoProEvent.RECORDING_STARTED -> GoProState.RECORDING
                GoProEvent.DISCONNECTED -> GoProState.SCANNING
                GoProEvent.ERROR_OCCURRED -> GoProState.ERROR
                else -> state
            }
            GoProState.RECORDING -> when (event) {
                GoProEvent.RECORDING_STOPPED -> GoProState.CONNECTED
                GoProEvent.DISCONNECTED -> GoProState.SCANNING
                GoProEvent.ERROR_OCCURRED -> GoProState.ERROR
                else -> state
            }
            GoProState.ERROR -> when (event) {
                GoProEvent.RETRY, GoProEvent.ENABLE -> GoProState.SCANNING
                else -> state
            }
        }
    }

    /** Är kameran ansluten (oavsett om den spelar in)? */
    fun isConnected(state: GoProState): Boolean =
        state == GoProState.CONNECTED || state == GoProState.RECORDING

    /**
     * Behöver ett shutter-kommando skickas för att GoPro:n ska spegla
     * appens inspelningsläge?
     *
     * Sant bara när stödet är påslaget, kameran är ansluten och
     * lägena faktiskt skiljer sig: appen spelar in men kameran gör
     * det inte ([GoProState.CONNECTED] + appRecording → skicka
     * [shutterStartCommand]), eller kameran spelar in men appen gör
     * det inte ([GoProState.RECORDING] + !appRecording → skicka
     * [shutterStopCommand]). Redan synkade lägen ger falskt, så
     * anroparen kan fråga vid varje tillstånds-/inspelningsändring
     * utan att skicka dubbla kommandon.
     */
    fun shouldSyncShutter(enabled: Boolean, state: GoProState, appRecording: Boolean): Boolean {
        if (!enabled) return false
        return when (state) {
            GoProState.CONNECTED -> appRecording
            GoProState.RECORDING -> !appRecording
            else -> false
        }
    }
}

# Integritetspolicy för SpeedCam GPS

> **Till Oleg före publicering:** den här texten måste ligga på en
> publik URL (t.ex. GitHub Pages eller egen webbplats) och URL:en
> anges i Play Console. Fyll i kontakt-e-post och datum nedan.
> Texten beskriver appen så som den fungerar i v10.51 – ändras
> dataflödena måste policyn uppdateras.

**Gäller från:** [FYLL I DATUM]
**Ansvarig:** [FYLL I NAMN/FÖRETAG]
**Kontakt:** [FYLL I E-POST]

## Sammanfattning

SpeedCam GPS är en dashcam-app. Video, ljud, GPS-spår och
inställningar sparas **lokalt på din telefon**. Appen har ingen
reklam och ingen analys-/spårningsprogramvara (analytics).

**Molnvalvet (Pro, valfritt och av som standard):** om du aktivt
slår på molnvalvet och skapar ett konto laddas dina låsta
bevisklipp (film, rapport och telemetri, inklusive GPS-data i
rapporten) upp till ett privat molnutrymme hos Supabase (EU-region)
som bara ditt konto kan nå. Klippen sparas i 90 dagar och raderas
sedan automatiskt. Du kan när som helst ta bort enskilda klipp
eller radera hela kontot och all molndata i appen
(Inställningar → Molnvalv). Utan påslaget molnvalv och inloggning
laddas ingenting upp.

Det enda som lämnar telefonen automatiskt är positionsfrågor till
OpenStreetMap/Overpass för vägminikarta, hastighetsgräns och
fartkameror (se nedan), samt betalningshantering via Google Play om
du köper SpeedCam Pro.

## Vad appen använder på telefonen

- **Kamera och mikrofon** – för videoinspelning med ljud, när du
  spelar in eller har aktiverat autostart/parkeringsvakt. Filmer
  sparas i `Movies/SpeedCamGPS` på telefonen.
- **Exakt plats (GPS)** – för hastighet, rutt, HUD-inbränning,
  telemetri och varningar. Plats används medan appen är aktiv eller
  en inspelning/vakt pågår med synlig notis. Appen begär **inte**
  platsåtkomst i bakgrunden (ingen `ACCESS_BACKGROUND_LOCATION`).
  GPS-telemetri kan sparas som CSV i `Download/SpeedCamGPS`, och
  bevisklipp (Pro) i `Download/SpeedCamGPS/Bevis/`.
- **Rörelsesensorer (accelerometer)** – för G-kraftsmätning och
  incident-/parkeringsdetektering, lokalt på telefonen.
- **Notiser** – för den synliga notisen medan inspelning eller vakt
  pågår (foreground service).

## Vad som skickas från telefonen

- **OpenStreetMap/Overpass:** för att visa vägminikarta,
  hastighetsgräns och fartkameror skickar appen din aktuella
  position (latitud/longitud) i en fråga till Overpass-servrar
  (`overpass-api.de`, med reservservrarna `overpass.kumi.systems`
  och `overpass.private.coffee`). Frågorna sker med återhållsamhet
  (vid förflyttning/tidsintervall, inte kontinuerligt) över HTTPS.
  Servrarna drivs av tredje part; deras loggning styrs av deras
  egna villkor. Stänger du av fartkameravarningar upphör de
  frågorna; nekar du platsbehörighet skickas ingen position alls,
  men då fungerar inte hastighet/rutt/varningar.
- **Google Play:** köp av SpeedCam Pro-prenumerationen hanteras av
  Google Play. Appen tar emot köpstatus (aktiv/inaktiv) från Play
  och cachar den lokalt; kortuppgifter hanteras helt av Google och
  når aldrig appen eller utvecklaren.
- **Delning du själv startar:** om du delar en film eller ett
  bevisklipp via Androids delningsmeny skickas filen till den app
  du väljer. Det sker bara på ditt initiativ.

- **Molnvalvet (endast om du slår på det, Pro):** e-postadress för
  kontot samt de bevisklipp du låser (film med ljud, HTML-rapport
  med GPS/hastighet/G-kraft och telemetri-CSV) skickas över HTTPS
  till Supabase och lagras privat per konto i 90 dagar. Lösenordet
  hanteras av Supabase Auth och sparas aldrig i appen i klartext.

Ingen annan data lämnar telefonen.

## Lagring och radering

Lokalt: radera filmer i appen eller i `Movies/SpeedCamGPS`,
telemetri/bevis i `Download/SpeedCamGPS`, och avinstallera appen för
att ta bort inställningar. Molnvalvet: klipp raderas automatiskt
efter 90 dagar; du kan ta bort enskilda klipp eller radera konto
och all molndata direkt i appen (Inställningar → Molnvalv →
Radera mitt konto och all molndata). Prenumerationen hanteras och
avslutas i Google Play.

## Barn

Appen riktar sig inte till barn.

## Ändringar

Ändras policyn uppdateras den här sidan och datumet ovan.

---

# Privacy Policy for SpeedCam GPS (English)

**Effective:** [FILL IN DATE] · **Controller:** [FILL IN NAME/COMPANY]
· **Contact:** [FILL IN EMAIL]

SpeedCam GPS is a dashcam app. Video, audio, GPS tracks and settings
are stored **locally on your phone** (`Movies/SpeedCamGPS` and
`Download/SpeedCamGPS`). The app has no ads and no
analytics/tracking SDKs.

**Cloud vault (Pro, optional and off by default):** if you actively
turn on the cloud vault and create an account, your locked evidence
clips (video, report and telemetry, including GPS data in the
report) are uploaded to a private cloud space at Supabase (EU
region) that only your account can access. Clips are kept for 90
days and then deleted automatically. You can delete individual
clips or your whole account and all cloud data in the app
(Settings → Cloud vault) at any time. Without the cloud vault
turned on and signed in, nothing is uploaded.

- **Camera/microphone:** recording, when you record or enable
  auto-start/parking guard.
- **Precise location:** speed, route, burned-in HUD, telemetry and
  warnings, while the app is active or a recording/guard session is
  running with a visible notification. The app does **not** request
  background location access.
- **Motion sensors:** G-force and incident/parking detection,
  locally.
- **Notifications:** the visible ongoing-recording notification.

**Data leaving the device:** (1) your current coordinates are sent
over HTTPS to OpenStreetMap/Overpass servers (`overpass-api.de`,
fallbacks `overpass.kumi.systems`, `overpass.private.coffee`) to
fetch the road mini-map, speed limit and speed cameras –
throttled, not continuous; third-party servers apply their own
terms. Denying location permission stops this (and disables
speed/route/warnings). (2) SpeedCam Pro subscription purchases are
handled by Google Play; the app only receives purchase status and
caches it locally. (3) Files you explicitly share via Android's
share sheet go to the app you choose.

(4) Cloud vault (only if you turn it on, Pro): your account email
and the evidence clips you lock (video with audio, HTML report with
GPS/speed/G-force and telemetry CSV) are sent over HTTPS to
Supabase and stored privately per account for 90 days. Passwords
are handled by Supabase Auth and never stored in the app in plain
text.

Nothing else leaves the phone. Delete recordings/telemetry on the
device and uninstall to remove settings. Cloud clips are deleted
automatically after 90 days; you can delete individual clips or
your account and all cloud data in the app. Manage or cancel the
subscription in Google Play. The app is not directed at children.
Changes will be posted here with a new date.

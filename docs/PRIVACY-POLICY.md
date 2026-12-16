# Integritetspolicy för SpeedCam GPS

> **Till Oleg före publicering:** den här texten måste ligga på en
> publik URL (t.ex. GitHub Pages eller egen webbplats) och URL:en
> anges i Play Console. Fyll i kontakt-e-post och datum nedan.
> Texten beskriver appen så som den fungerar i v10.40 – ändras
> dataflödena måste policyn uppdateras.

**Gäller från:** [FYLL I DATUM]
**Ansvarig:** [FYLL I NAMN/FÖRETAG]
**Kontakt:** [FYLL I E-POST]

## Sammanfattning

SpeedCam GPS är en dashcam-app. Video, ljud, GPS-spår och
inställningar sparas **lokalt på din telefon**. Appen har inga
användarkonton, ingen reklam, ingen analys-/spårningsprogramvara
(analytics) och ingen egen server som tar emot dina inspelningar.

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

Ingen annan data lämnar telefonen. Inspelningar, ljud, GPS-spår och
sensorvärden laddas inte upp till utvecklaren.

## Lagring och radering

Allt ligger på din telefon. Radera filmer i appen eller i
`Movies/SpeedCamGPS`, telemetri/bevis i `Download/SpeedCamGPS`, och
avinstallera appen för att ta bort inställningar. Eftersom
utvecklaren inte lagrar dina data på någon server finns inget konto
eller serverdata att begära radering av. Prenumerationen hanteras
och avslutas i Google Play.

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
`Download/SpeedCamGPS`). The app has no user accounts, no ads, no
analytics/tracking SDKs and no developer server receiving your
recordings.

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

Nothing else leaves the phone. Delete recordings/telemetry on the
device and uninstall to remove settings; the developer stores none
of your data, so there is no account/server data to delete. Manage
or cancel the subscription in Google Play. The app is not directed
at children. Changes will be posted here with a new date.

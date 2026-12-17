# v10.46-fokus (versionCode 53)

Olegs telefontest av v10.45: "den verkar inte focusera automatiskt,
utan den använder en o samma focus vart man än tittar. den använder
typ original kameras senaste focus."

## Rotorsak

Kontinuerlig video-AF sattes visserligen via Camera2Interop
(`CONTROL_AF_MODE_CONTINUOUS_VIDEO`) på alla linser i
`makeVideoCapture`, men den överkördes direkt: mittfokuset körde
`FocusMeteringAction` med `FLAG_AF` och `disableAutoCancel()` mot
mittpunkten var 6:e sekund. Enligt CameraX-dokumentationen låser en
sådan åtgärd fokusavståndet och stänger av kontinuerlig AF tills
`cancelFocusAndMetering()` anropas eller auto-cancel-tiden går ut –
och i CENTER-läge anropades aldrig cancel, och auto-cancel var
avstängd. Resultatet: fokus låst på det avstånd som gällde vid
första mätningen, exakt som Oleg beskrev. Tryckfokus hade samma fel
(`disableAutoCancel`), så även det kunde låsa kvar.

Två bidragande fel:

- Kraftig rörelse sköt upp omfokusering/återgång **utan tidsgräns**.
  Vid konstant vibration över tröskeln (sparkcykel, gång, bil)
  återställdes fokus aldrig.
- `focusInFlight` kunde fastna för resten av sessionen om
  metering-framtiden aldrig slutfördes, vilket blockerade alla
  senare fokusåtgärder för huvudlinsen.
- Fokustickern togs bort i `onStop`, så inget släppte lås eller
  återgick till mitten under bakgrundsinspelning/släckt skärm.

## Fix

- **Mittläget låser aldrig AF.** Den periodiska åtgärden är nu att
  släppa alla metering-lås (`cancelFocusAndMetering` på
  huvud/front/extra) så kamerans kontinuerliga video-AF äger fokus
  löpande. Ingen `disableAutoCancel()` kvar i koden.
- **AF-region i mitten:** i CENTER-läge sätts
  `CONTROL_AF_REGIONS` till mittre 20 % av sensorns aktiva yta via
  Camera2Interop på både preview och video, för alla linser som
  stöder regioner (`CONTROL_MAX_REGIONS_AF > 0`; fast-fokus-front
  hoppas över). I AUTO-läge lämnas regionen till kameran.
- **Tryckfokus** låser fortfarande där man trycker, men med
  auto-cancel efter 5 s, och återgången till mitten släpper låset
  explicit på alla linser.
- **Skakningsuppskjutning är tidsbegränsad** till 12 s
  (`MAX_SHAKE_POSTPONE_MS`); därefter görs åtgärden ändå.
- **`focusInFlight` har 3 s timeout** och generationsräknare, så en
  hängande framtid inte blockerar fokus.
- **Tickern fortsätter under inspelning/vakt** även med släckt
  skärm (stannar själv när sessionen slutar). Kontinuerlig AF i sig
  ägs av kameran och behöver ingen ticker, så bakgrundsfokus
  fungerar även om aktiviteten förstörs.
- **Synlig indikator:** liten fokus-ring i mitten när mitt-AF
  återställs i förgrunden, så det syns att fokus arbetar.

Alla kameravägar täcks: enkel, dubbel (front+bak), Alla linser
(extralinser får samma AF-läge/region via `makeVideoCapture` och
samma låssläpp) och bakgrund.

## Tester

- 3 nya enhetstester: konstant skakning skjuter upp högst 12 s
  (periodisk omfokusering och tryckåtergång), mittregionens
  geometri (centrerad 20 %, giltig vid små/ogiltiga mått).
- Hela sviten körd lokalt med kotlinc/JUnit: **318/318 gröna**
  (315 + 3 nya).
- Nya Android-/CameraX-anrop kompilerade lokalt mot riktiga
  CameraX 1.4.1-klasser (camera-core/camera-camera2 AAR från Google
  Maven) + android.jar API 35: `CONTROL_AF_REGIONS`,
  `CONTROL_MAX_REGIONS_AF`, `SENSOR_INFO_ACTIVE_ARRAY_SIZE`,
  `MeteringRectangle`, `setAutoCancelDuration`,
  `cancelFocusAndMetering` – kompilerar rent. Hela MainActivity
  kunde inte kompileras lokalt (saknar övriga beroenden), så
  Actions-bygget är fortfarande beviset för helheten. Actions-bygget måste ändå bekräftas
  (översta körningen; artefakten heter fortfarande
  `SpeedCamGPS-v10.26-debug-APK` men innehåller v10.46).

## Telefontest

Spela in med dubbel på och rikta kameran växelvis mot ett nära
motiv (handen ~30 cm) och ett fjärran motiv (väg/byggnad) i mitten
av bilden, några sekunder vardera, utan att trycka. Fokus ska följa
avståndet löpande inom någon sekund, och en liten ring ska synas i
mitten ungefär var 6:e sekund. Tryck sedan på ett sidomotiv:
fokus dit, och efter ~5 s tillbaka till mitten. Upprepa gärna med
skärmen släckt 1 minut och kontrollera att filmen är skarp när
motivet byter avstånd.

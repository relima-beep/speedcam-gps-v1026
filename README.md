# SpeedCam GPS

Android-app i Kotlin för videoinspelning med GPS-hastighet, G-kraft, vägminikarta och valbar efterexport med inbränd HUD och digital stabilisering.

Aktuell version: **10.44-pipfix** (`versionCode 51`; PiP-exporten fixad efter telefontest – bakfilmen är primär sekvens, fronten liten overlay uppe till höger)  
Application ID: `com.speedcamgps.app` (slutligt Play-paketnamn fr.o.m. v10.40;
installeras som separat app bredvid gamla testappen
`com.speedcam.gps.stabilizertest`, inställningar följer inte med.
Kod-namespace behålls som `com.speedcam.gps`)

## Funktioner

- Appikon (v10.39): falköga med kamerabländare, stor röd REC och
  digital hastighet "88 km/h" på svart; adaptive icon + legacy-
  ikoner i alla densiteter. PNG:erna ligger base64-kodade i
  `app/icon-base64/` (binärt kan inte laddas upp via connectorn)
  och avkodas till `res/` av Gradle-uppgiften `decodeLauncherIcons`
  vid bygge; Play-ikonen 512×512 finns bara lokalt, inte i repot

- Språkval (v10.37): 16 språk + systemstandard (svenska, engelska,
  kinesiska, arabiska med RTL, ryska, tyska, franska, spanska,
  portugisiska, italienska, nederländska, polska, turkiska, hindi,
  japanska, koreanska) under Inställningar → Språk; hela UI:t och
  HUD-inbränningens etiketter byter språk direkt
- Profiler (v10.37): skapa/döp om/ta bort/växla profil med ett tryck
  (förvalda Bil, Motorcykel, Parkering); varje profil sparar sina
  inställningar, språk och Pro är globala, befintliga inställningar
  migreras till en Standard-profil
- Startguide (v10.37): vid nyinstallation frågar appen om språk,
  profil och viktigaste inställningarna; kan hoppas över, visas
  aldrig igen, kan köras om från Inställningar → Startguide och
  tvingas inte på vid uppgradering

- CameraX-video med val av kamera/fysiskt objektiv, auto-val av bästa
  linsen (huvudlins + OIS/EIS) och läget "Alla linser samtidigt" som
  spelar in extra baklinser parallellt till egna filer när telefonen
  stöder concurrent-kombinationen (annars tydlig fallback)
- Hårdvarustabilisering (optisk OIS + elektronisk) där linsen stöder det,
  med aktiv stabilisering visad i statusraden; valbart Av / Hårdvara /
  Hårdvara + digital exportstabilisering
- Bildkvalitet Standard/Hög (1080p)/Max (4K med fallback till 1080p)
- Autofokus på bildens mitt (standard, omfokusering var 6:e sekund +
  kontinuerlig video-AF där linsen stöder det) och tryck på
  förhandsvisningen för fokus där du trycker, med automatisk
  återgång till mitten efter 5 sekunder; valbart Mitten/Auto (v10.33)
- Samtidig front- och bakkamera på telefoner som stöder concurrent camera; frontvideon sparas som separat fil
- Live-HUD med GPS-hastighet och tydlig status för sökande/gammal GPS
- G-kraftsmätare
- Vägminikarta med data från OpenStreetMap via Overpass
- GPS-telemetri som CSV i `Download/SpeedCamGPS` (för buffertsegment
  sparas den först när segmentet låses/behålls, så GPS-historik inte
  blir kvar när buffertfilmen raderas)
- Video i `Movies/SpeedCamGPS`
- Valbar inbränd HUD och translationsbaserad stabilisering vid export via Media3
- Originalvideon behålls som standard efter export
- Segmentinspelning (1/3/5 min, standard 3) med loop-gräns (2/5/10/20 GB, standard 10);
  äldsta olåsta segment raderas automatiskt, incidentsegment låses 🔒
- Rörlig rutt i den inbrända HUD-exporten, ritad från GPS-samplena
- Hastighetsgräns från OpenStreetMap som rund skylt i live-HUD, med varning
  (röd hastighet + ljud) vid mer än 5 km/h över gränsen
- Bakgrundsinspelning med foreground service och notis, autostart vid
  körning eller laddning och autostopp efter stillastående (standard av)
- Parkeringsläge: vaktar med accelerometern och spelar bara in, med
  låst segment, vid ett ordentligt ryck (standard av)
- Fartkameravarningar från OpenStreetMap med avstånd i banner vid
  500 m och 200 m (standard på)
- Miniatyrbild bredvid varje film i filmlistan, med märkning för låst
  segment, startorsak (manuell/autostart/parkering/incident), frontvideo
  och HUD-export
- Samma inbrända HUD för alla inspelningar oavsett startorsak – även
  autostartade, parkeringsvakts- och incidentfilmer samt frontvideon –
  med tidsstämpel och startorsak inbrända; utan GPS visas `-- km/h` och
  `GPS SÖKER` i stället för att HUD utelämnas
- Dashcam-buffert 2 min (standard på): kontinuerliga 60 s-segment raderas
  automatiskt efter 2 minuter om inget hänt; vid ryck eller SPARA låses
  upp till 2 min före + 10 s efter. Olåsta buffertsegment omkodas inte
  med HUD förrän de låses eller bufferten stoppas manuellt (v10.32), så
  lång körning bygger ingen exportkö. Manuell REC utan buffert stoppas
  aldrig av ett ryck
- SpeedCam Pro (v10.35, prenumeration v10.40): gratis upp till
  1080p, en baklins (+ front) och buffert 2 min. Pro låser upp
  Max/4K, Alla linser, buffert 5 minuter och **bevisklipp** – från
  ett låst klipp skapas ett paket i
  `Download/SpeedCamGPS/Bevis/<datum-tid>/` med film, HTML-rapport
  (GPS start/slut, max-/snittshastighet, G-kraftstopp, ruttbild,
  SHA-256-kontrollsumma) och telemetri-CSV, redo att dela. Pro är en
  prenumeration via Google Play Billing: **49 kr/månad** (base plan
  `monthly`) eller **399 kr/år** (base plan `yearly`, spara 189 kr),
  produkt `speedcam_pro`. Riktig betalning kräver att
  prenumerationen skapas i Play Console – se `docs/PRO.md` och
  `docs/PLAY-CHECKLIST.md`. Testupplåsningen på Pro-skärmen finns
  bara i debug-build, aldrig i release/AAB

## Viktigt om export

Inställningen **Originalvideo och HUD-export** styr:

- **Behåll originalvideo efter export** – på som standard. Stängs den av tas originalet bort först efter lyckad och verifierad export.
- **Bränn in GPS-HUD** – på som standard. Om både HUD och stabilisering är av kodas videon inte om alls, oavsett startorsak.
- Filmlistan märker varje film ärligt (v10.34): `✓ HUD INBRÄND` för
  exportkopian, `ORIGINAL · UTAN HUD` för originalet, plus
  `⏳ HUD EXPORTERAS`, `HUD VID LÅS/SPARA` för väntande buffertsegment
  och `⚠ HUD-EXPORT MISSLYCKADES` om inbränningen misslyckades trots
  omförsök. En film utan HUD är alltså aldrig tyst.

Exakta koordinater kan finnas inbrända i exporterad video och i CSV-filen. Tänk på det före delning.

Minikartan hämtar vägdata från externa OpenStreetMap/Overpass-servrar och skickar då aktuell position dit. Kartan hämtas vid relevant förflyttning, inte löpande när telefonen står stilla.

## Bygga

Krav: JDK 17, Android SDK 35 och Gradle 8.9.

```bash
gradle --no-daemon :app:testDebugUnitTest :app:assembleDebug
```

Debug-APK:n hamnar i `app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions-flödet `.github/workflows/build-apk.yml` kör enhetstester och bygger debug-APK.

## Projektstruktur

Den aktuella koden finns i `app/src/main/java/com/speedcam/gps/`. Äldre dubbletter, ändringszippar och test-APK:er från v10.25-arkivet ingår medvetet inte i det här rena projektet.

`EffectStudio.kt`, `ChallengeEngine.kt` och `SpeedOverlay.kt` finns kvar som förberedda/experimentella delar men är ännu inte inkopplade i huvudgränssnittet. Livestreaminställningarna sparar bara plattform/serveradress; själva sändningen är inte implementerad.

## Dashcam-inställningar (v10.27)

Under **Inställningar → Dashcam: segment, loop och hastighetsvarning** väljs
segmentlängd, loop-gräns och om hastighetsvarningen ska vara på. Loopen rör
bara filer appen själv registrerat; låsta incidentsegment raderas aldrig
automatiskt. Hastighetsgränsen hämtas från OpenStreetMap/Overpass (positionen
skickas dit vid hämtning) och kan saknas eller vara fel – vägskyltar gäller.
Se `CHANGELOG-v10.27.md` för detaljer och testchecklista.

## Vaktinställningar (v10.28)

Under **Inställningar → Vakt: autostart, parkering och fartkameror**
slås autostart vid körning/laddning, parkeringsläge och
fartkameravarningar av eller på. Autostart och parkeringsläge är av
som standard. Vakt och bakgrundsinspelning kräver att appen är igång
och visar en notis (foreground service); stängs appen helt vaktar den
inte, och Android/batterisparande kan ändå begränsa kamera och GPS i
bakgrunden på vissa telefoner. Förhandsvisning och dubbelkamera
kräver i praktiken förgrund. Fartkameror och hastighetsgränser hämtas
från OpenStreetMap/Overpass (positionen skickas dit vid hämtning) och
kan saknas eller vara fel. Se `CHANGELOG-v10.28.md` för detaljer,
behörigheter och testchecklista.

## Testchecklista för v10.26

- [ ] Spela in 30 sekunder med standardinställningar: original och export finns båda kvar.
- [ ] Stäng av HUD och stabilisering: ingen omkodning, filen är klar direkt.
- [ ] Stäng av ”Behåll originalvideo”: originalet tas bort först efter lyckad export.
- [ ] Testa GPS inomhus/flygplansläge: HUD visar GPS SÖKER eller GPS GAMMAL, inte gammal hastighet.
- [ ] Testa enkel- och dubbelkamera samt att ljud finns i exporten.
- [ ] Testa minikartan stillastående och under förflyttning.

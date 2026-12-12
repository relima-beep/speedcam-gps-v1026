# SpeedCam GPS v10.29-miniatyrer

`versionCode 37`, applicationId oförändrat (`com.speedcam.gps.stabilizertest`).

## Nytt

### Miniatyrbilder bredvid alla filmer
- Filmlistan (**Senaste filmerna**) visar nu en miniatyrbild bredvid varje
  film: original, exporter, segment, låsta incidentsegment, frontvideo och
  automatiskt/sensorstartade inspelningar.
- Bilden laddas asynkront med cache (bildruta ur videon via
  `ContentResolver.loadThumbnail`, med `MediaMetadataRetriever` som reserv),
  så listan inte hackar. Mörk platshållare visas medan bilden laddas och om
  filen raderats eller inte kan läsas – listan kraschar aldrig.
- Märkning under filnamnet, t.ex. `🔒 LÅST · 🅿 PARKERING · HUD`,
  `⚠ INCIDENT`, `▶ AUTOSTART`, `🤳 FRONT`.

### Allt inbränt även i automatiskt/sensorstartade videos
- Samma export för alla startorsaker: manuell, autostart (körning/laddning),
  parkeringsvakt och incident får exakt samma inbrända HUD (hastighet,
  GPS-status/koordinater, rörlig rutt, G-kraft, tidsstämpel) enligt
  inställningarna **Bränn in GPS-HUD** och **Behåll originalvideo**.
  Ingen startorsak hoppar tyst över exporten.
- **Frontvideon får nu också inbränd HUD** med segmentets egna GPS-sampel.
  Tidigare exporterades den bara med eventuell stabilisering, utan HUD, och
  ignorerade exportinställningarna.
- Saknas GPS helt (t.ex. parkering inomhus) bränns HUD ändå in med
  `-- km/h` och `GPS SÖKER`, plus tidsstämpel och startorsak.
- Startorsaken bränns in i HUD:n (`MANUELL`/`AUTOSTART`/`PARKERING`/
  `INCIDENT`) och finns i filnamnen, t.ex.
  `SpeedCam_PARKERING_….mp4` och `SpeedCam_EDITED_PARKERING_….mp4`.
  Ett kraftigt ryck under inspelning uppgraderar märkningen till `INCIDENT`
  (parkeringsevent behåller `PARKERING`).
- Exporten håller foreground service vid liv tills den är klar, även om
  appen lagts i bakgrunden efter autostopp/sensorstopp. Registrering,
  incidentlåsning av exportkopian och loop-rensning sker även om
  aktiviteten hunnit förstöras.
- Sampel sparas per segment, så frontvideon och segment som avslutas vid
  segmentbyte alltid exporteras med rätt GPS-data.

## Tester
- 92 enhetstester (82 gamla + 10 nya för startorsak, exportbeslut per
  startorsak, miniatyr-cache/bildrutetid och filmlistmärkning), gröna lokalt
  med Kotlin/JUnit. GitHub Actions kör dem vid varje push.
- Syntaxkontroll mot android.jar: inga syntaxfel (bara förväntade
  unresolved-referenser för AndroidX/Media3 lokalt).

## Testchecklista på telefonen
1. Öppna **Senaste filmerna**: varje film har miniatyrbild; listan scrollar
   utan hack; låsta filmer visar `🔒 LÅST`.
2. Spela in manuellt 30 s: exporten har HUD med tidsstämpel och `MANUELL`.
3. Slå på autostart vid körning, kör en kort sträcka: filmen heter
   `…AUTOSTART…` och exporten har inbränd HUD med `AUTOSTART`.
4. Aktivera parkeringsvakten inomhus (utan GPS), ryck ordentligt i
   telefonen: inspelningen startar, låses, och exporten visar `-- km/h`,
   `GPS SÖKER`, tidsstämpel och `PARKERING`.
5. Dubbelkamera på: även frontvideons export (`…SELFIE…`/`EDITED`) har
   inbränd HUD.
6. Lägg appen i bakgrunden direkt efter autostopp: exporten blir ändå klar
   (notisen visar ”Exporterar video med inbränd HUD…” tills den är done).
7. Stäng av **Bränn in GPS-HUD** och stabilisering: ingen omkodning sker,
   oavsett startorsak (inställningen respekteras).

## Begränsningar
- Miniatyrer kräver att Android kan läsa en bildruta ur filen; för
  skadade/raderade filer visas platshållaren.
- Exporten kräver att processen lever tills den är klar; tvångsstopp av
  appen mitt i exporten kan fortfarande avbryta den (originalet finns kvar).
- Frontvideons HUD använder bakkamerans GPS-sampel för samma segment;
  vid segmentbyte kan frontvideon ha en kort lucka som förut.

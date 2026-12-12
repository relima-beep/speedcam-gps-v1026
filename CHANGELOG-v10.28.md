# SpeedCam GPS v10.28-vakt

`versionCode 36`, application ID oförändrat (`com.speedcam.gps.stabilizertest`).

## Nytt

### Bakgrundsinspelning och autostart
- Foreground service med notis under inspelning och vakt, med rätt
  tjänstetyper för kamera, mikrofon och plats. Appen begär
  notisbehörighet, men fungerar även om den nekas (notisen syns då bara
  i systemets inställningar).
- Autostart (standard av, under **Inställningar → Vakt**):
  - vid körning: över 15 km/h i 5 sekunder startar inspelningen;
  - vid laddning: inspelningen startar när laddaren ansluts.
- Autostopp: autostartad inspelning stoppas efter 3 minuters
  stillastående. Manuellt startad inspelning stoppas aldrig automatiskt.

### Parkeringsläge
- Standard av. Aktiveras automatiskt efter 2 minuters stillastående
  (om påslaget) eller manuellt med knappen **🅿 PARKERINGSVAKT**.
- Vakten spelar inte in kontinuerligt utan lyssnar på accelerometern.
  Vid ett ordentligt ryck (samma tröskel som incidentfunktionen,
  cirka 3,5 g bekräftat eller 4,6 g direkt) startar inspelningen,
  segmentet låses 🔒 och inspelningen stoppar efter 30 sekunder om
  inget mer händer. Nytt ryck förlänger. Sedan återgår appen till vakt.
- Senaste parkeringsevent visas i vaktinställningarna.

### Fartkameravarningar
- Kameror hämtas från OpenStreetMap/Overpass runt aktuell position
  (2 km radie, cache, återhållsam hämtning). Positionen skickas till
  Overpass vid hämtning.
- Varning i god tid: banner med avstånd och hastighet mot gränsen vid
  500 m och igen vid 200 m, med diskret ljudsignal. Kameror bakom i
  färdriktningen varnas inte; utan GPS-kurs varnas bara på kort
  avstånd. Gamla kameradata (äldre än 10 minuter eller utan färsk GPS)
  varnas aldrig. Avstängbart under **Inställningar → Vakt**
  (standard på).

## Behörigheter

Nya i manifestet: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA`,
`FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_LOCATION` och
`POST_NOTIFICATIONS`. Kamera, mikrofon och plats begärs som förut.

## Ärliga begränsningar

- Vakt och bakgrundsinspelning kräver att appen/telefonen är igång;
  notisen visar att SpeedCam är aktiv. Stängs appen helt (force stop)
  vaktar den inte.
- Android och tillverkarens batterisparande kan ändå stoppa kamera
  eller GPS vid lång bakgrundskörning på vissa telefoner.
  Förhandsvisning och dubbelkamera kräver i praktiken förgrund.
- Parkeringsvakten drar batteri (sensor + GPS + notis) och fångar
  bara det som händer efter rycket, inte sekunderna före.
- Fartkameradata från OpenStreetMap kan saknas, vara felplacerad eller
  inaktuell. Vägskyltar och gällande gränser gäller alltid.

## Testchecklista

- [ ] Starta inspelning, lägg appen i bakgrunden och släck skärmen
      2 minuter: inspelningen fortsätter och notisen syns.
- [ ] Slå på autostart vid körning: kör över 15 km/h, inspelningen
      startar av sig själv; stå stilla 3 minuter, den stoppar.
- [ ] Manuellt startad inspelning stillastående 3+ minuter stoppas
      inte automatiskt.
- [ ] Autostart vid laddning: koppla in laddaren, inspelningen startar.
- [ ] Parkeringsvakt på: skaka vanligt (ingen inspelning), ryck
      ordentligt (inspelning startar, segment låst, stoppar efter
      30 s och återgår till vakt).
- [ ] Kör mot en känd fartkamera: banner vid cirka 500 m och 200 m
      med avstånd och hastighet mot gränsen; ingen varning för
      kameran bakom efter passage.
- [ ] Flygplansläge/utan GPS: ingen kameravarning från gamla data.

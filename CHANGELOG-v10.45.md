# v10.45-pipfix2 (versionCode 52)

Olegs telefontest av v10.44: manuell dubbelinspelning gav
fortfarande två separata EDITED-filmer (front + huvudkamera),
ingen kombinerad PiP-film. Oleg förtydligade dessutom designen:
**en enda film** vid dubbelinspelning – bak i full bild, front
som bild-i-bild, HUD inbränd – inte 2 original + separata
EDITED-kopior i filmlistan.

## Felsökning av kedjan

- PiP-inställningen är på som standard (`pip_enabled`, default
  true) och läses från samma prefs som inställningsdialogen
  skriver – även nyinstallation/profil Standard.
- `pipUri` sattes för manuell väg, men väntan på frontfilen
  byggde på aktuell `frontCapture`-bindning vid avslut och bara
  3 sekunders timeout. Nu fångas `dualExpected` vid segmentstart
  och bakexporten väntar upp till 15 s på frontfilen (statusraden
  säger det).
- Buffertvägarna (sessionsslut och SPARA-låsning) exporterade
  bakfilmen direkt vid bakens Finalize – innan frontfilen
  avslutats – så `pipUri` blev null trots dubbel kamera. De
  väntar nu på fronten (eller timeout) innan segmenten släpps.
- PiP-exportens fallback var tyst: misslyckades kompositionen
  kördes exporten om utan PiP utan att Oleg fick veta varför.
  Nu visas orsaken i appen ("Bild-i-bild misslyckades: <orsak>")
  och loggas; lyckad PiP bekräftas med "Bild-i-bild ingår".
- HUD-overlayen låg som effekt på primärsekvensen i
  fler-sekvenskompositionen. Den ligger nu på kompositionsnivå
  och bränns in efter kompositionen, ovanpå både bak och
  front-ruta.
- Kompositionen tvingar nu ljudspår
  (`experimentalSetForceAudioTrack(true)`): utan det avbryter
  Media3 1.6.1 kompositionsexporten om ljudet inte börjar exakt
  vid timestamp 0, vilket korta klipp lätt träffar.
- Frontens skala räknades mot bakfilmens mått; Media3
  multiplicerar dessutom med front/bak-kvoten
  (OverlayMatrixProvider), så rutan blev för liten när
  frontfilmen hade lägre upplösning. Skalan räknas nu mot
  frontfilmens mått.
- 1-sekundsfilmer: ingen kodväg stoppar manuell REC efter ~1 s
  (segmenttimer 3 min/buffert 60 s, incident låser bara vid
  manuell, onStop kopplar bara loss preview, onDestroy stoppar
  bara vid användarens avslut). Troligen stoppade Oleg själv;
  telefontestet med längre inspelning avgör.

## En film vid dubbelinspelning

- Fronten exporteras inte längre som egen EDITED-film när PiP
  är på och bakfilmen exporteras – den ingår i den kombinerade
  filmen.
- Efter **verifierad** PiP-export (filen läsbar och icke-tom)
  raderas båda originalen. Kvar i filmlistan: exakt en film,
  `SpeedCam_EDITED_…` med bak i full bild + front uppe till
  höger + inbränd HUD. Den registreras med segmentets låsning
  och tid, så låsning och bevisklipp fungerar på den.
  Telemetri-CSV:n i Download/SpeedCamGPS finns kvar som förut
  (den är ingen film i listan).
- Misslyckas PiP behålls båda originalen, bakfilmen exporteras
  utan PiP och felet visas ärligt. Original raderas aldrig före
  verifierad PiP-export.
- Enkelkamera oförändrad. Extralinser (Alla linser) behåller
  sina egna filer som förut.

## Tester

- 6 nya enhetstester: PiP på som standard, väntan på frontfil
  vid manuell dubbel, pipUri-sättning, fronten exporteras inte
  separat, original raderas bara efter verifierad PiP,
  fallback-orsak formateras. Skaletestet för mindre frontfilm
  rättat till frontbaserad skala.
- Hela sviten: 315/315 gröna lokalt.
- Exportören kompilerad lokalt mot riktiga Media3 1.6.1-klasser
  + android.jar API 35 – kompilerar rent. Actions-bygget måste
  ändå bekräftas (översta körningen).

## Telefontest

Dubbel på, spela in minst 20–30 s, stoppa. Förväntat: status
"Bild-i-bild ingår", filmlistan visar **en** ny film för
inspelningen (EDITED med bak + liten front uppe till höger +
HUD), inga separata original/frontfilmer. Visas i stället
"Bild-i-bild misslyckades: …" – skicka orsaken exakt som den
står.

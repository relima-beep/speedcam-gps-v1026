# v10.47-pipstatus (versionCode 54)

Olegs telefontest av v10.46: 22 s dubbelinspelning gav EDITED med
HUD men ingen front-PiP, SELFIE-originalet låg kvar och
statusmeddelandet missades. SELFIE kvar betyder att PiP aldrig
verifierades (kompositionen föll tillbaka utan PiP, eller
frontfilen saknades vid exportstart) – men orsaken gick inte att
läsa i efterhand. Oleg beställde dessutom en popup med felet.

## Beständig status + felpopup

- Senaste PiP-exportstatus sparas i prefs (utfall, exakt orsak
  med felkod, tid, strategi, bak-/frontfilmens mått, rotation,
  längd och mime) och visas överst i filmlistan, markerbar text
  för skärmbild. Även "frontfilmen saknades" registreras
  (genomfördes inte) i stället för tyst export utan front.
- Vid PiP- eller annan exportmisslyckande visas en popup-dialog:
  tydlig titel, exakt orsak med felkod, tid/strategi/mått,
  "Originalen finns kvar" och OK-knapp. Den försvinner inte av
  sig själv och går inte att klicka bort. Är appen i bakgrunden
  eller skärmen släckt köas popupen i prefs och visas när
  användaren återvänder (onResume); den rensas först när OK
  trycks. Lyckad PiP ger ingen popup, bara statusraden.
- EDITED-filmer märks per film i segmentindexet: "✓ PiP" när
  fronten ingår, "⚠ UTAN PiP" när dubbelinspelning förväntades
  men fronten saknas. Äldre filmer märks inte (okänt).
- Nya texter översatta till alla 16 språk med strängparitet.

## PiP-kompositionen granskad mot Media3 1.6.1-källkod

- Rotation: dekodern roterar bildrutorna
  (VideoFrameProcessingWrapper.applyDecoderRotation), så
  kompositören får visningsmått – geometrin är rätt räknad.
- Misstänkta felkällor på S23+: H.265 (appens standardval) i
  kompositionsexport, HDR med standardvalet KEEP_HDR,
  stabiliseringseffekten på primärsekvensen och HUD-overlay på
  kompositionsnivå. Alla fyra varieras nu i strategikedjan, och
  kompositörens verkliga inmatningsmått loggas och tas med i
  felorsaken.

## Strategikedja vid PiP-fel

1. FULL: PiP + HUD på kompositionsnivå + stabilisering, H.264
   tvingas för alla PiP-försök (tidigare H.265 som standard).
2. SIMPLE: PiP + HUD, ingen stabilisering, HDR tonmappas till
   SDR via OpenGL (Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_
   USING_OPEN_GL, verifierat i 1.6.1-källan).
3. TWO_PASS: enkel PiP-komposition utan HUD-overlay först,
   sedan HUD i andra passet på den kombinerade filmen. Faller
   HUD-passet publiceras kombinerade filmen med NOHUD-tagg och
   ärligt meddelande.
4. NO_PIP: sista utväg utan front. Originalen behålls alltid
   och raderas först efter verifierad PiP-export, som förut.

## Tester

- 8 nya enhetstester: statusserialisering till prefs, trasig
  status, inmatningsbeskrivning, strategikedja och -planer
  (H.264-tvång, tonmappning), PiP-märkning och sammanslagning,
  filmlistans badge, popup i förgrund vs kö i bakgrund.
- Hela sviten: 326/326 gröna lokalt.
- Hela appkällan kompilerad lokalt mot riktiga beroenden
  (Media3 1.6.1, CameraX 1.4.1, android.jar API 35; bara
  genererade BuildConfig stubbad) – kompilerar rent.
  Actions-bygget måste ändå bekräftas (översta körningen).

## Telefontest

Dubbel på, spela in 20–30 s, stoppa, öppna filmlistan.
Förväntat: statusrad överst ("Senaste bild-i-bild-export:
lyckades ✓" med strategi/mått) och en EDITED-film märkt
"✓ PiP". Misslyckas det: popup med exakt orsak direkt (eller
när du öppnar appen igen om skärmen var släckt), statusraden
kvar i listan och filmen märkt "⚠ UTAN PiP" – skicka skärmbild
på popupen/statusraden.

# SpeedCam GPS v10.31-kamera + buffert

`versionCode 38`, applicationId oförändrat (`com.speedcam.gps.stabilizertest`).
Version 10.30 är reserverad för bakgrundsfixen, som väntar enligt Olegs besked.

## Nytt

### Hårdvarustabilisering (OIS + elektronisk)
- Tidigare tvingades optisk och elektronisk stabilisering **av** i koden.
  Nu slås de på där linsen stöder det, via Camera2-interop
  (`CONTROL_VIDEO_STABILIZATION_MODE`, `LENS_OPTICAL_STABILIZATION_MODE`),
  för både förhandsvisning och inspelning, på alla linser.
- Ny inställning under **Inställningar → Kamera: stabilisering, linser och
  kvalitet**: **Av** / **Hårdvara (OIS + elektronisk)** /
  **Hårdvara + digital i export** (standard). Digital styrka väljs i samma
  dialog; i läget hårdvara+digital används minst medelstyrka i exporten.
- Statusraden visar vad som faktiskt är aktivt på huvudlinsen, t.ex.
  `STAB OIS+EIS`, `STAB OIS` eller `STAB av` – aldrig ett påstående om
  stabilisering som linsen inte stöder.
- Den digitala exportstabiliseringen har fått en extra mjukning så
  korrigeringen inte rycker mellan bildrutor.

### Alla linser samtidigt
- Linsläge **Alla linser samtidigt (egna filer)**: huvudlinsen plus extra
  baklinser (ultravid/tele) spelar in parallellt, var och en till sin egen
  fil med samma inbrända HUD, miniatyr och märkning (`🔭 ULTRAVID`,
  `🔭 TELE`) i filmlistan. Filnamn t.ex. `SpeedCam_ULTRAVID_MANUELL_….mp4`.
- Extralinserna följer segmentering, incidentlåsning och loop-rensning på
  samma sätt som frontvideon, och får HUD även vid autostart/parkering.
- **Ärlig begränsning:** Android kan inte smälta flera linser till en enda
  bättre bild i realtid. "Alla linser" ger parallella filer att välja
  mellan i efterhand. Det kräver dessutom att telefonen listar
  kombinationen som concurrent cameras med olika logiska kameror;
  fysiska underlinser under samma logiska kamera kan inte bindas var för
  sig samtidigt. Stöds det inte säger statusraden
  `ALLA LINSER EJ STÖDD · ENKEL` och vald lins används. Om en rik
  kombination (extralinser + front) inte går att binda trappas den ned
  stegvis i stället för att kameran dör.
- Linsläge **Auto: bästa linsen** väljer automatiskt bästa baklinsen för
  inspelning (huvudlinsens brännvidd + OIS/EIS väger tyngst).

### Bildkvalitet
- Ny kvalitetsinställning: **Standard** (följer gamla 720p/1080p-valet),
  **Hög** (1080p, standard) och **Max** (4K om telefonen klarar det,
  annars automatisk fallback till 1080p). Fler linser och 4K ger större
  filer och mer värme – loop-gränsen gäller fortfarande.

### Dashcam-buffert 2 minuter + manuell REC utan 10-sekundersstopp
- **Manuell REC stoppas aldrig längre av ett ryck.** Tidigare låstes
  segmentet och videon avslutades efter 10 sekunder även vid manuell
  inspelning. Nu låses segmentet vid ordentligt ryck men inspelningen
  fortsätter tills du själv stoppar den. 10-sekundersstoppet gäller bara
  autostartad inspelning.
- **Buffertinspelning 2 min** (standard på, avstängbar under
  **Inställningar → Dashcam**): REC startar kontinuerlig inspelning i
  30-sekunderssegment. Buffertsegment äldre än 2 minuter raderas
  automatiskt om inget hänt – bara buffertens egna olåsta segment,
  aldrig låsta, manuellt sparade eller oregistrerade filer.
- Vid ordentligt ryck eller tryck på **💾 SPARA** låses upp till
  2 minuter före händelsen, appen spelar in **10 sekunder till** och
  låser även det (status `🔒 SPARAR +10s · Xs`), och bufferten
  fortsätter sedan med nya segment. Klippet blir alltså före + efter.
- Buffertklipp får samma inbrända HUD, miniatyrer och märkning
  (`⏺ BUFFERT`, `🔒 LÅST`) som övriga filmer, även front-/extralinser.
- Begränsning: bufferten är segment om 30 s, så det sparade fönstret
  kan bli upp till cirka 2,5 minuter före händelsen. Radering sker när
  nya segment avslutas. Exportkopior av buffertsegment registreras som
  buffert och raderas/låses tillsammans med originalen.

## Tester
- 117 enhetstester (92 gamla + 17 nya för stabiliseringsbeslut, linsval,
  concurrent-fallback, filnamnstaggar och kvalitet + 8 nya för
  buffertlogik: radering efter 2 min, låsning vid händelse, +10 s och
  att manuell REC aldrig stoppas av incidenten), gröna lokalt med
  Kotlin/JUnit. GitHub Actions kör dem vid varje push.
- Syntaxkontroll mot android.jar: inga syntaxfel (bara förväntade
  unresolved-referenser för AndroidX/Media3 lokalt).

## Testchecklista på telefonen
1. Öppna appen: statusraden visar t.ex. `STAB OIS+EIS` på huvudlinsen.
2. Spela in 30 s i bil över ojämn väg med **Hårdvara + digital** och
   jämför med **Av**: bilden ska vara märkbart lugnare.
3. Välj **Alla linser samtidigt**: statusraden säger antingen
   `ALLA LINSER: n BAK…` eller ärligt `ALLA LINSER EJ STÖDD · ENKEL`.
   Spela in och kontrollera att varje linsfil finns i filmlistan med
   miniatyr, märkning och inbränd HUD i exporten.
4. Välj **Auto: bästa linsen**: huvudlinsen med OIS ska väljas.
5. Välj kvalitet **Max**, spela in 1 minut och kontrollera upplösningen
   i filmen (4K om telefonen klarar det, annars 1080p).
6. Buffert: starta bufferten, vänta drygt 2 minuter utan händelse och
   kontrollera i filmlistan att gamla buffertsegment försvunnit.
   Tryck sedan **💾 SPARA**: status visar `🔒 SPARAR +10s`, och de
   låsta segmenten (före + efter) finns kvar efter ytterligare 2 min.
7. Stäng av buffertläget, starta manuell REC och ryck ordentligt i
   telefonen: segmentet låses men inspelningen fortsätter förbi
   10 sekunder tills du stoppar den själv.

## Begränsningar
- Hårdvarustabiliseringens effekt beror på lins och telefon; ultravid
  saknar ofta OIS. Elektronisk stabilisering kan beskära bilden något.
- Alla linser samtidigt beror helt på telefonens concurrent-stöd;
  på många telefoner (inklusive möjligen S23+) kan baklinserna dela
  logisk kamera och då blir det enkelkamera med tydligt besked.
- Bakgrundsinspelning med släckt skärm är fortfarande overifierad
  (v10.30-fixen väntar) – det ändras inte av den här versionen.

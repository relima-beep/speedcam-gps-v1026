# SpeedCam GPS v10.36-profix

Grundlig testning/granskning av v10.35-pro (Pro-lås, bevisklipp,
Billing, regressioner) med fixar för hittade buggar.
10.30 är fortfarande reserverad för bakgrundsfixen.

## Fynd och fixar

### Pro-lås och buffert

- **Sent avslutade linser missade låset i Pro-bufferten (medel-hög):**
  kontrollen för sent avslutade front-/extralinsfiler använde alltid
  2-minutersfönstret, även med Pro-buffert 5 min. En linsfil som
  startade 3 min före SPARA och avslutades sent väntade olåst och
  raderades trots att händelsen sparades. Nu används sessionens
  buffertfönster.
- **Buffertfönstret fångas vid sessionsstart (medel):** slogs Pro av
  mitt i en 5-minutersbuffert (testupplåsning, återbetalning) raderades
  segment äldre än 2 min direkt vid nästa städning, trots att de
  spelats in under 5-minuterslöftet. Nu gäller fönstret sessionen
  startade med hela sessionen; statusrad/knapp visar samma.
- **Kvalitetsfallback kunde kringgå Pro-låset (medel):** CameraX
  fallback kunde gå *över* vald kvalitet (4K i stället för 1080p) om
  FHD saknades för linsen. Nu används en ordnad lista nedåt som
  aldrig går över målkvaliteten.
- Inställningsdialogerna läser om Pro-status vid sparning, så ett köp
  som blir klart medan dialogen är öppen inte nekas av gammal status.

### Bevisklipp

- **Fel telemetri kunde matchas in (hög):** CSV:n matchades mot
  filmens MediaStore-datum. För HUD-kopian är det exportens sluttid,
  som kan ligga ett eller flera segment senare – då redovisade
  rapporten grannsegmentets GPS/hastighet. Nu matchas mot segmentets
  egen sluttid ur registret, och matchfönstret är trångt (20 s) så
  grannsegmentets CSV aldrig plockas om den egna saknas. Hellre
  ärligt "telemetri saknas" än fel körning i rapporten.
- **GPS-historik blev kvar efter bufferten (medel-hög, integritet):**
  telemetri-CSV sparades för varje 30 s-buffertsegment och raderades
  aldrig, trots att buffertfilmen raderas efter 2/5 min. Nu sparas
  CSV först när segmentet låses/behålls och kastas annars med
  segmentet. OBS: CSV-filer från tidigare versioner ligger kvar i
  `Download/SpeedCamGPS` och får raderas manuellt.
- **Halvfärdiga paket städas (medel):** misslyckades något mitt i
  paketbygget lämnades en ensam filmkopia utan rapport/kontrollsumma.
  Nu tas allt bort vid fel, filer är osynliga (IS_PENDING) tills de
  är färdigskrivna, tom film ger fel i stället för tomt paket, och
  mappnamnet har millisekunder så två paket samma sekund inte blandas.
- **Delning (medel):** ClipData sätts så mottagarappen får
  läsbehörighet till alla filer i paketet, inte bara den första.
- **Rapporten är ärligare (låg):** ny rad säger om filmen har inbränd
  HUD eller är ett original utan HUD; snitthastigheten är tidsviktad
  (inte sampelmedel) och okänd vid enbart GPS-gap; sträckan märks
  ungefärlig; samplingsgränserna står i rapporten.
- **G-toppen mellan GPS-sampel (medel):** G-kraft skrevs bara som
  ögonblicksvärde vid GPS-uppdatering (~1/s), så ryck mellan samplen
  missades i telemetri/bevisklipp. Nu skrivs toppen sedan förra
  samplet. Saknas sensor blir fältet tomt i stället för falsk 0.

### Billing

- **Återanslutning efter disconnect (medel):** bröts Play-anslutningen
  var köp/återställ döda till appomstart, eftersom start() returnerade
  direkt när en klient fanns. Nu återansluter nästa start/köp/återställ.
- Pending purchases använder nya `PendingPurchasesParams`-API:t
  (gamla anropet är deprecated i Billing 7.1.1).
- Köpknappen skiljer på "prisfrågan pågår" och "produkten finns inte"
  i stället för att alltid påstå det senare vid långsam anslutning.

## Tester

- Före: 169 enhetstester gröna (verifierad baslinje).
- Efter: **177 gröna** (8 nya: sessionsfångat buffertfönster,
  kvalitetscap, sent segment i 5-minutersfönster, trång CSV-matchning,
  matchtid ur register, HUD-detektering i filnamn, tidsviktad
  snitthastighet, G-toppspårning; mappnamnstest uppdaterat).
- Syntaxkontroll mot android.jar: inga syntaxfel, bara förväntade
  olösta AndroidX-/Billing-referenser lokalt. Billing-API:t och
  CameraX-kvalitetslistan verifieras på riktigt först i GitHub
  Actions-bygget. Inget köp är testat mot Play, inget verifierat på
  telefon.

## Telefontest

1. Pro på (testupplåsning), buffert 5 min, Alla linser om stöds:
   kör >3 min, tryck SPARA – alla linsfiler från fönstret ska låsas
   och få HUD, även sent avslutade.
2. Stäng av testupplåsningen mitt i 5-minutersbufferten: segment
   2–5 min gamla ska ligga kvar tills sessionen slutar.
3. Buffert 3 min utan händelse: inga nya `SpeedCam_GPS_*.csv` i
   `Download/SpeedCamGPS` för raderade segment. SPARA ska ge CSV för
   låsta segment.
4. Bevisklipp från låst EDITED-film: rapportens telemetriperiod ska
   stämma med filmen (inte grannsegmentet), HUD-raden ska säga Ja.
   Från låst original ska den säga Nej.
5. Dela paketet till t.ex. mejl/filer: alla tre filerna ska följa med
   och gå att öppna hos mottagaren.
6. Gratis (testupplåsning av): Max/Alla linser/buffert 5 min låsta 🔒,
   inspelning max 1080p.

Oförändrat: manuell REC stoppas aldrig av ryck, HUD-märkning (v10.34),
fokus (v10.33), bakgrundsfixen v10.30 väntar fortfarande. Riktig
betalning kräver fortfarande Play-konto/produkt/signerad AAB
(docs/PRO.md) och testupplåsningen ska bort före publicering.

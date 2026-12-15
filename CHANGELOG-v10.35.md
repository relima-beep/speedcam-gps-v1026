# SpeedCam GPS v10.35-pro

SpeedCam Pro-grunden: bevisklipp som unik Pro-funktion, lås på
maxinställningarna och köpflöde förberett för Google Play Billing.
10.30 är fortfarande reserverad för bakgrundsfixen.

## Bevisklipp (Pro)

- Tryck på en **låst** film 🔒 i filmlistan → **Skapa bevisklipp**.
  Paketet skapas i `Download/SpeedCamGPS/Bevis/<datum-tid>/` med:
  - kopia av filmen (med inbränd HUD om det är HUD-kopian som valts),
  - `rapport.html` med tidsstämpel, längd, filstorlek,
    **SHA-256-kontrollsumma** av videofilen, GPS start/slut,
    max-/snittshastighet, högsta G-kraft, sträcka och ruttbild,
  - `telemetri.csv` med rådata, om matchande CSV hittas.
- Telemetrin matchas mot filmens sluttid. Saknas den säger rapporten
  det rakt ut i stället för att gissa. G-kraft skrivs nu även i
  telemetri-CSV:n (ny kolumn `g_force`), så framtida klipp redovisar
  G-toppen; äldre CSV utan kolumnen ger ärligt "saknas".
- Paketet kan delas direkt via Androids delningsmeny.
- Kontrollsumman visar att filen är oförändrad sedan paketet
  skapades – rapporten lovar inget juridiskt bevisvärde.

## Pro-lås på maxinställningar

Gratis: upp till Hög kvalitet (1080p), en baklins (+ front som
förut), buffert 2 minuter. Pro låser upp:

- **Max-kvalitet (4K)** i Kamera-inställningarna,
- **Alla linser samtidigt**,
- **Buffert 5 minuter** (nytt val under Dashcam; 2 minuter gratis),
- **Bevisklipp**.

Låsta val syns med 🔒 PRO i inställningarna och leder till
Pro-skärmen i stället för att aktiveras. Sparade val över
gratisgränsen raderas inte: de behålls men används på gratisnivå
tills Pro aktiveras, då gäller de igen automatiskt. Buffertens
radering, låsning vid SPARA/ryck och sessionsslut använder den
effektiva buffertlängden, och statusraden/knappen visar 2 eller
5 MIN.

## Pro-grund och betalning

- Ny **SpeedCam Pro**-post i inställningarna med Pro-skärm: vad Pro
  ger, status, pris från Google Play när produkten finns, **Köp** och
  **Återställ köp** via Play Billing Library 7.1.1 (produkt-id
  `speedcam_pro`, engångsköp). Köpet verifieras vid start och cachas
  lokalt så Pro fungerar offline. Väntande betalningar låser inte
  upp förrän de är betalda.
- **Testupplåsning (utveckling)** på Pro-skärmen låser upp allt utan
  köp så Pro kan testas nu. Den ska tas bort/döljas före publicering.
- Riktig betalning kräver Play-utvecklarkonto, produkten skapad i
  Play Console och signerad AAB – exakt vad Oleg själv måste göra
  står i `docs/PRO.md`. Fram till dess säger köpknappen ärligt att
  produkten inte hittades hos Google Play.

Oförändrat: buffertreglerna i övrigt, HUD-märkning (v10.34), fokus
(v10.33), manuell REC stoppas aldrig av ryck, bakgrundsfixen v10.30
väntar fortfarande.

## Tester

169 enhetstester gröna lokalt (147 gamla + 22 nya: `ProLogicTest`
10 – entitlement, lås per inställning, nedgradering, buffertfönster
2 mot 5 min; `EvidenceLogicTest` 12 – CSV-parsning inkl. gammal
formatvariant, statistik, SHA-256 kända värden, CSV-matchning,
rapportinnehåll/escaping/ärlig saknad telemetri). Syntaxkontroll mot
android.jar: inga syntaxfel, bara förväntade olösta AndroidX-/
Billing-referenser lokalt. Full APK byggs i GitHub Actions – det är
också första riktiga kontrollen av Billing-beroendet. Inget är
verifierat på telefon och inget köp är testat mot Play.

## Telefontest

1. Inställningar → SpeedCam Pro: status Gratis, köpknappen säger
   ärligt att produkten inte hittades hos Play.
2. Kamera-inställningar: Max och Alla linser visar 🔒 PRO; välj ett
   låst val och spara → Pro-skärmen öppnas, valet sparas inte.
3. Dashcam: Buffert 5 minuter visar 🔒 PRO.
4. Pro-skärmen → Testupplåsning: status visar testupplåst, låsen
   försvinner, Max/Alla linser/buffert 5 min går att välja,
   knappen visar STARTA BUFFERT (5 MIN).
5. Buffert 5 min: segment äldre än 2 min ligger kvar; SPARA låser
   upp till 5 min före + 10 s.
6. Låst klipp i filmlistan → Skapa bevisklipp: paket i
   Download/SpeedCamGPS/Bevis/ med film + rapport.html; öppna
   rapporten och kontrollera hastighet/G/rutt/SHA-256. Dela paketet.
7. Stäng av testupplåsningen: låsen är tillbaka, sparade Pro-val
   används på gratisnivå men finns kvar i inställningarna.

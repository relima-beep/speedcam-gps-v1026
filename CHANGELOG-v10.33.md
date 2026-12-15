# SpeedCam GPS v10.33-fokus

`versionCode 40`, applicationId oförändrat (`com.speedcam.gps.stabilizertest`).
Version 10.30 är fortfarande reserverad för bakgrundsfixen, som väntar
enligt Olegs besked och inte rörs av den här versionen.

## Nytt: autofokus på mitten + tryck för fokus

Olegs önskemål: kameran ska autofokusera på det som är i mitten hela
tiden, man ska kunna trycka på skärmen för att välja fokuspunkt, och
bilden ska inte kunna ligga ofokuserad länge som förut.

### Så fungerar det
- **Kontinuerlig mittfokus (standard).** Huvudlinsen får en
  fokus-/exponerings-/vitbalanspunkt i bildens mitt
  (CameraX `FocusMeteringAction`, AF+AE+AWB, utan auto-cancel) som
  upprepas var tredje sekund, plus kamerans kontinuerliga video-AF
  (`CONTROL_AF_MODE_CONTINUOUS_VIDEO`) där linsen stöder det. Fokus
  kan alltså inte fastna på fel avstånd längre än några sekunder.
  Front- och extralinser (Alla linser) får samma mittpunkt där det
  går, utan att concurrent-bindningen ändras.
- **Tryck för fokus.** Tryck på förhandsvisningen sätter fokus där du
  trycker, med en gul ring på tryckpunkten som bleknar bort och
  status `◎ FOKUS TRYCK`. Efter 5 sekunder utan nytt tryck återgår
  fokus automatiskt till mitten. Knappar och paneler tar sina egna
  tryck först, så befintliga kontroller påverkas inte; tryck på
  selfie-PiP:n och på svart skärm ignoreras.
- **Inställning Fokus** under Kamera-inställningarna:
  *Mitten (kontinuerlig) + tryck* (standard) eller
  *Auto (kamerans vanliga) + tryck*. I Auto-läget omfokuserar appen
  inte på mitten, men tryckfokus fungerar likadant och släpps tillbaka
  till kamerans auto efter 5 sekunder. Aktivt fokusläge visas i
  statusraden (`◎ FOKUS MITTEN` / `◎ FOKUS AUTO` / `◎ FOKUS TRYCK`).
- **Robusthet.** Fokusåtgärder som misslyckas eller avbryts (t.ex. vid
  lins- eller segmentbyte) sväljs alltid – nästa omfokusering eller
  nästa bindning tar om det. Omfokusering sker direkt efter
  kamerabindning/linsbyte och vid inspelningsstart (utan att störa ett
  pågående tryckfokus), och fokusloopen pausas när appen lämnar
  förgrunden.
- Oförändrat: buffert med 2-minutersradering och SPARA-låsning,
  manuell REC stoppas aldrig av ryck, HUD inbränt i alla klipp,
  miniatyrer, Alla linser, stabilisering och bildkvalitet.

## Tester
- 133 enhetstester (125 gamla + 8 nya för fokuslogiken: mittfokus
  direkt och var tredje sekund, tryckfokus i 5 s och återgång till
  mitten, nytt tryck förlänger, Auto-läget släpper tryckfokus utan
  mitt-omfokusering, lägesbyte/bindning tvingar fram fokus,
  inspelningsstart stör inte tryckfokus, koordinatklämning och
  etiketter), gröna lokalt med Kotlin/JUnit. GitHub Actions kör dem
  vid varje push.
- Syntaxkontroll mot android.jar: inga syntaxfel (bara förväntade
  unresolved-referenser för AndroidX/Media3 lokalt).

## Testchecklista på telefonen
1. Rikta kameran mot något nära, sedan mot något långt bort (eller
   tvärtom): bilden ska hitta fokus på mitten inom några sekunder
   utan att du rör skärmen, och statusraden visar `◎ FOKUS MITTEN`.
2. Tryck på något vid sidan av mitten (t.ex. en skylt nära kanten):
   gul ring visas där, status `◎ FOKUS TRYCK`, och det du tryckte på
   blir skarpt. Vänta 5 sekunder: fokus återgår till mitten.
3. Starta buffert/inspelning och upprepa punkt 1–2 under inspelning:
   fokus ska följa mitten respektive tryckpunkten även i filmen.
4. Byt lins (LINS-knappen) och kontrollera att fokus hittar mitten
   direkt efter bytet.
5. Ställ Fokus på *Auto* i Kamera-inställningarna: ingen
   mitt-omfokusering, men tryckfokus ska fortfarande fungera och
   släppas efter 5 sekunder.

## Begränsningar
- Hur snabbt och träffsäkert fokus hittar rätt beror på telefonens
  kamera och ljus; enhetstesterna bevisar logiken, inte
  kamerabeteendet på S23+. Det är inte verifierat på telefon ännu.
- Mittpunkten är bildens mitt – är motivet vid sidan behöver du
  trycka på det (eller det blir skarpt först när det hamnar i mitten).
- Front-/extralinser får mittfokus men ingen egen tryckpunkt; tryck
  styr alltid huvudlinsen.
- Bakgrundsinspelning med släckt skärm är fortfarande overifierad
  (v10.30-fixen väntar) – det ändras inte av den här versionen.

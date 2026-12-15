# SpeedCam GPS v10.32-buffertfix

`versionCode 39`, applicationId oförändrat (`com.speedcam.gps.stabilizertest`).
Version 10.30 är fortfarande reserverad för bakgrundsfixen, som väntar
enligt Olegs besked och inte rörs av den här versionen.

## Fix: bufferten omkodar inte längre segment som ändå ska raderas

Fynd vid kodgranskning av v10.31: med standardinställningarna (HUD på,
behåll original på) köades varje 30-sekunders buffertsegment direkt för
omkodning med inbränd HUD – även segment som skulle raderas efter
2 minuter. Med Alla linser blev det en export per lins och segment i en
sekventiell kö. Exportkopian registrerades dessutom först när exporten
var klar, med den tidpunkten som start för 2-minutersfönstret, och blev
den klar efter att bufferten stoppats registrerades den som icke-buffert
och raderades aldrig av buffertregeln. Telefontestet "gamla segment
försvinner efter 2 min" kunde därför se trasigt ut fast buffertlogiken
var rätt, och lång körning riskerade växande exportkö, värme och lagring.

### Så fungerar det nu
- **Olåsta buffertsegment omkodas inte direkt.** Original + HUD-sampel
  väntar i en lista kopplad till segmentets URI och sluttid. Samma regel
  för huvudlins, frontkamera och extralinser (Alla linser).
- **Vid låsning exporteras de.** Tryck på **💾 SPARA** eller ett
  ordentligt ryck låser upp till 2 min före + 10 s efter som förut, och
  de låsta segmenten köas då för HUD-export – låsta klipp får alltså
  fortfarande allt inbränt (hastighet, GPS, rutt, G-kraft, tidsstämpel).
- **Utgångna olåsta segment kastas oomkodade.** Efter 2 minuter raderas
  originalfilerna och deras väntande sampel/poster kastas samtidigt.
  Städning körs vid segmentavslut, efter varje exportcallback, vid
  sessionsstart och vid sessionsslut – inte bara när huvudlinsens
  segment avslutas under aktiv buffert.
- **Exportkopior ärver segmentets tid och buffertägande**, fångat vid
  segmentet i stället för vid exportens slut. En fördröjd export får
  inget nytt 2-minutersfönster, och en kopia som blir klar efter
  buffertstopp låses/raderas ändå tillsammans med originalet.
- **Manuellt stopp behåller fönstret:** stoppar du bufferten själv låses
  och exporteras de väntande segmenten inom 2-minutersfönstret. Vid
  autostopp exporteras de olåsta med ursprunglig tid och raderas av
  buffertregeln när de passerar fönstret (vid nästa städning).
- Oförändrat: manuell REC utan buffert stoppas aldrig av ett ryck
  (segmentet låses bara), autostartad inspelning behåller incidentstopp
  efter 10 s, parkering sin 30 s-regel, och alla låsta/manuella/
  parkerings-/incidentklipp exporteras direkt med inbränd HUD som förut.
  Loop-rensningen rör aldrig ett original som väntar på lås/export.

## Tester
- 125 enhetstester (117 gamla + 8 nya för uppskjuten export: olåst
  buffertsegment exporteras inte direkt, låst/icke-buffert exporteras
  direkt, låst väntande segment exporteras exakt en gång, Alla linser
  delar samma regel, utgånget väntande segment kastas oomkodat,
  sessionsslut behåller bara segment inom fönstret, exportkopia ärver
  tid/ägande och raderas efter 2 min, låst kopia raderas aldrig),
  gröna lokalt med Kotlin/JUnit. GitHub Actions kör dem vid varje push.
- Syntaxkontroll mot android.jar: inga syntaxfel (bara förväntade
  unresolved-referenser för AndroidX/Media3 lokalt).

## Testchecklista på telefonen
1. Starta bufferten och låt den gå **5 minuter utan händelse**: i
   filmlistan ska högst cirka 2 minuter buffertfilm finnas kvar, och
   ingen växande kö av HUD-exporter ska synas under körningen.
2. Tryck **💾 SPARA**: status visar `🔒 SPARAR +10s`, och de låsta
   segmenten (före + efter) ska finnas kvar med inbränd HUD och
   miniatyr efter ytterligare 2 minuter.
3. Stoppa bufferten själv med **STOPPA BUFFERT**: de senaste
   2 minuterna ska finnas kvar låsta med inbränd HUD.
4. Stäng av buffertläget, starta manuell REC och ryck ordentligt:
   segmentet låses men inspelningen fortsätter förbi 10 sekunder.
5. Med **Alla linser** (om det stöds på telefonen): samma sak per lins –
   inga exportkopior av olåsta segment äldre än 2 minuter.

## Begränsningar
- Väntande HUD-sampel ligger i minnet: tvångsstopp eller att appen
  dödas mitt i bufferten kan göra att olåsta segment aldrig får
  HUD-export (originalfilerna finns kvar tills buffertregeln raderar
  dem vid nästa körning). Låsta klipp exporteras direkt vid låsning
  och påverkas inte.
- Vid autostopp kan olåsta exportkopior inom fönstret ligga kvar tills
  nästa städning (nästa session/export), eftersom ingen timer kör när
  appen är avstängd.
- Bakgrundsinspelning med släckt skärm är fortfarande overifierad
  (v10.30-fixen väntar) – det ändras inte av den här versionen.
- Inget av detta är verifierat på telefon ännu; enhetstesterna bevisar
  logiken, inte kamerabeteendet på S23+.

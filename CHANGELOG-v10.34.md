# SpeedCam GPS v10.34-hud

Grundlig granskning av HUD-inbränningen efter Olegs känsla att HUD:n
kanske inte brändes in ordentligt på alla filmer. Varje inspelningsväg
granskades: manuell REC, segmentbyte, buffert (SPARA/ryck/STOPPA
BUFFERT/+10 s), autostart, parkering, incident under manuell REC,
frontkamera, extralinser, exportfel och inställningskombinationer.

## Fynd och fixar

- **Original och HUD-kopia såg likadana ut i filmlistan.** Med
  standardinställningarna behålls originalet (utan HUD) bredvid
  EDITED-kopian (med HUD), men originalet saknade märkning – lätt att
  öppna fel film och tro att HUD saknas. Nu märks varje film ärligt:
  `✓ HUD INBRÄND`, `ORIGINAL · UTAN HUD`,
  `ORIGINAL · ⏳ HUD EXPORTERAS`, `ORIGINAL · HUD VID LÅS/SPARA` eller
  `ORIGINAL · ⚠ HUD-EXPORT MISSLYCKADES`, med förklarande rad överst
  i listan.
- **Sent avslutade front-/extralinsfiler kunde missa lås och export.**
  Avslutades front/extralins efter att buffertfönstret låsts
  (SPARA/ryck) eller sessionen stoppats, väntade filen som olåst
  buffert och raderades efter 2 minuter utan HUD-export, trots att
  händelsen sparades. Nu känner segmentet igen sin session och
  låshändelsen och exporteras direkt, låst vid manuellt stopp.
- **Exportfel var tyst.** Misslyckades HUD-exporten syntes bara en
  toast; originalet låg kvar utan HUD utan märkning. Nu försöker appen
  en gång till enklare (utan digital stabilisering, H.264 i stället
  för H.265) och märker annars originalet beständigt i filmlistan.
- **EDITED påstod HUD även för ren stabiliseringsexport.** Med HUD
  avstängd men stabilisering på märktes kopian ändå `HUD`. Exportkopior
  får nu `_HUD`/`_NOHUD` i filnamnet och märks därefter.
- **Incident låste bara huvudlinsens original.** Front/extralinser och
  redan klara HUD-kopior av föregående segment förblev olåsta och kunde
  loop-raderas. Nu låses allt registrerat från föregående+aktuellt
  segment.
- **Stabiliseringsanalysen blockerade exportkön.** En bildruta var
  33 ms analyserades sekventiellt per lins/segment, så HUD-kopian kunde
  dröja långt efter inspelningen. Nu analyseras högst ~450 bildrutor
  oavsett segmentlängd.

Oförändrat: HUD på som standard för alla startorsaker, olåsta
buffertsegment kastas oomkodade efter 2 min (v10.32), manuell REC
stoppas aldrig av ryck, bakgrundsfixen v10.30 väntar fortfarande.

## Tester

147 enhetstester gröna lokalt (133 gamla + 14 nya i
`HudExportLogicTest`: exportbeslut per väg, sent avslutade filer,
incidentlås av alla linser/kopior, ärlig märkning, omförsök,
analyssteg). Full APK byggs i GitHub Actions. Inget är verifierat på
telefon ännu – särskilt att Media3-exporten verkligen bränner in HUD
på Olegs S23+ kan bara telefontest avgöra.

## Telefontest

1. Spela in manuellt 30 s, stoppa. I filmlistan ska originalet märkas
   `ORIGINAL · ⏳ HUD EXPORTERAS` och sedan finnas en EDITED-film märkt
   `✓ HUD INBRÄND` – öppna den och se hastighet/GPS/G/tidsstämpel.
2. Buffert: kör 1 min, tryck 💾 SPARA, vänta 10 s+. Låsta EDITED-filmer
   med HUD ska finnas för huvudlins (och front/extralinser om på).
3. STOPPA BUFFERT själv: senaste 2 min ska finnas låsta med HUD.
4. Parkering/autostart om på: EDITED-film med HUD och rätt märkning.
5. Ingen film ska sakna märkning; en film utan HUD ska alltid säga det.

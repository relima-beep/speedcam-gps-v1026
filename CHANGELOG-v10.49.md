# v10.49-pipgeometri (versionCode 56)

Olegs telefontest av v10.48: PiP-exporten lyckades (FULL, en film,
✓ PiP) men ingen front syntes i filmen, och appens filmvisning
visade stående film i vänstra halvan med grått till höger.

## Rotorsak PiP (bevisad mot Media3 1.6.1-källkoden)

DefaultVideoCompositor: första registrerade källan är primär och
ritas ÖVERST ("the first registered source is on the very top").
Androids VideoCompositorSettings-guide: "Use the first sequence
as the overlay", andra sekvensen är bakgrund. v10.44–v10.48 hade
bakfilmen som sekvens 0 – baken ritades ovanpå fronten och täckte
den helt. Geometrin (skala/ankare/utdatamått) var korrekt räknad;
ritordningen var felet.

Exempel Olegs värden: bak 1920×1080 rot 90 = visning 1080×1920,
front 1920×1080 rot 270 = 1080×1920. Utdata 1080×1920, front-ruta
324×576, vänster 729, topp 27, höger 1053, botten 603 – innanför
bilden uppe till höger. Den ritades bara under bakfilmen.

## Fixar

- **Sekvensordning:** front sekvens 0 (overlay, överst), bak
  sekvens 1 (bakgrund, full bild + ljud). getOutputSize returnerar
  bakens mått (inputSizes[1]). Primären (fronten) styr
  tidsstämplarna: gap fyller ut till bakens längd om fronten är
  kortare, alpha 0 efter frontens slut.
- **Appvisning:** film visas centrerad i rätt aspekt (rotation
  inräknad) på svart bakgrund i stället för vänsterställd
  MATCH_PARENT×330dp med grå yta.
- **Segmentrace:** front/extra startas inte om in i gamla
  segmentets state om de finaliserar före baken vid 60 s-roll.
- **Ny instans under bakgrundsinspelning** skriver inte över
  notishandlers och stoppar inte tjänsten/sessionen.
- **FGS-typer** bara för beviljade behörigheter (nekad
  mikrofon/plats kraschade tjänsten efter ~5 s).
- **Foreground service startas vid REC-tryck**, inte först vid
  Start-eventet.
- **Frontoriginalet skyddas** mot buffert-/looprensning under
  hela PiP-exporten; indexpost tas bara bort om filraderingen
  verkligen lyckades; pipIncluded kräver verklig komposition.

## Verifiering

335/335 enhetstester gröna lokalt (nya: sekvensordning, Olegs
rotationsfall, rotation 0/90/180/270 för bak+front, frontgap,
visningsaspekt). Hela appkällan kompilerad lokalt mot riktiga
Media3 1.6.1/CameraX 1.4.1-klasser + android.jar API 35 – rent
(BuildConfig-stub). Actions-bygget och telefontest återstår:
dubbelinspelning stående → front synlig uppe till höger i filmen,
ljud kvar, appvisning centrerad; därefter 2 min släckt skärm.

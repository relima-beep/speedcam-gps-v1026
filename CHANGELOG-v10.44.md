# v10.44-pipfix (versionCode 51)

Olegs telefontest av v10.43 (2026-12-17): i EDITED-filmen från
02:22 syntes **bara frontkameran** – bakfilmen saknades helt.
PiP ska vara bakfilmen i full bild med HUD och fronten som liten
bild (~30 % bredd) uppe till höger.

## Rotorsak

Kompositionen byggdes med frontfilmen som första sekvens
(ljudlös) och bakfilmen som andra, båda via de gamla
listkonstruktörerna `EditedMediaItemSequence(listOf(...))` som
deklarerar ljud+video för båda sekvenserna. Första sekvensen är
kompositionens primära sekvens – den styr utdatastorlek, längd
och ljud – så den ljudlösa fronten blev primär och bakfilmen
försvann ur resultatet. Skala/ankare var dessutom fasta värden
utan koppling till filmernas verkliga mått.

## Fix

- Bakfilmen är nu sekvens 0 via
  `EditedMediaItemSequence.withAudioAndVideoFrom(...)` (primär,
  ljud+video, full bild med uttrycklig skala 1 och centrerade
  ankare). Frontfilmen är sekvens 1 via `withVideoFrom(...)`,
  enbart video utan ljud.
- Utdatastorleken är bakfilmens (`inputSizes[0]`).
- Frontens skala/ankare räknas av nya
  `PipLogic.compositorGeometry(...)` ur bak- och frontfilmens
  verkliga mått: ~30 % av bakfilmens bredd, aspekt bevarad,
  uppe till höger med marginal, höjdtak som förut.
- Fallback förstärkt: misslyckas PiP-exporten (fel eller
  startfel) körs samma jobb om en gång **utan PiP** i
  exportören, så resultatet aldrig blir bara fronten eller
  ingen HUD-kopia. PiP med samma URI som bakfilmen ignoreras.

## Tester

- Nya enhetstester för kompositörgeometrin: sekvensordning
  (bak 0, front 1), utdata = bakfilmens storlek liggande och
  stående, front 30 % bredd uppe till höger med marginal,
  mindre frontfilm ändrar varken utdata eller rutbredd,
  ogiltiga mått.
- Hela enhetstestsuiten körd lokalt (se rapporten vid
  uppladdning för antal).

## Telefontest som återstår

Ny dubbelinspelning: EDITED-filmen ska visa bakfilmen i full
bild med inbränd HUD och frontkameran som liten bild uppe till
höger. Separata original och frontens egen HUD-kopia ska finnas
kvar som förut.

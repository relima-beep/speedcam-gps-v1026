# v10.41-fixpaket (versionCode 48)

Fixpaket efter Olegs telefontest 2026-12-16 kväll: bufferten låste
segment om och om igen under gång (EDITED-filmer var 2–3:e minut,
671 MB på en kvart), bilden var dålig vid skakningar i mörker och
PARKERINGSVAKT-texten klipptes i knappen. **Inget uppladdat ännu** –
filista och antal godkännandekort rapporteras separat.

## Incidentdetektorn mycket mindre känslig

- Direkt incident bara vid mycket kraftig stöt: cirka 5,9 g med stor
  snabb förändring (var cirka 4,6 g).
- Annars krävs ett starkt ryck (cirka 4,5 g, var 3,5 g) bekräftat av
  **två** ytterligare höga värden (cirka 3,7 g) inom 500 ms – ihållande
  kraft, inte en enstaka skaktopp. Fall + nedslag kräver cirka 4,9 g
  plus samma dubbla bekräftelse.
- Spärrtid mellan incidenter 60 s (var 20 s): högst en låsning per
  minut även på skakig sträcka.
- Olegs regler orörda: ordentligt ryck krävs, manuell REC stoppas
  aldrig av ett ryck, SPARA låser fortfarande direkt.
- Nytt test simulerar 3 minuters gång med telefonen i handen
  (stegtoppar upp till cirka 3,9 g): noll incidenter. Riktigt ryck
  och mycket kraftig stöt triggar fortfarande.

## Buffertsegment 60 sekunder

- `BufferLogic.SEGMENT_MS` 30 s → 60 s: hälften så många filer.
  Buffertfönstret (2 min gratis / 5 min Pro) och "+10 s efter" är
  oförändrade; låsning täcker fortfarande hela fönstret.
- Dashcam-notisen uppdaterad på alla 16 språk, README likaså.
  Parkeringseventets egen 30 s-regel är orörd.

## Bildstabilitet vid skak/mörker

- Mittomfokusering var 6:e sekund (var 3:e): mindre fokusjakt.
  Kamerans kontinuerliga video-AF sköter finjusteringen däremellan.
- Vid kraftig rörelse (accelerometer ≥ cirka 1,8 g senaste sekunden)
  skjuts periodisk omfokusering upp tills det lugnat sig; första
  fokuseringen efter kamerabindning och tryckfokus påverkas inte.
- EIS/OIS var redan påslaget där linsen stöder det (v10.31) och är
  orört – statusraden visar aktiv stabilisering.
- Kamera-notisen uppdaterad på alla 16 språk ("var sjätte sekund").

## PARKERINGSVAKT-knappen

- Texten bröts till två rader och andra raden klipptes av knappens
  fasta höjd. Nu en rad med mindre text (9 sp), ellips vid långa
  översättningar i stället för klippning, och andra knappraden är
  46 dp hög. Linsknappen får fortfarande vara flerradig.

## Tester

- **212/212 enhetstester gröna** lokalt (209 före, +3 nya: gångskakning
  triggar aldrig, skak skjuter upp omfokusering, segmentlängd 60 s;
  incident-/fokus-/segmenttester uppdaterade till nya värden).
- Syntaxkontroll av all main-kod mot android.jar: inga nya fel;
  förväntade unresolved AndroidX/Media3/Billing lokalt.
- **Inte verifierat:** Actions-bygge och telefontest. På telefonen
  återstår att se: gång med buffert låser ingenting, rejält ryck
  låser fortfarande, 60 s-segment i filmlistan, lugnare fokus i
  mörker/skak och hela PARKERINGSVAKT-texten synlig.

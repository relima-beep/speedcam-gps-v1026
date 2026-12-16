# v10.42-dubbletter (versionCode 49)

Dubblettfix efter Olegs telefontest 2026-12-16 23:49: en liten
parkeringsinspelning syntes som fyra filer i telefonens filhanterare
(Videor, 116 MB) – samma original tre gånger med exakt samma storlek
(35,67 MB) plus EDITED-kopian. En inspelning ska bli max original +
HUD-kopia. **Inget uppladdat ännu** – filista och antal
godkännandekort rapporteras separat.

## Grundorsak

I koden finns bara ett ställe som kopierar originalet med samma
filnamn och storlek: bevisklippspaketet
(`MainActivity.buildEvidencePackage`), som lägger en filmkopia i
`Download/SpeedCamGPS/Bevis/<datum-tid>/`. Filhanterarens Videor-vy
räknar in kopior från både Movies och Download, så original +
bevisklippskopia/kopior ser ut som dubbletter av samma film. Det
saknades dessutom vakter mot dubbelarbete: bevisklipp kunde startas
igen medan kopieringen pågick, samma segment kunde köas för
HUD-export flera gånger och ett dubbelt Finalize-event hade
registrerat/exporterat samma fil igen. Segmentindexet deduplicerade
redan på URI vid registrering, men inte vid läsning.

## Fix

- **Bevisklipp:** ett paket i taget – dubbeltryck medan kopieringen
  pågår ger beskedet "Bevisklipp skapas redan…" (alla 16 språk) i
  stället för ett andra paket med en andra filmkopia.
- **HUD-export:** samma original köas aldrig två gånger samtidigt
  (`enqueueExport` kontrollerar pågående exporter). Omförsöket efter
  ett misslyckande fungerar som förut.
- **Segmentavslut:** samma fil hanteras bara en gång, även om
  Finalize skulle levereras dubbelt – ingen dubbel registrering,
  export eller telemetri-CSV.
- **Segmentindex:** dubbla poster för samma URI slås ihop vid
  läsning (`DuplicateLogic.dedupeRecords`) utan att lås eller
  buffertägande tappas.
- **Städning av gamla dubbletter:** när filmlistan öppnas städas
  exakta dubbletter i appens egen filmmapp `Movies/SpeedCamGPS`
  (samma namn + storlek + längd; en post behålls – låst i första
  hand, annars registrerad, annars äldst). Låsta filer raderas
  aldrig, en grupp med flera låsta poster rörs inte alls, och
  bevisklippskopior i `Download/SpeedCamGPS/Bevis` rörs aldrig –
  de är avsiktliga kopior. Vill Oleg bli av med gamla
  bevisklippspaket raderas de manuellt i filhanteraren.
- Olegs regler orörda: manuell REC stoppas aldrig, låsta filmer
  behålls, HUD bränns in på alla filmer som förut.

## Tester

- **220/220 enhetstester gröna** lokalt (212 före, +8 nya i
  `DuplicateLogicTest`: tre identiska original städas till ett,
  låst post behålls/raderas aldrig, flera låsta rörs inte,
  bevisklippskopior i Download rörs aldrig, olika storlek/längd är
  ingen dubblett, okänd storlek/främmande filer städas aldrig,
  äldsta behålls utan registrering, indexposter slås ihop utan att
  tappa lås).
- Syntaxkontroll av all main-kod mot android.jar: inga nya fel;
  förväntade unresolved AndroidX/Media3/Billing lokalt.
- **Inte verifierat:** Actions-bygge och telefontest. På telefonen
  återstår att se: en parkeringsinspelning ger max två filer
  (original + EDITED) i Movies/SpeedCamGPS, gamla exakta dubbletter
  där försvinner när filmlistan öppnas, och ett bevisklipp ger exakt
  ett paket i Download/SpeedCamGPS/Bevis.

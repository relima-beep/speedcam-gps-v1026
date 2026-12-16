# SpeedCam GPS v10.38-fixpaket

`versionCode 45`, `versionName "10.38-fixpaket"`. 10.30 är fortfarande
reserverad för bakgrundsfixen. Fixpaket efter granskningen av v10.37
(språk/profiler/startguide): inga nya funktioner, bara fel som
enhetstesterna inte såg – process-global locale, aktivitets-recreate,
vakt-/inspelningstillstånd i minnet och ordningen saker skrivs vid
första start.

## Språk

- **Systemstandard fungerar igen efter explicit språkval.** Den löses
  nu från systemets konfiguration (`Resources.getSystem()`), aldrig
  från `Locale.getDefault()` som förra valet skrivit över. Tidigare
  fastnade t.ex. arabiska → Systemstandard på arabiska (även
  etiketten sa fel) tills appen tvångsstoppades. Datum/siffror följer
  telefonens locale.
- Språkbyte blockeras nu även när parkeringsvakten är aktiv, en
  HUD-export pågår eller front-/extralinsfilen fortfarande avslutas
  efter stopp – annars försvann vakt/exportskydd tyst vid
  aktivitets-recreate eller filen klipptes. Samma blockering gäller
  startguiden och profilbyte (inspelning + avslut), med tydlig toast
  om vad som måste göras först. Tillståndet kontrolleras om vid
  själva valet, om autostart/vakt/export hunnit börja medan dialogen
  var öppen.

## Startguide

- Guiden kan inte längre öppnas under inspelning/session, aktiv
  parkeringsvakt, pågående export eller front-/extralinsavslut.
- **Språk- och profilval är staged:** de tillämpas först vid Klart.
  "Hoppa över" ändrar verkligen ingenting längre (tidigare var språk
  och profil redan bytta). Guiden visas ändå på det valda språket
  under tiden, och steg 3:s förval läses ur den valda profilens
  sparade inställningar utan att profilen tillämpas i förväg.
  Tillståndet kontrolleras om vid Klart om något hunnit starta medan
  guiden var öppen.
- Guiden försvinner inte längre för alltid om första starten avbryts:
  billing-cachen (`pro_entitlement`, skrivs vid varje start även utan
  köp) räknas inte som befintliga data. Nyinstallation som dödas mitt
  i guiden får guiden igen vid nästa start; uppgradering med
  verkliga appdata tvingas fortfarande aldrig genom den.

## Profiler och parkeringsvakt

- **Vakten synkas vid profilbyte:** byter man till en profil med
  parkeringsläge av stängs en armerad vakt av (samma regel som i
  vaktinställningarna). Tidigare förblev sensorn armerad, ett ryck
  kunde starta parkeringsevent trots att profilen sa av, och
  autostart blockerades av den kvarglömda vakten. Profil med
  parkeringsläge på armerar inte vakten direkt; auto-vakten efter
  stillastående sköter det.
- Profil raderas inte längre direkt vid tryck på 🗑: bekräftelsedialog
  med profilnamnet (och vilken profil som blir aktiv om den aktiva
  raderas). Radering av aktiv profil blockeras under
  inspelning/avslut som ett profilbyte.

## Buffert

- **Städningen använder aldrig kortare fönster än sessionen som
  skapade segmenten.** Varje segmentpost (och väntande
  export/telemetri samt exportkopia) bär sessionens buffertfönster
  som golv. Tidigare kunde profilbyte till 2-minutersbuffert eller
  avstängd testupplåsning efter en autostoppad 5-minuterssession
  radera original/kopior som fortfarande köade för HUD-export.
  Källor som väntar på/pågår i export skyddas dessutom helt från
  både buffertstädning och loop-radering.

## RTL och notiser

- Hastighetsskylt, PiP, minikarta, G-mätare och ramtext använder
  `marginStart`/`marginEnd`, så marginalen hamnar på rätt kant även
  i arabiska (RTL) i stället för dikt mot skärmkanten.
- Notiskanalens namn/beskrivning översätts till valt språk och
  uppdateras vid språkbyte (tidigare alltid svenska).

## Tester

- 204 enhetstester gröna lokalt (193 tidigare + 11 nya: systemstandard
  oberoende av process-locale, billing-cache visar fortfarande
  guiden, staged guideförval, blockeringsbeslut för
  profil/språk/guide/radering, vaktsynk, nya strängar i alla språk,
  buffertstädningens fönstergolv och exportskydd).
- Syntaxkontroll mot android.jar: inga syntaxfel (förväntade
  unresolved AndroidX/Media3/Billing lokalt). Riktigt bygge sker i
  GitHub Actions; telefontest återstår.

## Ärliga begränsningar

- Förvalsprofilernas namn (Standard/Bil/Motorcykel/Parkering) skapas
  fortfarande vid första start, före guidens språkval: väljer man ett
  annat språk i guiden behåller orörda förval namnen på telefonspråket.
  Sparade namn byts medvetet inte av senare språkbyte.
- Översättningarna (även de 10 nya strängarna) saknar
  modersmålskontroll, som förut.
- Actions-bygget och telefontest återstår, särskilt: arabiska →
  Systemstandard ska ge telefonspråket direkt utan tvångsstopp;
  startguide under inspelning/med vakt på ska vägras och Hoppa över
  efter språk-/profilval ska lämna allt orört; vakt på + profilbyte
  till Bil ska stänga av vakten; nyinstallation som dödas mitt i
  guiden ska få guiden igen; autostoppad 5-minutersbuffert +
  profilbyte/testupplåsning av ska inte radera köade exporter;
  profilbyte direkt efter stopp med dubbelkamera ska vägras tills
  frontfilen avslutats.

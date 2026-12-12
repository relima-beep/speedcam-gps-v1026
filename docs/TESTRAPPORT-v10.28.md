# Testrapport SpeedCam GPS v10.28

Datum: 2026-12-12. Utförd av Juno på Olegs uppdrag ("gör ordentliga tester").

## Sammanfattning

- Enhetstester: **27 → 82**, alla gröna lokalt (Kotlin/JUnit, 0,14 s).
- Instrumenterade tester: **8 nya** (appstart, manifest, RecordingService,
  SegmentStore, inställningar). Syntaxkontrollerade lokalt; körs på emulator
  i Actions efter att Oleg klistrat in workflow-förslaget i `docs/TESTNING.md`.
- **13 buggar/svagheter hittades och fixades** (se nedan), varav 3 allvarliga.
- Ren logik extraherades ur MainActivity/fetchers till `AppLogic.kt`
  (exportbeslut, CSV, inställningsstandarder, hämtningsgrind) utan avsedd
  beteendeändring, så den går att testa.

## Vad som testats (enhetstester, 82 st)

| Område | Exempel på gränsfall |
|---|---|
| GPS-status | exakt på 5 s-gränsen, framtida tidsstämpel, utan hastighet |
| HUD-uppslagning | före första samplet, dubbla tidsstämplar, 324 000 uppslag på 3-timmarsinspelning (prestanda) |
| Incidentdetektor | exakt 34/28 m/s², bekräftelse exakt 250 ms vs 251 ms, enstaka stöt, gradvis stigning, NaN/oändligt/negativt, cooldown, reset, fritt fall + nedslag, 500 vilosampel |
| Segment/loop | exakt på gränsen, allt låst, noll-/negativ storlek, overflow med enorma filer, osorterad indata, minut-overflow |
| Ruttprojektion | NaN-dimensioner, alla sampel ogiltiga, en punkt centrerad, 3 600 punkter inom ramen |
| Hastighetsgräns | format (mph, SE-koder), korrupt/tvetydigt (`-50`, `50-70`, `50;70`), exakt marginal, cooldown-gräns, färskhet |
| Fartkameror | kända avstånd, antipod (NaN-skydd), kardinalbäringar, varningssteg exakt 200/500 m, sidokamera inom/utanför 60°, korrupta OSM-taggar |
| Autostart/parkering | exakt 15/3 km/h, ogiltig hastighet, bekräftelsegräns, avbrott vid rödljus, autostopp exakt 3 min, manuellt startad stoppas aldrig |
| Exportbeslut | alla kombinationer HUD/stabilisering; original raderas bara vid opt-out + lyckad + verifierad export |
| CSV | okänd hastighet = tomt fält (aldrig NaN/falsk 0), verklig 0 = `0.00`, punktdecimal |
| Inställningar | säkra standardvärden, stabila nycklar, ogiltiga värden → standard |
| Hämtningsgrind | minsta intervall, stillastående hämtar aldrig, NaN-förflyttning |

## Buggar hittade och fixade

Allvarliga:

1. **Exportkopia av incidentsegment var inte låst.** Om incidenten låste
   originalet medan exporten pågick registrerades exportfilen olåst och
   kunde loop-raderas. Fix: `SegmentStore.isLocked()` kontrolleras vid
   exportregistrering (bak + front).
2. **Ogiltig GPS-hastighet kunde autostarta/autostoppa.** Oändlig hastighet
   räknades som körning, negativ som stillastående. Fix: ogiltig hastighet
   behandlas som okänd i autostart, parkeringsvakt och hastighetsvarning.
3. **Ogiltiga sensorvärden förgiftade incidentdetektorn.** NaN gjorde nästa
   jämförelse meningslös och oändligt värde utlöste incident direkt.
   Fix: ogiltiga magnituder ignoreras helt.

Medel:

4. `parseMaxspeed("-50")` gav 50; `50-70`/`50;70` gav första talet. Nu okänt.
5. Loop-urvalet valde nollstorleksfiler för radering (frigör inget) och
   totalen kunde overflow:a med enorma filer. Båda fixade.
6. Segmenttid `minuter * 60_000` i Int kunde overflow:a. Nu Long.
7. Ruttprojektion med NaN-dimensioner gav NaN-punkter. Nu tom rutt.
8. Fartkameraavstånd vid antipod kunde bli NaN (sqrt av negativt). Klampat.
9. Varningssteg för negativt/NaN-avstånd gav "nära". Nu ingen varning.
10. Gammal fartkamerabanner blev kvar på skärmen vid GPS-bortfall.
    Döljs nu av HUD-tickern när GPS inte är live.
11. Fartkameror hämtades från Overpass även när varningen var avstängd.
    Hämtningen är nu grindad av inställningen.
12. Foreground service stoppades inte när aktiviteten förstördes.
    Stoppas nu i `onDestroy` (ny instans startar den igen vid behov).
13. `IncidentDetector.reset()` nollställde inte cooldown. Nu full reset.
    Dessutom: färskhetskontroller accepterade framtida tidsstämplar; CSV
    kunde innehålla `NaN` som hastighet. Båda fixade.

## Statisk genomgång (lint-liknande)

- Syntaxkontroll av alla källfiler mot android.jar: inga syntaxfel
  (444 förväntade unresolved-referenser för AndroidX/Media3/GMS som saknas
  lokalt). Instrumenterade tester syntaxkontrollerade med stubbar.
- `ChallengeEngine`, `EffectStudio`, `SpeedOverlay` används fortfarande inte
  av appen (död kod, låg allvarlighet – koppla in eller ta bort i v10.29).
- `transformer!!` i exportern och `maxOrNull()!!` i stabiliseringen är
  säkra i praktiken men värda att städa (låg).
- Loop-radering kan radera original vars export ännu står i kö (medel):
  exporten misslyckas då men originalet är borta. Kräver skydd av
  väntande exporter – föreslås till v10.29.
- Rotation under inspelning stoppar fortfarande inspelningen (känd
  begränsning, medel). Antimeridian-rutter (utanför Sverige) projiceras fel (låg).

## Vad som INTE kunnat testas här

- Riktig kamera (enkel/dubbel, segmentbyte, frontlucka), mikrofon, GPS i
  verklig körning, accelerometerns verkliga trösklar i bil, Media3-export
  på riktig video, Overpass-svar i fält, bakgrundsinspelning/skärmsläckning
  på Olegs telefon, batteriförbrukning för parkeringsvakt.
- Full Gradle-bygge lokalt (proxy blockerar Maven/Google) – GitHub Actions
  är byggvägen. Instrumenterade tester är ännu inte körda på emulator.

## Manuell testchecklista för Oleg (telefonen)

1. Installera senaste APK:n från Actions-artefakten.
2. Spela in 30 s med standardinställningar: original + export finns kvar,
   HUD med hastighet och rutt inbränd.
3. Stäng av HUD + stabilisering: ingen omkodning, originalet används direkt.
4. Sätt segment till 1 min, spela in drygt 2 min: två segment, status visar
   SEGMENT 2, ingen krasch vid bytet. Kontrollera frontvideon om dubbel på.
5. Skaka telefonen vanligt under inspelning: ingen incident. Rejält ryck:
   "STOPP OM 10s" och segment låst 🔒.
6. Kör en väg med känd gräns: skylten visar rätt värde; överträdelse med
   >5 km/h ger röd hastighet + pip. Flygplansläge: skylten visar `--`.
7. Kör förbi en känd fartkamera: banner vid ~500 m och ~200 m med avstånd.
8. Autostart på: börja köra – inspelning startar själv; parkera 3 min –
   autostopp. Manuellt startad inspelning ska inte autostoppas.
9. Parkeringsvakt på: ryck i bilen/telefonen – inspelning startar, låses,
   stoppar efter 30 s och återgår till vakt.
10. Lägg appen i bakgrunden/släck skärmen under inspelning: notisen syns
    och filmen fortsätter (rapportera om den dör – det varierar per telefon).
11. GPS inomhus: `GPS SÖKER`/`GPS GAMMAL`, aldrig falsk 0 km/h.

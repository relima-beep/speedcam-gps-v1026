# SpeedCam GPS v10.25 – kodgenomgång

Datum: 2026-12-12  
Granskad kod: `SpeedCam-GPS-v10.25/app/src/main/java/com/speedcam/gps/`  
Omfattning: 9 Kotlin-filer, cirka 1 688 rader. `MainActivity.kt` står för 935 rader.

> Detta är en statisk kodgenomgång. Koden har ännu inte kompilerats eller testats på en fysisk telefon i den här genomgången.

## Sammanfattning

Appen har kommit längre än en enkel prototyp. Den har fungerande byggstenar för CameraX-video, val av fysiska kameraobjektiv, samtidig front-/bakamera, GPS-HUD, G-kraft, vägminikarta via OpenStreetMap/Overpass, CSV-telemetri, Media3-export med inbränd HUD och en egen translationsbaserad videostabilisering.

Den viktigaste slutsatsen är ändå att nästa version bör vara en **stabiliserings- och säkerhetsversion**, inte en funktionsversion. De största riskerna handlar om att originalvideo kan tas bort efter omkodning, att långa inspelningar saknar foreground service och segmentering, att GPS/karta kan visa gammal data som om den vore aktuell, samt att projektet innehåller flera gamla dubbletter som lätt kan leda till att fel version ändras.

## Det som är bra

- Exporter körs sekventiellt i en kö i `StabilizedVideoExporter.kt`, vilket minskar risken för parallella Media3-exporter.
- Publicering av exporterad video använder `IS_PENDING`, så halvfärdiga filer inte behöver visas direkt.
- Vid exportfel behålls originalet och användaren får ett begripligt felmeddelande.
- Dubbelkamera faller tillbaka till enkelkamera om samtidig bindning misslyckas.
- Frontvideon sparas ärligt som separat fil i stället för att appen påstår att PiP-bilden är inbränd.
- Streamnyckeln i livestreaminställningarna sparas inte.
- Overpass har flera endpoints som reserv och kartan visar OpenStreetMap-attribuering.
- Stabilisering, HUD, minikarta och G-mätare är separerade i egna filer i stället för att allt ligger i `MainActivity`.

## Prioriterade fynd

### P0 – bör åtgärdas först

#### 1. Originalvideon tas bort efter lyckad HEVC-export

I `MainActivity.kt:694-699` raderas originalet om `useHevc` är på, vilket är standardvalet. Det motsäger kommentaren i `StabilizedVideoExporter.kt:25` om att originalet aldrig raderas.

Risken är inte bara lägre kvalitet efter omkodning till fast bitrate. Om HUD, karta, ljud eller stabilisering blir fel finns originalet inte längre kvar att göra om exporten från.

**Rekommendation:** Behåll alltid originalet som standard. Lägg till ett separat, tydligt val för att ersätta originalet, och verifiera exportens längd, ljudspår och filstorlek innan eventuell radering.

#### 2. Varje bakvideo kodas om, även när stabiliseringen är av

Bakvideon skickas alltid till exportern med `includeHud = true` (`MainActivity.kt:694`). Det betyder att appen alltid gör en Media3-omkodning efter inspelning, med värme, batteriförbrukning, väntetid och kvalitetsförlust som följd.

**Rekommendation:** Gör inbränd HUD till ett eget val. Om både stabilisering och HUD är av ska originalfilen användas direkt utan export.

#### 3. Långa inspelningar saknar dashcam-säker livscykel

Det finns ingen foreground service, ingen inspelning i segment och ingen loop-/lagringshantering. `onDestroy()` stoppar inspelningen (`MainActivity.kt:925-934`). Rotation, bakgrundskörning, processdöd eller ett avbrott kan därför påverka hela den pågående filmen.

**Rekommendation:** Inför segmenterad inspelning, till exempel 1, 3 eller 5 minuter per fil, samt foreground service med notis under inspelning. Incidenter bör låsa relevanta segment i stället för att bara stoppa inspelningen efter 30 sekunder.

#### 4. GPS och hastighet kan bli gamla utan att det syns

Om GPS-signalen försvinner behålls senaste hastighet, position och karta. Saknas hastighetsvärde i en location-uppdatering sätts hastigheten till 0 i stället för att markeras som okänd (`MainActivity.kt:116`). Det finns ingen ålderskontroll, noggrannhetsgräns eller utjämning.

**Rekommendation:** Visa tydligt `GPS söker…` eller `GPS gammal` när senaste position är för gammal, filtrera uppenbart dåliga punkter och använd en lätt utjämning för hastigheten.

#### 5. Den inbrända kartan är en stillbild från inspelningens slut

`captureMiniMap()` anropas när inspelningen är klar (`MainActivity.kt:691`) och samma bitmap används för hela den exporterade videon i `RecordedHudOverlay.kt`. Koordinater och hastighet uppdateras, men kartbilden följer inte färden.

**Rekommendation:** Rita kartan eller rutten utifrån HUD-samplena för varje tidsstämpel, eller byt stillbilden mot en ruttlinje som växer fram under videon.

### P1 – viktiga förbättringar

#### 6. Minikartan belastar Overpass onödigt och skickar exakt position

Kartan hämtar vägar när användaren flyttat sig mer än 220 meter **eller** när 45 sekunder gått (`RoadMiniMapView.kt:54-58`). Eftersom location-uppdateringar kommer ungefär varje sekund innebär det nya anrop även när telefonen står stilla. Vid långsam eller misslyckad hämtning kan flera gamla jobb köa på den enda worker-tråden. Vid fel rensas dessutom tidigare vägar bort.

Exakt position skickas till externa Overpass-servrar. Det bör vara tydligt för användaren.

**Rekommendation:** Hämta bara vid relevant förflyttning, cachea vägar lokalt, behåll senaste fungerande karta vid nätverksfel, avbryt eller ignorera föråldrade jobb och informera om positionsdelning till OpenStreetMap/Overpass.

#### 7. Kartans zoom beror på skärmdensitet

I `RoadMiniMapView.kt:134` multipliceras vybredden i pixlar med densiteten en gång till. Samma fysiska kartvy får därför olika geografisk zoom på olika telefoner.

**Rekommendation:** Definiera zoom i meter över vybredden och räkna skalan direkt från pixlar per meter.

#### 8. Stabiliseringen kan bli mycket tung för långa filmer

Analysen hämtar en bildruta var 33:e millisekund med `MediaMetadataRetriever` (`RecordingStabilizer.kt:70-75`). En tio minuters film innebär cirka 18 000 bildrutor före själva exporten. Det finns ingen progressindikator, avbrytknapp eller återupptagning om processen dödas.

Om analysen returnerar `null` kan exporten ändå presenteras som stabiliserad, eftersom meddelandet styrs av vald styrka och inte av om en stabiliseringseffekt faktiskt användes.

**Rekommendation:** Mät analyshastigheten på riktig hårdvara, överväg lägre analysfrekvens, visa progress, stöd avbrytning och rapportera ärligt om stabiliseringen hoppades över.

#### 9. HUD-uppslagningen skalar dåligt

`RecordedHudOverlay.kt:80` söker linjärt genom alla GPS-sampel för varje videobildruta. För långa filmer blir det onödigt mycket arbete under exporten.

**Rekommendation:** Använd binärsökning eller en pekare som flyttas framåt med presentationstiden.

#### 10. G-kraft och incidentdetektering är för grova för att lita på

G-värdet samplas bara när GPS uppdateras, ungefär en gång per sekund, så korta toppar missas. G-mätaren använder telefonens x/y-axlar utan orienterings- eller fordonskalibrering. Incidentlogiken bygger på fasta trösklar för total acceleration och kan både missa verkliga händelser och reagera på tapp eller kraftiga ryck.

**Rekommendation:** Sampla sensordata separat med tidsstämplar, lågpassfiltrera, kalibrera mot telefonens montering och lås incidentsegment i stället för att enbart stoppa efter 30 sekunder.

#### 11. Behörigheter och felhantering behöver en tydligare väg tillbaka

Alla behörigheter begärs direkt vid start. Om kameran nekas gör inspelningsknappen i praktiken ingenting eftersom `videoCapture` saknas. Om ljud eller position nekas får användaren ingen tydlig förklaring av vad som påverkas.

**Rekommendation:** Förklara varje behörighet i rätt sammanhang, visa status för kamera/ljud/GPS och ge en knapp för att försöka igen eller öppna appinställningarna.

#### 12. Telefonens egen stabilisering stängs alltid av

`makeVideoCapture()` försöker stänga av både elektronisk och optisk stabilisering (`MainActivity.kt:408-419`). Det kan vara rätt när appens egen efterstabilisering används, men om den är av får användaren sämre video än telefonen normalt skulle ge.

**Rekommendation:** Koppla detta till stabiliseringsvalet eller erbjud ett val mellan telefonens stabilisering och SpeedCams efterstabilisering.

### P2 – struktur, underhåll och produkt

#### 13. Flera funktioner finns i koden men är inte inkopplade

`EffectStudio`, `ChallengeEngine` och `SpeedOverlay` används inte av `MainActivity`. `updateHud()` stänger uttryckligen av effekter, ram och sticker. Livestreaminställningarna sparar bara plattform och serveradress; själva sändningen är inte implementerad.

**Rekommendation:** Bestäm för varje del om den ska kopplas in, flyttas till en experimentmapp eller tas bort. Halvfärdiga menyer bör märkas tydligt eller döljas tills de fungerar.

#### 14. Projektet innehåller gamla dubbletter och en inaktuell README

Arkivet är cirka 32 MB och innehåller äldre `MainActivity.kt` i roten och i `speedcam-gps-main/`, ett v8-starterprojekt, ändringszippar och två test-APK:er. README beskriver ett återställningspaket och mappar som inte motsvarar det nuvarande projektet.

Det saknas också Gradle wrapper, tester och `.gitignore`. CI installerar Gradle 8.9 separat.

**Rekommendation:** Skapa ett rent repo där `app/` är enda sanningskällan. Arkivera gamla APK:er och zippar utanför projektet, lägg till Gradle wrapper, uppdatera README och inför versionshistorik.

#### 15. Appidentiteten ser fortfarande ut som ett testbygge

`applicationId` är `com.speedcam.gps.stabilizertest` och `versionName` är `10.25-dark-fall-map`. Det är praktiskt för parallell installation, men bör beslutas innan appen får användare vars data och uppgraderingar ska bevaras.

#### 16. Integritet vid delning

Exakta koordinater bränns in i exporterad video och sparas i CSV. Det är användbart som bevis- eller telemetridata, men kan överraska vid delning till sociala medier.

**Rekommendation:** Lägg till val för att dölja exakta koordinater i exporten och varna kort före delning om position finns inbränd.

#### 17. Gränssnittet är hårt anpassat till en stående telefon

Layouten byggs programmatiskt med fasta marginaler för hastighet, PiP, minikarta, G-mätare och bottenpanel. Det riskerar överlapp i liggande läge och på mindre skärmar. Flera knappar är 42 dp höga, under Androids vanliga rekommendation om cirka 48 dp för tryckytor.

**Rekommendation:** Testa stående och liggande läge på minst två skärmstorlekar och gör en separat liggande layout för körning.

## Föreslagen nästa version: v10.26 – trygg bas

Målet bör vara att ingen film eller originaldata går förlorad och att appen beter sig förutsägbart.

1. Behåll originalvideo som standard och gör ersättning till ett uttryckligt val.
2. Gör inbränd HUD valbar och hoppa över omkodning när varken HUD eller stabilisering behövs.
3. Lägg till GPS-status med ålder/noggrannhet och sluta visa gammal hastighet som aktuell.
4. Stoppa GPS- och sensoruppdateringar när appen inte används eller spelar in, med tydliga undantag för bakgrundsinspelning.
5. Förbättra minikartan: cache, färre Overpass-anrop, behåll gammal karta vid fel och korrigera zoomskalan.
6. Gör HUD-uppslagningen effektiv och rapportera ärligt om stabilisering faktiskt applicerades.
7. Rensa projektstrukturen, lägg till Gradle wrapper och uppdatera README.
8. Lägg till enhetstester för GPS-sampel, HUD-tidsuppslagning, incidenttrösklar och stabiliseringens utjämning.
9. Bygg en debug-APK via CI och testa på fysisk telefon: enkelkamera, dubbelkamera, alla stabiliseringslägen, ljud, rotation, svart skärm, GPS-förlust och export.

## Därefter: v10.27 – riktig dashcam-kärna

1. Segmenterad loopinspelning med lagringsgräns.
2. Foreground service och tillförlitlig bakgrunds-/skärmsläckt inspelning.
3. Incidentlåsning av segment före och efter händelsen.
4. Synkroniserad front-/bakvideo eller verklig PiP-komposition vid export.
5. Rörlig karta/rutt i HUD i stället för stillbild.
6. GPX-export och tydlig koppling mellan video och telemetrifil.

## Produktbeslut som påverkar roadmapen

Namnet SpeedCam kan betyda två olika produkter:

- **Dashcam:** fokus på tillförlitlig inspelning, segment, incidenter och bevisdata.
- **Fartkamera-/hastighetsapp:** fokus på hastighetsgränser, kameravarningar och aktuell vägdata. Den funktionen finns inte i den granskade koden.

Min rekommendation är att först göra dashcam-kärnan pålitlig i v10.26 och v10.27. Effektstudio, utmaningar och livestream bör vänta tills inspelning och export är trygga.

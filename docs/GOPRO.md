# GoPro-stöd via Open GoPro (v10.43)

SpeedCam GPS kan styra en extern GoPro-kamera så att den startar
och stoppar i takt med appens egen inspelning. Det här dokumentet
beskriver ärligt vad som går, vad som inte går, vad som finns i
v10.43 och vad som fortfarande är overifierat.

**Stödda modeller:** HERO9 Black och nyare, via GoPro:s officiella
Open GoPro-specifikation (github.com/gopro/OpenGoPro). Äldre
modeller (HERO5–8 m.fl.) talar delvis samma Bluetooth-språk och kan
delvis fungera, men de ingår inte i specifikationen och stöds inte
officiellt.

## Det viktigaste först: GoPro:n blir aldrig en CameraX-lins

En GoPro kan **inte** dyka upp som en extra lins i appen bredvid
telefonens bak-/frontkamera. Android och CameraX ser bara
telefonens egna kameror. GoPro:n är en separat enhet med eget
batteri, eget minneskort och egen inspelning, som telefonen styr
på distans.

Det betyder konkret:

- **Ingen HUD-inbränning i realtid på GoPro-filmen.** Telefonen
  ser inte GoPro:ns bildström i inspelningskvalitet medan den
  spelar in, så hastighet/GPS/G-kraft kan inte brännas in direkt.
  HUD läggs på **i efterhand**, när filmen importerats till
  telefonen, med telefonens telemetri från samma tidsperiod.
- **Ingen buffertlåsning på GoPro:n.** Appens buffertläge (låsa
  minuterna före en händelse) gäller telefonfilmen. GoPro:n spelar
  in kontinuerligt från start till stopp; vid en incident hämtar
  man hela GoPro-filen efteråt och klipper. (Kamerans eget
  loop-läge kan begränsa hur mycket gammalt material som sparas,
  men det styrs på kameran.)
- **Synken är start/stopp, inte bildruta-exakt.** Bluetooth-
  kommandot tar en bråkdels sekund och kameran behöver sin
  uppstartstid, så GoPro-filmen börjar något efter telefonfilmen.
  Vid HUD-inbränning i efterhand kan det bli en liten
  tidsförskjutning mellan telemetri och bild som man får räkna med.
- **Bild-i-bild med GoPro som frontkamera** går först i efterhand,
  när filmen laddats ner och paras med telefonfilmen på tid – inte
  live.

## Vad Open GoPro faktiskt ger

Open GoPro är GoPro:s officiella gränssnitt för tredjepartsappar,
över Bluetooth Low Energy (BLE) och Wi-Fi:

**Via BLE (det v10.43 bygger på):**

- **Upptäckt:** kameran annonserar tjänsten FEA6
  (`0000fea6-0000-1000-8000-00805f9b34fb`) – det är den primära
  signalen vid skanning. Enhetsnamnet ("GoPro 1234", "GP" +
  serienummer, "HERO9 Black") är bara en reservsignal.
- **Anslutning/parning:** första gången måste kameran sättas i
  parningsläge (Connections → Connect Device → GoPro Quik App
  eller motsvarande på kameran). Därefter kan appen återansluta
  automatiskt när kameran är på och inom räckhåll.
- **Synkad start/stopp (shutter):** kommandona `03 01 01 01`
  (start) och `03 01 01 00` (stopp) skrivs till
  command-karakteristiken `b5f90072-…`; kameran svarar med status
  på `b5f90073-…`.
- **Lägesval:** `03 02 01 00` sätter kameran i videoläge, så att
  start inte råkar ta ett foto.
- **Statusfrågor och inställningar** via query-/settings-
  karakteristikerna (`b5f90074`–`b5f90077`) – t.ex. batteri,
  inspelningsstatus, återstående minne. Finns i specifikationen,
  används ännu inte fullt ut.

**Via Wi-Fi (senare steg, se nedan):**

- **Förhandsvisning** av kamerans bild i appen. Det är en
  lågupplöst ström med märkbar fördröjning (typiskt någon sekund),
  bra för att rikta kameran, inte för att köra efter.
- **Nedladdning av färdiga filer** till telefonen efter
  inspelning, för HUD-inbränning, bevisklipp och delning.
- **Inställningar** som inte nås via BLE.

## Status i v10.43

Implementerat:

- `GoProLogic.kt` – ren, testad logik utan Android-beroenden:
  Open GoPro-UUID:er, kommandobytes för shutter start/stopp och
  videoläge, igenkänning av GoPro-annonser (FEA6 primärt, namn som
  reserv), tillståndsmaskin för anslutningen
  (OFF → SCANNING → CONNECTING → CONNECTED → RECORDING, plus
  ERROR) och beslutet om när ett shutter-kommando behöver skickas
  för att kameran ska spegla appens inspelningsläge.
- Enhetstester för allt ovan (`GoProLogicTest.kt`).
- Bluetooth-behörigheter i manifestet (se nedan).
- BLE-lagret i appen (`GoProBle.kt`): skanning med FEA6-filter,
  GATT-anslutning och shutter-skrivningar ovanpå logiken, plus
  synkad start/stopp med appens inspelning (av som standard).
- Import av en GoPro-film i appen med HUD inbränd i efterhand
  från telefonens telemetri; originalet rörs aldrig.

**Overifierat – ingen fysisk GoPro har testats ännu:**

- Att skanning, parning och GATT-anslutning fungerar mot en riktig
  kamera, inklusive hur lång tid anslutningen tar och hur den
  beter sig när kameran somnar, stängs av eller kommer utom
  räckhåll mitt i inspelning.
- Att shutter-kommandona verkligen startar/stoppar inspelning på
  alla stödda modeller (bytes följer specifikationen, men
  firmware-skillnader förekommer).
- Återanslutning efter avbrott, och samspelet med GoPro:s egen
  Quik-app om den också försöker ansluta till samma kamera.
- Batteripåverkan på telefon och kamera under långa körningar.

Tills det är testat mot hårdvara ska GoPro-stödet beskrivas som
experimentellt – i appen och i butikstexten.

## Behörigheter

- **Android 12 och nyare:** `BLUETOOTH_SCAN` (med
  `neverForLocation` – skanningen används aldrig för position) och
  `BLUETOOTH_CONNECT`, båda runtime-behörigheter som användaren
  godkänner när GoPro-stödet slås på. Båda finns i manifestet
  sedan v10.43, och `android.hardware.bluetooth_le` är deklarerad
  som `required="false"` så appen fortfarande kan installeras på
  enheter utan BLE.
- **Äldre Android (11 och nedåt):** BLE-skanning kräver där
  platsbehörighet på systemnivå. Appen har redan
  platsbehörighet för GPS/HUD, men det exakta beteendet på gamla
  versioner är otestat.
- **Wi-Fi-stegen senare** kommer att behöva ytterligare
  behörigheter (på Android 13+ `NEARBY_WIFI_DEVICES` för att
  ansluta till kamerans accesspunkt). De läggs till först när
  funktionen byggs – inte i förväg.

## Kända begränsningar och fallgropar

- **Kameran fortsätter spela in om anslutningen bryts** eller
  stödet stängs av mitt i inspelning, tills den stoppas på
  kameran eller batteri/minne tar slut. Appen kan inte stoppa en
  kamera den inte når.
- **Kameran måste vara påslagen och vaken** för att hittas.
  GoPro:s automatiska avstängning och viloläge kan göra att den
  inte svarar; inställningen sitter på kameran.
- **Wi-Fi till GoPro:n stör telefonens internet.** När telefonen
  är ansluten till kamerans accesspunkt går trafiken dit i stället
  för till mobilnätet, vilket kan påverka t.ex. nedladdning av
  hastighetskameradata under tiden. Därför är BLE (som inte rör
  internet) rätt kanal för start/stopp, och Wi-Fi används bara
  kortvarigt för förhandsvisning/nedladdning.
- **En kamera i taget.** Stödet är byggt för en GoPro.
- **Telemetrin är telefonens.** GPS, hastighet och G-kraft i en
  efterhands-HUD kommer från telefonen, inte kameran – sitter
  kameran på hjälmen och telefonen i fickan är G-kraften
  telefonens rörelse, inte huvudets.

## Nästa steg

1. **Test mot fysisk kamera** (HERO9 Black eller nyare):
   parning, start/stopp-synk, återanslutning, beteende vid
   avbrott. Först därefter kan "experimentellt" tas bort.
2. **Wi-Fi-nedladdning:** slå på kamerans accesspunkt via BLE,
   anslut telefonen, lista och ladda ner senaste filmen, importera
   den i appen och bränn in HUD med telefonens telemetri. Det är
   steget som gör GoPro-filmen till en riktig SpeedCam-film med
   bevisklippsmöjlighet.
3. **Förhandsvisning via Wi-Fi** för att rikta kameran, med ärlig
   märkning om fördröjningen.
4. **Status i appen:** batteri/minne/inspelningsstatus från
   query-karakteristiken, så användaren ser att kameran verkligen
   spelar in – inte bara att kommandot skickades.

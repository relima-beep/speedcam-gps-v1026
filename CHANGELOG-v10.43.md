# v10.43-storfix (versionCode 50)

Oleg sa "fixa allt du tror är bra" efter listan över vad appen
saknade, plus "fixa till inställningsmenyn lite snyggare och inte
så rörigt". Hela paketet lokalt, **inget uppladdat ännu**.
10.30-numret förblir historiskt reserverat – bakgrundsfixen från
v10.30-planen ingår här.

## Bakgrundsinspelning (v10.30-planen)

- CameraX binder nu mot foreground service-tjänstens livscykel
  (`RecordingService.cameraLifecycleOwner`, STARTED) i stället för
  aktivitetens. Släckt skärm eller annan app i förgrund river inte
  längre kamerabindningen; tjänsten håller processen vid liv.
- Preview-ytorna kopplas loss i `onStop` och på igen i `onStart`
  utan ombindning – VideoCapture fortsätter utan preview.
- `onDestroy` stoppar inte längre inspelning/segmenttimer/sensorer
  när aktiviteten förstörs mitt i en session (bara vid användarens
  eget avslut). En ny aktivitetsinstans får aldrig `unbindAll`:a
  kameran mitt i bakgrundsinspelningen.
- Rotation förstör inte längre aktiviteten (`configChanges` i
  manifestet).
- Notisen har **SPARA**- och **STOPPA**-knappar som går samma väg
  som knapparna i appen.
- Ärlig gräns: tvångsstopp/extrem batterioptimering dödar ändå
  processen, och dubbelkamera i bakgrunden är osäkrast. Avgörs av
  2-minuterstestet med släckt skärm på telefonen.

## Bild-i-bild i exporten

- Vid dubbelkamera läggs frontfilmen in som PiP uppe till höger
  (~30 % bredd) i bakfilmens HUD-export via Media3 Composition +
  VideoCompositorSettings. Frontsekvensen är ljudlös (ljudet
  kommer från bakfilmen). Separata original och frontfilmens egen
  HUD-kopia behålls som förut.
- Bakexporten väntar upp till 3 s på frontfilen för parningen;
  kommer ingen exporteras bakfilmen som förut. Buffertsegment
  bär med sig frontfilen till den uppskjutna exporten.
- Avstängbar i Originalvideo och HUD-export ("Bild-i-bild:
  frontkamera i exporten", på som standard). Misslyckas PiP-
  exporten körs omförsöket utan PiP/stabilisering som förut.

## Röststyrning

- "Spara klipp" / "save clip" (flera varianter, svenska/engelska)
  låser bufferten/segmentet som SPARA-knappen, via Android
  SpeechRecognizer. Av som standard, påslås i inställningarna.
- Lyssnar bara under inspelning, aldrig under samtal
  (AudioManager-läge), startar om lugnt efter tystnad/timeout.
  Nekad mikrofonbehörighet eller saknad igenkänningstjänst sägs
  ärligt i statusraden. Mikrofonen delas med inspelningen – på
  vissa telefoner kan filmljudet påverkas (dokumenterat i UI:t).

## Olyckslarm (Pro)

- Vid incident förbereds ett SMS till vald nödkontakt med
  position + kartlänk. **Ingenting skickas automatiskt:** en
  högprioriterad notis med förifyllt SMS visas och användaren
  trycker själv. Saknas GPS sägs det rakt ut i texten.
- Inställning med telefonnummer (valideras), av som standard,
  kräver Pro. Bevisklipp delas separat från filmlistan.

## Resedagbok och GPX

- Ny post i inställningarna: senaste körningar ur telemetri-
  CSV:erna (datum, sträcka, tid, maxhastighet) och GPX 1.1-
  export till `Download/SpeedCamGPS` + delning. Ogiltiga
  GPS-punkter hoppas över, aldrig falsk 0.

## Inställningsmenyn

- Den platta listan är omgjord till sektioner med rubriker
  (Kamera & video, Inspelning & buffert, Vakt & varningar,
  Filmer & delning, App), mörka kort som huvudskärmen, ikon +
  titel + undertext med aktuellt värde (språk, profil, buffert,
  dubbelkamera, PiP, röst, larm, Pro) och chevron. Skrollbar så
  sista posterna aldrig klipps. Inga funktioner ändrade.

## Småfixar

- PARKERINGSVAKT-texten syns hel: auto-size krymper texten i
  stället för ellips "...".
- Hastighetsgräns- och väghämtningen (Overpass) har backoff vid
  fel (20→40→80→120 s resp. 30→60→120 s) i stället för att
  hamra, och minikartan säger "Vägar kunde inte hämtas –
  försöker igen" ärligt.

## Externa kameror / GoPro

- Ny sektion i inställningarna med ärlig förklaring: en GoPro kan
  inte bli en CameraX-lins. Via Open GoPro (HERO9 och nyare) går
  BLE-upptäckt (service 0xFEA6), anslutning och synkad start/stopp
  med appens inspelning (telefonens frontkamera som andra kamera).
  Av som standard, Bluetooth-behörighet begärs först vid sökning.
- Importflöde: välj nedladdad GoPro-film, HUD bränns in med appens
  telemetri via befintlig export. Ingen live-HUD från GoPro.
- Defensivt byggt och **overifierat mot fysisk kamera** – se
  docs/GOPRO.md för modeller, begränsningar och nästa steg
  (Wi-Fi-förhandsvisning/nedladdning).

## Tester

304 enhetstester gröna lokalt (220 före, +84 nya för röst/larm, GoPro,
GPX/resedagbok/backoff och PiP-logik). Nya strängar på alla
16 språk. Actions-bygge och telefontest återstår – särskilt
bakgrund 2 min släckt skärm, PiP-export, röstkommando och
olyckslarm-notisen.

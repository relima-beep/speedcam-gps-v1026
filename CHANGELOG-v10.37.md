# SpeedCam GPS v10.37-sprak

`versionCode 44`, `versionName "10.37-sprak"`. 10.30 är fortfarande
reserverad för bakgrundsfixen.

## Språkval

- 16 språk + systemstandard: svenska, engelska, kinesiska (förenklad),
  arabiska, ryska, tyska, franska, spanska, portugisiska, italienska,
  nederländska, polska, turkiska, hindi, japanska och koreanska.
- Inställningar → **Språk**; valet sparas globalt och tillämpas direkt
  (aktiviteten återskapas). Systemstandard följer telefonens språk,
  okänt systemspråk ger engelska.
- Hela UI:t byter språk: huvudskärm, statusrader, inställningar,
  filmlista med märkningar, Pro-skärm, bevisklipp-dialoger, notiser,
  minikartans status och felmeddelanden. Även HUD-inbränningens
  `GPS SÖKER` och startorsak (MANUELL/AUTOSTART/PARKERING/INCIDENT)
  följer valt språk; datum i HUD följer telefonens locale.
- Arabiska renderar höger-till-vänster (layoutDirection + supportsRtl).
- Teknik: appen bygger UI i kod och saknar `res/`, så översättningarna
  ligger i en testbar tabell i kod (`I18n.kt`, svensk originaltext som
  nyckel, fallback till svenska så UI:t aldrig blir tomt) i stället för
  `values-xx/strings.xml`. Ett enhetstest kontrollerar att alla språk
  har samma nycklar och inga tomma översättningar.

## Profiler

- Inställningar → **Profiler**: skapa, byt namn, ta bort och växla
  profil med ett tryck. Aktiv profil visas i huvudskärmens rubrik och
  markeras med ✓ i listan.
- Förvalda förslag: **Bil**, **Motorcykel** och **Parkering** med rimliga
  standardval (parkering slår t.ex. på parkeringsläget).
- Varje profil sparar sina inställningar: kamera/lins, kvalitet,
  buffert på/av + längd, segment/loop, autostart, parkering,
  fartkameror, hastighetsvarning, fokus, stabilisering, HUD-export,
  dubbelkamera och livestream-plattform/adress.
- Befintliga inställningar migreras till en aktiv **Standard**-profil
  utan att något tappas. Nuvarande inställningar sparas alltid i den
  aktiva profilen innan byte, så ändringar inte försvinner.
- Språk och Pro/testupplåsning är globala och ingår aldrig i profiler.
  Pro-lås gäller fortfarande per inställning oavsett profil (sparade
  maxval används nedgraderat utan Pro, som förut).
- Profilbyte blockeras under pågående inspelning.

## Startguide (första gången)

- Vid nyinstallation visas en guide efter behörighetsfrågan:
  steg 1 språk (språknamn på respektive språk), steg 2 profilnamn,
  steg 3 viktigaste inställningarna (kameraläge, kvalitet, buffert
  på/av + längd, autostart, fartkameror, hastighetsvarning) med
  Pro-lås markerade 🔒, steg 4 klart.
- Kan hoppas över i varje steg och visas aldrig igen efteråt.
  Inställningar → **Startguide** kör den igen.
- Uppgradering med befintliga appdata (t.ex. Olegs telefon) tvingas
  inte genom guiden – den markeras som klar direkt.

## Tester

- 193 enhetstester gröna lokalt (177 tidigare + 16 nya i
  `I18nProfileTest`): alla språk/nycklar, språkfallback, profil-
  serialisering med specialtecken, migrering utan tapp, profilbyte
  behåller globala val, förvalda profiler, onboarding-tillstånd.
- Syntaxkontroll mot android.jar: inga syntaxfel (förväntade
  unresolved AndroidX/Media3/Billing lokalt). Riktigt bygge sker i
  GitHub Actions; telefontest återstår.

## Ärliga begränsningar

- Översättningarna är gjorda utan modersmålskontroll; långa
  förklaringstexter är förkortade på andra språk än svenska.
- Bevisklippets HTML-rapport, telemetri-CSV och tekniska felkoder
  (t.ex. från kameran/Play) är fortfarande på svenska/engelska.
- RTL gäller UI-layout; kamerapreview och HUD-grafik speglas inte.
- Språk- och profilbyte är blockerade under pågående inspelning,
  så en inspelning aldrig avbryts av ett byte.
- Actions-bygget och telefontest återstår: byt till engelska,
  arabiska (RTL), ryska och kinesiska och kontrollera huvudskärm +
  inställningar; skapa/växla profil och se att inställningarna
  följer; kör startguiden från Inställningar; vid nyinstallation ska
  guiden komma upp av sig själv, vid uppgradering inte.

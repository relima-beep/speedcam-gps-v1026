# SpeedCam GPS v10.39-ikon

`versionCode 46`, `versionName "10.39-ikon"`. 10.30 är fortfarande
reserverad för bakgrundsfixen. Enda ändringen är en riktig
launcher-ikon; ingen kod eller funktion är ändrad.

## Appikon

- Ny ikon vald av Oleg: falkansikte där ögat är en kamerabländare,
  stor röd REC-markering uppe till höger och digital hastighet
  "88 km/h" i cyan nere, på svart bakgrund.
- Appen hade tidigare ingen `res/` alls och visade Androids
  standardikon. Nu finns:
  - Adaptive icon (`mipmap-anydpi-v26/ic_launcher.xml` och
    `ic_launcher_round.xml`) med svart bakgrundsfärg
    (`values/ic_launcher_background.xml`) och förgrunds-PNG i alla
    densiteter (mdpi 108 till xxxhdpi 432 px). Motivet är skalat
    och förskjutet så att REC och "88 km/h" ligger innanför
    cirkelmasken/safe zone; verifierat med cirkelmaskad
    förhandsvisning.
  - Legacy-ikoner `ic_launcher.png` och `ic_launcher_round.png`
    i alla densiteter (48/72/96/144/192 px).
  - `android:icon` och `android:roundIcon` i manifestet.
  - Play-ikon 512×512 finns lokalt (`docs/play-icon-512.png`)
    men ingår inte i repot (binär, se nedan).
- Källbildens vita hörn (rundade hörn med vitt utanför) är
  borttagna så ikonen är helsvart kant till kant.

## Tester / verifiering

- Enhetstesterna körda lokalt igen: 204/204 gröna (oförändrat,
  ingen kod ändrad).
- Ikonen är kontrollerad i cirkelmaskad förhandsvisning (REC och
  88 km/h klipps inte) och i liten storlek.
- Resurserna är kompilerade och länkade lokalt med aapt2
  (build-tools 35) mot android.jar: `application-icon` pekar på
  `res/mipmap-anydpi-v26/ic_launcher.xml` i alla densiteter.
- Base64-avkodningen är verifierad lokalt: från en kopia helt
  utan PNG:er återskapades alla 15 ikon-PNG byte-identiskt
  (sha256-jämförelse, körd två gånger = idempotent), och aapt2
  länkade de avkodade resurserna. Själva Gradle-uppgiften kunde
  inte köras lokalt (Gradle-daemonen fungerar inte i miljön);
  den verifieras av första Actions-bygget.
- Inte verifierat: GitHub Actions-bygge och ikonen på telefonens
  hemskärm – det avgör första bygget och telefontestet. minSdk 29 betyder att adaptive icon alltid
  används på stödda telefoner; legacy-PNG:erna är reserv.

## Uppladdningsnotering (base64-vägen, vald av Oleg)

Ikon-PNG:erna är binära och kan inte laddas upp via
GitHub-connectorn (den tar bara UTF-8-text). Därför ligger de
base64-kodade som text i `app/icon-base64/foreground.b64` och
`app/icon-base64/legacy.b64` (legacy-filen lagrar varje densitet
en gång och avkodas till både `ic_launcher.png` och
`ic_launcher_round.png`, som är identiska). Gradle-uppgiften
`decodeLauncherIcons` i `app/build.gradle.kts` avkodar dem till
`src/main/res/mipmap-*/` före resursbearbetning (kopplad till
`preBuild` och resursuppgifterna), idempotent – en ren checkout
utan PNG:er, som i GitHub Actions, bygger alltså ändå.
De genererade PNG:erna är gitignore:ade. Play-ikonen 512×512
är inte med i repot; den behövs först vid Play-publicering och
finns kvar lokalt.

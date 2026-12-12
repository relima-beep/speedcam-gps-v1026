# Testning av SpeedCam GPS

## Vad som finns

| Svit | Plats | Antal | Körs var |
|---|---|---|---|
| Enhetstester (ren logik) | `app/src/test/java/com/speedcam/gps/` | 82 | Lokalt + GitHub Actions vid varje push |
| Instrumenterade tester (Android) | `app/src/androidTest/java/com/speedcam/gps/` | 8 | Emulator i Actions (efter workflow-uppdatering nedan) eller lokalt med enhet/emulator |

Enhetstesterna täcker: GPS-status, HUD-uppslagning (inkl. prestanda),
incidentdetektor, segment/loop, ruttprojektion, hastighetsgräns-parsning
och varning, fartkameraavstånd/bäring/varningssteg, autostart/autostopp,
parkeringsvakt, exportbeslut (behåll original/HUD), CSV-formatering,
inställningars standardvärden och Overpass-hämtningsgrinden.

De instrumenterade testerna täcker: appstart utan krasch, manifestets
behörigheter, RecordingService (deklaration + start/stopp), SegmentStore
mot riktig SharedPreferences (registrera/låsa/loop/korrupt index),
inställningar sparas/läses och launcher-intent.

## Kör lokalt

```bash
gradle :app:testDebugUnitTest          # enhetstester
gradle :app:lintDebug                  # lint
gradle :app:assembleDebug              # APK
gradle :app:connectedDebugAndroidTest  # instrumenterade (kräver emulator/enhet)
```

Kör de instrumenterade testerna på **emulator**, inte på telefonen med
riktiga inspelningar.

## Aktivera emulator-tester i GitHub Actions (Oleg gör detta en gång)

Workflow-filer kan inte laddas upp via Junos GitHub-anslutning, så den här
ändringen behöver klistras in manuellt:

1. Öppna [redigera build-apk.yml](https://github.com/relima-beep/speedcam-gps-v1026/edit/main/.github/workflows/build-apk.yml)
2. Ersätt **hela** innehållet med YAML:en nedan.
3. Tryck **Commit changes**. Nästa push (och den committen) kör då:
   enhetstester + lint + APK-bygge, plus instrumenterade tester på emulator.

Det nya jämfört med dagens workflow: ett lint-steg (rapport laddas upp som
artefakt, blockerar inte bygget) och ett separat emulatorjobb som kör
`connectedDebugAndroidTest`. APK-artefakten heter fortfarande
`SpeedCamGPS-v10.26-debug-APK`.

```yaml
name: Build SpeedCam GPS APK

on:
  workflow_dispatch:
  push:
    branches: [main]

jobs:
  build:
    runs-on: ubuntu-24.04
    permissions:
      contents: read
    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up Java 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.9'

      - name: Unit tests
        run: gradle --no-daemon :app:testDebugUnitTest

      - name: Lint
        continue-on-error: true
        run: gradle --no-daemon :app:lintDebug

      - name: Upload lint report
        if: always()
        uses: actions/upload-artifact@v4
        with:
          name: SpeedCamGPS-lint-report
          path: app/build/reports/lint-results-debug.html
          if-no-files-found: ignore

      - name: Build debug APK
        run: gradle --no-daemon :app:assembleDebug

      - name: Upload debug APK
        uses: actions/upload-artifact@v4
        with:
          name: SpeedCamGPS-v10.26-debug-APK
          path: app/build/outputs/apk/debug/app-debug.apk
          if-no-files-found: error

  instrumented:
    runs-on: ubuntu-24.04
    permissions:
      contents: read
    steps:
      - name: Checkout
        uses: actions/checkout@v4

      - name: Set up Java 17
        uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.9'

      - name: Enable KVM
        run: |
          echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules
          sudo udevadm control --reload-rules
          sudo udevadm trigger --name-match=kvm

      - name: Instrumented tests on emulator
        uses: reactivecircus/android-emulator-runner@v2
        with:
          api-level: 34
          arch: x86_64
          profile: Nexus 6
          disable-animations: true
          script: gradle --no-daemon :app:connectedDebugAndroidTest
```

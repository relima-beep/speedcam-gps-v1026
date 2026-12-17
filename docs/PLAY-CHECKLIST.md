# Google Play-checklista för Oleg – steg för steg (v10.40)

Appen är förberedd i koden: paketnamn `com.speedcamgps.app`,
prenumeration `speedcam_pro` (monthly 49 kr / yearly 399 kr),
testupplåsning bara i debug. Resten nedan måste **du** göra själv –
konto, nycklar och betalning kan Juno inte göra åt dig.

## 0. Viktigt att veta först

- **Nytt paketnamn = ny app på telefonen.** `com.speedcamgps.app`
  installeras bredvid gamla testappen
  (`com.speedcam.gps.stabilizertest`); inställningar/profiler följer
  inte med. Filmer i `Movies/SpeedCamGPS` ligger kvar på telefonen.
- **Paketnamnet kan aldrig ändras** efter första uppladdningen.
- **Bakgrundsinspelning med släckt skärm är overifierad** (v10.30
  väntar). Butikstexterna lovar det inte – lova det inte muntligt
  heller förrän det är telefontestat/fixat.
- GitHub Actions-workflowen bygger bara **debug-APK** (tester +
  `assembleDebug`). Play kräver en **signerad AAB** (release).
  Workflow-filen kan Juno inte ändra via connectorn – se steg 6.

## 1. Utvecklarkonto

1. Gå till https://play.google.com/console och skapa konto.
   Engångsavgift **25 USD**, identitetsverifiering krävs.
2. **Kontotyp personligt eller organisation går inte att ändra
   senare.** Organisation kräver D-U-N-S-nummer. Personligt konto
   är enklast att starta med.
3. Nya **personliga** konton (skapade efter 13 nov 2023) måste köra
   **stängt test med minst 12 testare i minst 14 dagar** och sedan
   ansöka om produktionsåtkomst innan appen kan publiceras
   offentligt. Planera för det – det är den längsta ledtiden.

## 2. Skapa appen i Play Console

1. Create app → namn **SpeedCam GPS**, standardspråk svenska,
   app (inte spel), gratis (med prenumeration i appen).
2. Paketnamnet låses vid första AAB-uppladdningen till
   `com.speedcamgps.app` – kontrollera att AAB:n verkligen har det
   innan du laddar upp.
3. Fyll i butikstexter från `docs/PLAY-LISTING.md`, ikon
   `docs/play-icon-512.png`, skapa feature graphic 1024×500 och ta
   skärmbilder på telefonen.
4. **Integritetspolicy:** lägg `docs/PRIVACY-POLICY.md`-texten på en
   publik URL (t.ex. GitHub Pages) med ifylld kontakt-e-post och
   datum, ange URL:en i Console. Utan den går det inte att
   publicera.
5. **Data safety:** fyll i enligt `docs/DATA-SAFETY.md`.
6. **Innehållsdeklaration, målgrupp (vuxna), reklam: nej,
   nyhetsapp: nej** och övriga appinnehållsformulär.
7. **Foreground service-deklaration:** appen använder typerna
   camera, microphone och location. Beskriv: "Dashcam-inspelning
   och parkeringsvakt som användaren startar, med synlig notis;
   plats används för hastighet/rutt under inspelning." Play kan
   begära en demovideo – spela in en kort skärminspelning där du
   startar inspelning och notisen syns.
8. Appen begär **inte** bakgrundsplats eller exakt alarm, så de
   deklarationerna ska inte behövas. Frågar Console ändå: svara
   att behörigheterna inte används.

## 3. Skapa prenumerationen (exakt så här)

Play Console → din app → **Monetize → Products → Subscriptions →
Create subscription**:

1. **Product ID:** `speedcam_pro` (exakt – inbyggt i appen, kan
   inte ändras efteråt). Namn t.ex. "SpeedCam Pro".
2. Lägg till **base plan 1**:
   - Base plan ID: `monthly` (exakt)
   - Typ: Auto-renewing, period **1 månad (P1M)**
   - Pris: **49 SEK** (sätt Sverige-priset; låt Play räkna om till
     andra länder eller sätt egna)
   - Grace period: behåll standard (appen behåller Pro under grace)
   - Aktivera base plan.
3. Lägg till **base plan 2**:
   - Base plan ID: `yearly` (exakt)
   - Typ: Auto-renewing, period **1 år (P1Y)**
   - Pris: **399 SEK**
   - Aktivera.
4. Skapa **inga** intro-/proverjudanden i första versionen – appen
   väljer ordinarie base plan-pris och utlovar ingen provperiod.
5. Aktivera prenumerationen. Priserna i appen hämtas från Play;
   fallback-texten 49/399 visas bara tills Play svarat.

## 4. Signeringsnyckel (keystore) – bara du

1. Skapa en upload keystore på **din egen dator** (Android Studio:
   Build → Generate Signed App Bundle → skapa ny keystore, eller
   `keytool`). Spara fil + lösenord säkert (lösenordshanterare +
   backup). **Lägg aldrig keystore eller lösenord i GitHub-repot
   eller skicka dem till Juno.**
2. Aktivera **Play App Signing** (standard): Google förvarar
   app-signing-nyckeln, din keystore är upload-nyckel. Tappar du
   upload-nyckeln kan den återställas via Google; det är ändå
   viktigt att förvara den säkert.

## 5. Bygg signerad AAB

Alternativ A – **Android Studio på din dator** (enklast första
gången): öppna projektet, Build → Generate Signed App Bundle →
välj keystore → release → `app-release.aab`.

Alternativ B – **GitHub Actions**: workflowen måste utökas med ett
release-jobb (`bundleRelease`) och signering via GitHub Secrets
(keystore som base64-secret + lösenord). Det kräver att **du**
redigerar `.github/workflows/build-apk.yml` själv (Juno kan inte
via connectorn) och lägger in secrets – Juno kan förbereda exakt
workflow-text att klistra in. Tänk på att nyckeln då finns i
GitHub Secrets; många gör så, men det är ditt beslut.

Release-bygget innehåller **ingen testupplåsning** (den finns bara
i debug). Kontrollera på Pro-skärmen i releasebygget att knappen
saknas innan uppladdning.

## 6. Testa före publicering

1. Ladda upp AAB:n till **internal testing** först.
2. **Licenstestare:** Play Console → Setup → License testing →
   lägg till ditt Google-konto. Då kan du "köpa" prenumerationen
   gratis i testspåret (förnyelser sker i förkortad takt för
   testare) och verifiera: månadsköp, årsköp, återställ, uppsägning
   (Pro till periodslut), offline-cache.
3. Installera testversionen på S23+ och kör telefontestlistan
   (språk/profiler/buffert/HUD/Pro/bevisklipp + ny ikon). Den nya
   appen installeras bredvid gamla testappen.
4. **Stängt test (personligt konto):** minst **12 testare** som
   opt-in:ar och är kvar i **minst 14 dagar**, sedan ansök om
   produktionsåtkomst i Console. Testare behöver riktiga
   Google-konton; räkna med att rekrytera dem i god tid.

## 7. Publicera

1. När stängt test + formulär + deklarationer är godkända:
   promote till **Production**, välj länder (börja t.ex. Sverige/
   Norden om du vill ta det lugnt) och skicka in för granskning.
2. Första granskningen kan ta dagar och Play kan ställa frågor om
   foreground service/kamera/plats – svara med beskrivningarna i
   `docs/DATA-SAFETY.md` och demovideon.
3. Efter publicering: uppdateringar = höj versionCode, bygg ny
   signerad AAB med samma upload-nyckel, ladda upp.

## Kvarvarande risker (ärligt)

- Actions-bygget för v10.39/v10.40 är overifierat härifrån tills
  översta körningen är grön; Billing-prenumerationsflödet kan bara
  verifieras mot riktig Play-produkt i testspår.
- Bakgrundsinspelning/släckt skärm overifierad (v10.30 väntar) –
  kan ge dåliga recensioner om användare förväntar sig det.
- Översättningarna saknar modersmålskontroll.
- Fartkameradata (OpenStreetMap) kan saknas/fela; i vissa länder är
  fartkameravarningar reglerade – överväg landsbegränsning.

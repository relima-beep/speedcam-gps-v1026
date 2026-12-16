# v10.40-play (versionCode 47)

Färdigställande inför Google Play. Pro går från engångsköp till
prenumeration. **Inget uppladdat ännu** – filista och antal
godkännandekort rapporteras separat.

## Paketnamn och appnamn

- `applicationId` bytt till **`com.speedcamgps.app`** (Olegs val).
  Kod-namespace behålls som `com.speedcam.gps` (säkraste valet:
  BuildConfig/klasser orörda, bara publika identiteten byts).
- **Konsekvens:** nya appen installeras bredvid gamla testappen
  `com.speedcam.gps.stabilizertest`; inställningar/profiler/Pro-
  cache följer inte med. Filmer i `Movies/SpeedCamGPS` ligger kvar.
- Appnamn "SpeedCam GPS" via `res/values/strings.xml`
  (`@string/app_name`) i manifestet.

## Prenumeration i stället för engångsköp

- Produkt `speedcam_pro` som prenumeration med base plans
  **`monthly`** (P1M, 89 SEK) och **`yearly`** (P1Y, 700 SEK,
  spara 368 kr). Exakt skapande i Play Console: `docs/PRO.md`.
- `BillingManager` omskriven för SUBS: `queryProductDetails`
  (SUBS), erbjudande per base plan med `offerToken`, pris från
  återkommande prisfas, köp med vald plan, återställ/verifiering
  vid start, acknowledge. Pending låser aldrig upp; grace period
  och uppsagd-till-periodslut behåller Pro (Play avgör); hold/
  utgången stänger av vid nästa verifiering. Planbyte/avslut via
  hantera-länk till Google Play.
- `ProLogic`: `BillingPlan`, priser/sparande, testbart
  erbjudandeval (`selectOffer`, väljer ordinarie base plan utan
  intro-offer), `subscriptionEntitled`, hantera-URL.
- Pro-skärm: båda priserna (från Play, fallback 89 kr/månad /
  700 kr/år med "spara 368 kr"), villkor om automatisk förnyelse
  och avslut i Google Play, återställ köp, hantera-knapp, status
  för aktiv/uppsagd prenumeration. Nya strängar översatta till alla
  15 språk i I18n-tabellen.

## Testupplåsning bara i debug

- `buildFeatures.buildConfig = true`; testupplåsningen gäller
  enbart när `BuildConfig.DEBUG` är sant och knappen visas bara i
  debug-build. I release/AAB kan Pro aldrig låsas upp gratis,
  oavsett sparad inställning. Release-typen har minifiering av
  (likt testat debugbygge); signering med Olegs upload keystore,
  inga nycklar i repot.

## Play-underlag (docs/)

- `PRIVACY-POLICY.md` – sv+en, exakt mot koden (lokalt sparande,
  Overpass-positionsfrågor, Play Billing, ingen analytics/ads).
  Måste hostas på publik URL med ifylld kontakt.
- `PLAY-LISTING.md` – titel, kort/lång beskrivning sv+en, kategori.
  Lovar inte bakgrundsinspelning med släckt skärm (overifierad,
  v10.30 väntar) och inget juridiskt bevisvärde.
- `DATA-SAFETY.md` – formulärsvar grundade i koden (exakt position
  samlas in/delas via Overpass; video/ljud bara lokalt).
- `PLAY-CHECKLIST.md` – steg för steg för Oleg: konto 25 USD,
  kontotyp, app, prenumeration, keystore + signerad AAB (workflowen
  bygger bara debug-APK), licenstestare, stängt test 12 testare/
  14 dagar, deklarationer, publicering.
- `docs/PRO.md` uppdaterad till prenumeration.

## Play-policygranskning

- Manifestet har **ingen** `ACCESS_BACKGROUND_LOCATION`, inget
  exakt alarm, ingen overlay/batteriundantag/`MANAGE_EXTERNAL_
  STORAGE`. Foreground service-typerna camera|microphone|location
  deklareras i Play Console (checklistan); tjänsten startas från
  förgrund av användaren med synlig notis.
- targetSdk 35, usesCleartextTraffic=false, exported bara på
  launcher-aktiviteten.

## Tester

- **209/209 enhetstester gröna** lokalt (5 nya för prenumeration:
  planer/priser, erbjudandeval, entitlement-tillstånd,
  debug-spärren för testupplåsning, hantera-URL).
- Syntaxkontroll av all main-kod mot android.jar: inga syntaxfel;
  förväntade unresolved AndroidX/Media3/Billing/BuildConfig lokalt
  (BuildConfig genereras av AGP vid bygge).
- **Inte verifierat:** Actions-bygge, Billing mot riktig
  Play-produkt, release/AAB-signering, telefontest av nya
  paketnamnet. Det kräver grön översta Actions-körning, Play
  Console-produkt + testspår och Olegs telefon.

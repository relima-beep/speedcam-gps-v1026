# SpeedCam Pro – så aktiveras riktig betalning

Appen (v10.35) innehåller hela Pro-grunden: Pro-skärm, lås på
Max-kvalitet/Alla linser/buffert 5 min/bevisklipp, köp- och
återställningsflöde via Google Play Billing (Billing Library 7.1.1)
och lokal cache av köpet så Pro fungerar offline efter köp.

**Riktig betalning fungerar först när stegen nedan är gjorda.** Fram
till dess svarar Google Play att produkten inte finns, och appen säger
det rakt ut på Pro-skärmen. Under utvecklingen kan allt låsas upp med
**Testupplåsning (utveckling)** på Pro-skärmen – den knappen ska tas
bort eller döljas före publicering, annars kan alla låsa upp gratis.

## Vad Oleg själv måste göra

1. **Skapa Google Play-utvecklarkonto** på
   https://play.google.com/console (engångsavgift 25 USD, kräver
   identitetsverifiering). Kontot måste vara ditt eget – Juno kan inte
   skapa det åt dig.
2. **Skapa appen i Play Console** med samma paketnamn som appen
   använder. OBS: nuvarande `applicationId` är
   `com.speedcam.gps.stabilizertest` (testidentitet). Bestäm det
   slutliga paketnamnet (t.ex. `com.speedcam.gps`) **innan** första
   uppladdningen – paketnamnet kan inte ändras efteråt, och ett byte
   betyder nyinstallation i stället för uppgradering på telefonen.
3. **Skapa engångsprodukten**: Play Console → din app → Monetize →
   Products → In-app products → Create product.
   - Product ID: **`speedcam_pro`** (exakt, det är inbyggt i appen)
   - Typ: engångsköp (one-time), inte prenumeration
   - Sätt pris (t.ex. 49 kr) och aktivera produkten.
4. **Bygg signerad AAB** (Android App Bundle) med en egen
   uppladdningsnyckel (keystore). Debug-APK:n från GitHub Actions
   duger inte för Play. Nyckeln och lösenorden förvaras säkert av dig
   – tappas de bort kan appen inte uppdateras.
5. **Ladda upp AAB:n** till ett testspår (internal testing räcker för
   att testa köp) och fyll i Play Consoles obligatoriska formulär
   (dataskydd, innehållsdeklaration, målgrupp m.m.). Kamera-, mikrofon-
   och platsbehörigheter kräver tydliga förklaringar.
6. **Lägg till licenstestare**: Play Console → Setup → License testing
   → lägg till ditt eget Google-konto. Då kan du "köpa" Pro gratis i
   testspåret och verifiera hela flödet (köp, återställ, offline-cache)
   utan riktiga pengar.
7. **Ta bort/dölj testupplåsningen** i appen innan skarp publicering
   (knappen "Testupplåsning (utveckling)" på Pro-skärmen och
   `pro_test_unlock`-inställningen).
8. **Publicera** till produktion när testköpen fungerar. Först då kan
   andra köpa Pro på riktigt.

## Så fungerar det i appen

- Vid start verifieras köpet mot Google Play och cachas lokalt
  (`pro_entitlement`-inställningar). Offline gäller cachen.
- Köpknappen visar priset från Play när produkten finns; annars visas
  en förklaring i stället för ett låtsasköp.
- "Återställ köp" frågar Play igen – fungerar t.ex. efter
  ominstallation eller på ny telefon med samma Google-konto.
- Väntande betalningar (pending) låser inte upp förrän de är betalda.
- Sparade inställningar över gratisgränsen (Max, Alla linser,
  buffert 5 min) raderas inte utan Pro: de behålls men används på
  gratisnivå tills Pro aktiveras, då gäller de igen automatiskt.

## Begränsningar att känna till

- Play tar en avgift på köp (vanligen 15 % för de första
  intäkterna, därefter 30 %).
- Återbetalningar och köp på andra enheter hanteras av Google Play,
  inte av appen.
- Bevisklippets SHA-256 visar att filen är oförändrad sedan paketet
  skapades – det är ingen garanti för juridiskt bevisvärde.

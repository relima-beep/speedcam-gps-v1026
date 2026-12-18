# SpeedCam Pro – prenumeration via Google Play (v10.40)

SpeedCam Pro är en **prenumeration**: **49 kr/månad** eller
**399 kr/år** (spara 189 kr med årsplan). Gratisnivån är upp till
1080p, en baklins (+ front) och buffert 2 minuter. Pro låser upp
Max/4K, Alla linser, buffert 5 minuter, bevisklipp och molnvalv (v10.51, se docs/CLOUD.md).

Hela flödet finns i appen (Play Billing 7.1.1): Pro-skärm med båda
priserna hämtade från Play (fallback-text 49/399 tills Play svarat),
köp per plan, återställ köp, hantera-länk till Google Play och
lokal cache så Pro fungerar offline mellan verifieringarna.

**Riktig betalning fungerar först när prenumerationen är skapad i
Play Console och appen är uppladdad signerad.** Steg för steg finns
i `docs/PLAY-CHECKLIST.md`. Fram till dess svarar Google Play att
produkten inte finns, och appen säger det rakt ut på Pro-skärmen.

## Exakt vad som ska skapas i Play Console

Play Console → din app → Monetize → Products → **Subscriptions** →
Create subscription:

| Fält | Värde |
|---|---|
| Product ID | `speedcam_pro` (exakt, inbyggt i appen) |
| Base plan 1 ID | `monthly` (exakt) |
| Base plan 1 | Auto-renewing, 1 månad (P1M), **49 SEK** |
| Base plan 2 ID | `yearly` (exakt) |
| Base plan 2 | Auto-renewing, 1 år (P1Y), **399 SEK** |
| Intro/proverjudanden | Inga i första versionen (appen utlovar ingen provperiod och väljer ordinarie base plan-pris) |
| Grace period | Standard (appen behåller Pro under grace) |

Aktivera båda base plans och prenumerationen. Paketnamnet är
`com.speedcamgps.app` (v10.40) och kan inte ändras efter första
uppladdningen.

## Så fungerar det i appen

- Vid start verifieras prenumerationen mot Google Play
  (`queryPurchases` för SUBS) och cachas lokalt
  (`pro_entitlement`). Offline gäller cachen.
- Bara betald (PURCHASED) prenumeration ger Pro. Play returnerar
  den även under **grace period** och efter uppsägning fram till
  periodens slut, så Pro behålls då. **Hold/utgången**
  prenumeration returneras inte som köpt – Pro stängs av vid nästa
  verifiering. **Väntande betalning (PENDING)** låser aldrig upp.
- Obekräftade köp bekräftas (acknowledge), annars återbetalar Play
  automatiskt.
- Priserna på Pro-skärmen kommer från Play (återkommande prisfas
  per base plan). Finns produkten inte än visas 49 kr/månad och
  399 kr/år som fallback med notis att priset bekräftas i Play.
- Planbyte och avslut sker i Google Play via "Hantera
  prenumeration"-knappen, inte i appen. Har användaren redan Pro
  säger köpknappen det i stället för att starta ett dubbelköp.
- "Återställ köp" frågar Play igen – fungerar efter ominstallation
  eller på ny telefon med samma Google-konto.
- Sparade inställningar över gratisgränsen raderas inte utan Pro:
  de behålls men används på gratisnivå tills Pro aktiveras igen.

## Testupplåsning – bara i debug

Knappen "Testupplåsning (utveckling)" finns **endast i
debug-build** (GitHub Actions debug-APK) så Oleg kan testa Pro
gratis. I release/AAB saknas knappen och en sparad
testupplåsningsinställning ger aldrig Pro
(`ProLogic.testUnlockEffective` + `BuildConfig.DEBUG`). För att
testa riktigt köpflöde: licenstestare i Play Console (se
checklistan) – då är köpen gratis i testspåret.

## Begränsningar att känna till

- Play tar en avgift på prenumerationsintäkter (vanligen 15 % för
  prenumeranter som behålls över 12 månader, annars 30 % – stäm av
  aktuella villkor i Console). 49/399 kr är priset till kund före
  Plays avgift och moms-hantering.
- Återbetalningar, uppsägningar och köp på andra enheter hanteras
  av Google Play, inte av appen.
- Prenumerationsflödet kan bara verifieras mot riktig Play-produkt
  i ett testspår med signerad AAB; enhetstesterna täcker
  beslutslogiken (planval, entitlement, debug-spärren).
- Bevisklippets SHA-256 visar att filen är oförändrad sedan paketet
  skapades – ingen garanti för juridiskt bevisvärde.
